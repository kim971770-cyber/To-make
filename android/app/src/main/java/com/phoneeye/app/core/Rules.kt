package com.phoneeye.app.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

sealed interface When {
    data class Image(val name: String, val threshold: Double, val region: Area?) : When
    data class Color(val x: Int, val y: Int, val rgb: Int, val tolerance: Int) : When
    class ColorArea(val region: Area, val rgb: IntArray, val tolerance: Int, val minRatio: Double) : When
    data class Change(val region: Area, val minRatio: Double) : When
    data object Always : When
    data class All(val of: List<When>) : When
    data class Not(val of: When) : When
}

sealed interface Do {
    data class Tap(val x: Int, val y: Int) : Do
    data class TapMatch(val dx: Int, val dy: Int) : Do
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val ms: Long) : Do
    data class Wait(val ms: Long) : Do
    /** Keeps a named finger down, at a place that may follow what the condition found. A new finger lands on [from] first. */
    data class Hold(val finger: String, val x: Along, val y: Along, val ms: Long, val from: Pair<Int, Int>? = null) : Do
    data class Release(val finger: String) : Do
}

/** A fixed coordinate, or one that moves from [out1] to [out2] while the match moves from [in1] to [in2]. */
class Along(private val in1: Double, private val in2: Double, private val out1: Double, private val out2: Double) {
    constructor(fixed: Int) : this(0.0, 0.0, fixed.toDouble(), fixed.toDouble())
    val follows get() = in1 != in2
    fun at(v: Int): Int = (if (!follows) out1 else out1 + (out2 - out1) * ((v - in1) / (in2 - in1)).coerceIn(0.0, 1.0)).roundToInt()
}

class Rule(val name: String, val on: When, val steps: List<Do>, val cooldownMs: Long, val maxTimes: Int) {
    /** Rules that only move held fingers take no time, so the rules after them get their turn too. */
    val fingers: Set<String>? = if (steps.all { it is Do.Hold || it is Do.Release }) steps.map { if (it is Do.Hold) it.finger else (it as Do.Release).finger }.toSet() else null
    var runs = 0
    var lastRun = Long.MIN_VALUE / 2
    var startedAt = Long.MIN_VALUE / 2
    var bestScore = 0.0
    /** The largest share each area condition reached, to see how far off its min_ratio is. */
    val bestRatio = LinkedHashMap<When, Double>()
    @Synchronized fun saw(c: When, ratio: Double) { if (ratio >= (bestRatio[c] ?: 0.0)) bestRatio[c] = ratio }
}

/** Reads rules from JSON and explains what is wrong with them. */
class RuleParser(private val images: Set<String>) {
    fun rules(a: JSONArray): List<Rule> {
        require(a.length() in 1..20) { "규칙은 1~20개여야 합니다." }
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val name = o.optString("name").ifEmpty { "규칙${i + 1}" }
            try {
                val on = condition(o.optJSONObject("when") ?: bad("when 이 없습니다"))
                val list = o.optJSONArray("do") ?: bad("do 가 없습니다")
                val steps = (0 until list.length()).map { action(list.getJSONObject(it)) }
                if (steps.isEmpty()) bad("do 가 비었습니다")
                if (steps.any { it is Do.TapMatch } && !locates(on)) bad("tap_match 는 image 나 color_area 조건과 함께 써야 합니다")
                if (steps.any { it is Do.Hold && (it.x.follows || it.y.follows) } && !locates(on)) bad("x_map, y_map 은 image 나 color_area 조건과 함께 써야 합니다")
                Rule(name, on, steps, o.optLong("cooldown_ms", 300).coerceAtLeast(0), o.optInt("max_times", Int.MAX_VALUE))
            } catch (e: Exception) {
                throw IllegalArgumentException("$name: ${e.message}")
            }
        }
    }

    fun condition(o: JSONObject): When = when (val t = o.optString("type")) {
        "image" -> {
            val name = o.getString("name")
            if (name !in images) bad("'$name' 그림을 배운 적이 없습니다. 아는 그림: ${images.joinToString().ifEmpty { "없음" }}")
            When.Image(name, o.optDouble("threshold", 0.85).coerceIn(0.5, 1.0), o.optJSONObject("region")?.let(::area))
        }
        "color" -> When.Color(o.getInt("x"), o.getInt("y"), rgb(o.getString("color")), o.optInt("tolerance", 30))
        "color_area" -> When.ColorArea(area(o.getJSONObject("region")), colors(o), o.optInt("tolerance", 30), o.optDouble("min_ratio", 0.02))
        "change" -> When.Change(area(o.getJSONObject("region")), o.optDouble("min_ratio", 0.1))
        "always" -> When.Always
        "all" -> {
            val l = o.getJSONArray("of")
            if (l.length() == 0) bad("all 이 비었습니다")
            When.All((0 until l.length()).map { condition(l.getJSONObject(it)) })
        }
        "not" -> When.Not(condition(o.getJSONObject("of")))
        else -> bad("모르는 조건: '$t'")
    }

    private fun action(o: JSONObject): Do = when (val t = o.optString("type")) {
        "tap" -> Do.Tap(o.getInt("x"), o.getInt("y"))
        "tap_match" -> Do.TapMatch(o.optInt("dx"), o.optInt("dy"))
        "swipe" -> Do.Swipe(o.getInt("x1"), o.getInt("y1"), o.getInt("x2"), o.getInt("y2"), o.optLong("duration_ms", 150).coerceIn(20, 3000))
        "wait" -> Do.Wait(o.getLong("ms").coerceIn(0, 10_000))
        "hold" -> Do.Hold(finger(o), along(o, "x"), along(o, "y"), o.optLong("ms", 700).coerceIn(50, 10_000), from(o))
        "release" -> Do.Release(finger(o))
        else -> bad("모르는 동작: '$t'")
    }

    private fun finger(o: JSONObject) = o.optString("finger").trim().ifEmpty { bad("finger 에 손가락 이름을 쓰세요") }

    private fun from(o: JSONObject): Pair<Int, Int>? {
        val a = o.optJSONArray("from") ?: if (o.has("from")) bad("from 은 [x, y] 입니다") else return null
        if (a.length() != 2) bad("from 은 [x, y] 입니다")
        return a.getInt(0) to a.getInt(1)
    }

    private fun along(o: JSONObject, axis: String): Along {
        val m = o.optJSONArray("${axis}_map") ?: return Along(o.getInt(axis))
        if (m.length() != 4 || m.getDouble(0) == m.getDouble(1)) bad("${axis}_map 은 [찾은 곳 처음, 찾은 곳 끝, 손가락 처음, 손가락 끝] 입니다")
        return Along(m.getDouble(0), m.getDouble(1), m.getDouble(2), m.getDouble(3))
    }

    private fun colors(o: JSONObject): IntArray {
        val l = o.optJSONArray("colors") ?: return intArrayOf(rgb(o.getString("color")))
        if (l.length() !in 1..8) bad("colors 는 1~8개여야 합니다")
        return IntArray(l.length()) { rgb(l.getString(it)) }
    }

    private fun locates(c: When): Boolean = when (c) {
        is When.Image, is When.ColorArea -> true
        is When.All -> c.of.any(::locates)
        else -> false
    }

    private fun area(o: JSONObject): Area {
        val a = Area(o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"))
        if (a.w <= 0 || a.h <= 0) bad("region 의 w, h 는 0보다 커야 합니다")
        return a
    }

    private fun rgb(s: String): Int =
        Regex("#?([0-9a-fA-F]{6})").matchEntire(s.trim())?.groupValues?.get(1)?.toInt(16) ?: bad("색은 #RRGGBB 로 쓰세요: '$s'")

    private fun bad(m: String): Nothing = throw IllegalArgumentException(m)
}

/** What the loop may do to the screen. A returned text means refused, and ends the loop. */
interface Hands {
    fun tap(x: Int, y: Int): String?
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): String?
    /** Puts a named finger down or moves it, without waiting. It lifts by itself after [ms] unless called again. A finger that is not down yet lands on [from] and slides on from there. */
    fun hold(finger: String, x: Int, y: Int, ms: Long, from: Pair<Int, Int>?): String?
    fun release(finger: String)
    fun releaseAll()
    /** Ends this loop's touching but leaves its fingers down for the loop that takes over; a finger nobody renews lifts by itself. */
    fun handOver()
    /** Non-null when the loop must end now, for example because another app is in front. */
    fun mustStop(): String?
}

class RuleLoop(
    val rules: List<Rule>,
    private val stopWhen: When?,
    private val maxMs: Long,
    private val images: (String) -> Template?,
    private val hands: Hands,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
) {
    private val startedAt = now()
    private var endedAt = 0L
    private val grids = HashMap<When.Change, Grid>()
    @Volatile var passes = 0; private set
    @Volatile private var slowest = 0L
    @Volatile var ended: String? = null; private set

    @Volatile private var handedOver = false

    fun stop(why: String) {
        synchronized(this) { if (ended == null) { endedAt = now(); ended = why } }
    }

    /** Ends this loop for a new one that starts at once, so that games see no moment without fingers. */
    fun handOver(why: String) {
        synchronized(this) { if (ended == null) { handedOver = true; endedAt = now(); ended = why } }
    }

    fun run(frames: () -> Frame?) {
        try {
            while (ended == null) {
                val t = now()
                val f = frames()
                if (f == null) stop("화면 녹화가 꺼짐") else pass(f)
                val took = now() - t
                if (took > slowest) slowest = took
                sleep((TICK - took).coerceAtLeast(1))
            }
        } catch (e: Exception) {
            stop("오류: ${e.message}")
        } finally {
            if (handedOver) hands.handOver() else hands.releaseAll()
        }
    }

    fun pass(f: Frame) {
        if (now() - startedAt >= maxMs) return stop("정한 시간이 끝남")
        hands.mustStop()?.let { return stop(it) }
        passes++
        val found = HashMap<When, Spot?>()
        // Every change condition compares with the previous pass, so all must see this frame.
        val seen = HashMap<When.Change, Double>()
        for (c in rules.flatMap { changes(it.on) } + (stopWhen?.let(::changes) ?: emptyList())) {
            if (c in seen) continue
            val g = Grid.of(f, c.region)
            seen[c] = grids.put(c, g)?.diff(g) ?: 0.0
        }
        if (stopWhen != null && check(stopWhen, f, null, found, seen) != null) return stop("끝낼 조건이 됨")
        val moved = HashSet<String>()
        for (r in rules) {
            if (r.fingers != null && moved.containsAll(r.fingers)) continue
            if (r.runs >= r.maxTimes || now() - r.lastRun < r.cooldownMs) continue
            // The picture this rule already acted on says nothing about what its touch did.
            // A still screen sends no new one, so stop insisting after a moment.
            // Holding a finger where it is does no harm, and skipping it would hand the finger to a lower rule for a moment.
            if (r.fingers == null && f.at <= r.startedAt && now() - r.lastRun < STALE && looks(r.on)) continue
            val at = check(r.on, f, r, found, seen) ?: continue
            r.runs++
            r.startedAt = now()
            for (s in r.steps) {
                if (ended != null) return
                val refused = when (s) {
                    is Do.Tap -> hands.tap(s.x, s.y)
                    is Do.TapMatch -> hands.tap(at.x + s.dx, at.y + s.dy)
                    is Do.Swipe -> hands.swipe(s.x1, s.y1, s.x2, s.y2, s.ms)
                    is Do.Wait -> { sleep(s.ms); null }
                    is Do.Hold -> if (moved.add(s.finger)) hands.hold(s.finger, s.x.at(at.mx), s.y.at(at.my), s.ms, s.from) else null
                    is Do.Release -> { if (moved.add(s.finger)) hands.release(s.finger); null }
                }
                if (refused != null) return stop(refused)
            }
            r.lastRun = now()
            if (r.fingers == null) break
        }
        if (rules.all { it.runs >= it.maxTimes }) stop("모든 규칙을 정한 횟수만큼 실행함")
    }

    private fun looks(c: When): Boolean = when (c) {
        is When.Always -> false
        is When.All -> c.of.any(::looks)
        is When.Not -> looks(c.of)
        else -> true
    }

    private fun changes(c: When): List<When.Change> = when (c) {
        is When.Change -> listOf(c)
        is When.All -> c.of.flatMap(::changes)
        is When.Not -> changes(c.of)
        else -> emptyList()
    }

    /** Null when the condition does not hold; otherwise where it holds. */
    private fun check(c: When, f: Frame, r: Rule?, found: HashMap<When, Spot?>, seen: Map<When.Change, Double>): Spot? = when (c) {
        is When.Always -> HERE
        is When.Color -> if (f.has(c.x, c.y) && Pixels.near(f, c.x, c.y, c.rgb, c.tolerance)) Spot(c.x, c.y) else null
        is When.ColorArea -> found.getOrPut(c) { Pixels.colorArea(f, c.region, c.rgb, c.tolerance, c.minRatio) { r?.saw(c, it) } }
        is When.Change -> { r?.saw(c, seen.getValue(c)); if (seen.getValue(c) >= c.minRatio) HERE else null }
        is When.Image -> {
            val s = found.getOrPut(c) { images(c.name)?.find(f, c.region ?: Area(0, 0, f.w, f.h)) }
            if (s != null && r != null && s.score > r.bestScore) r.bestScore = s.score
            s?.takeIf { it.score >= c.threshold }
        }
        is When.Not -> if (check(c.of, f, null, found, seen) == null) HERE else null
        is When.All -> {
            val spots = c.of.map { check(it, f, r, found, seen) }
            if (spots.any { it == null }) null else spots.firstOrNull { it !== HERE } ?: HERE
        }
    }

    fun report(): String = buildString {
        val ms = (if (ended != null) endedAt else now()) - startedAt
        append(if (ended == null) "실행 중" else "멈춤: $ended")
        append(" · ${ms / 1000}초 · 초당 %.1f회 확인".format(if (ms > 0) passes * 1000.0 / ms else 0.0))
        if (slowest > 0) append(" · 가장 늦은 확인 ${slowest}ms")
        for (r in rules) {
            append("\n- ${r.name}: ${r.runs}회 실행")
            if (r.bestScore > 0) append(", 그림 최고 일치 %.2f".format(r.bestScore))
            for ((c, best) in synchronized(r) { r.bestRatio.toList() }) when (c) {
                is When.ColorArea -> append(", 색(${c.region.x},${c.region.y}) 최고 %.4f/필요 %.4f".format(best, c.minRatio))
                is When.Change -> append(", 변화(${c.region.x},${c.region.y}) 최고 %.3f/필요 %.3f".format(best, c.minRatio))
                else -> {}
            }
        }
    }

    companion object {
        private val HERE = Spot(-1, -1)
        const val TICK = 33L
        const val STALE = 500L
    }
}
