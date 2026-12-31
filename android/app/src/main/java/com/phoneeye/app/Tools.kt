package com.phoneeye.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import com.phoneeye.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

class Tools(private val eye: EyeService) {
    private val prefs = Prefs(eye)
    private val notes = Notes({ prefs.notes }, { prefs.notes = it })
    private val images = ConcurrentHashMap<String, Template>()
    @Volatile private var loop: RuleLoop? = null
    @Volatile private var hands: RuleHands? = null
    private var runner: Thread? = null

    /** What Claude was last shown, to notice when it aims at something that has since changed. */
    private var shown: Snapshot? = null
    private var shownFrame: Frame? = null

    /** When the relay stops waiting for the answer to the action in hand, less some room for sending it. */
    private var deadline = Long.MAX_VALUE

    /** [received] is when the call reached the phone; it may have queued behind a slow one since. */
    fun run(tool: String, args: JSONObject, received: Long): JSONArray {
        val late = SystemClock.uptimeMillis() - received > PATIENCE
        if (late) throw Refused("앞의 동작이 오래 걸려 이 동작은 하지 않았습니다. 한 번에 하나씩 보내세요.")
        if (!tool.startsWith("rules_")) deadline = received + PATIENCE
        ScreenService.lastCommand = SystemClock.uptimeMillis()
        if (!eye.getSystemService(PowerManager::class.java).isInteractive) throw Refused("폰 화면이 꺼져 있습니다. 사용자가 켜야 합니다.")
        if (eye.getSystemService(KeyguardManager::class.java).isKeyguardLocked) throw Refused("폰이 잠겨 있습니다. 사용자가 잠금을 풀어야 합니다.")
        if (rulesRunning() && tool !in WHILE_RUNNING) throw Refused("자동 반응이 실행 중입니다. rules_stop 으로 멈춘 뒤에 하세요.")
        return when (tool) {
            "look" -> show("", args)
            "act" -> act(args)
            "replay" -> replay(args)
            "learn_image" -> learn(args)
            "notes" -> notes(args)
            "rules_start" -> startRules(args)
            "rules_status" -> status(args)
            "rules_stop" -> { stopRules("Claude가 멈춤"); text(loop?.report() ?: "실행 중인 자동 반응이 없습니다.") }
            else -> show(step(tool, args), args)
        }
    }

    // ---- showing the screen ----

    private fun show(note: String, args: JSONObject): JSONArray {
        val s = screen()
        if (Guard.hidden(s.pkg)) throw Refused(listOf(note, Guard.whyHidden(s.pkg)).filter { it.isNotEmpty() }.joinToString("\n"))
        val words = s.elements.count { it.label.isNotEmpty() }
        val wantsPicture = if (args.has("image")) args.getBoolean("image") else words < 6
        val f = if (wantsPicture || ScreenService.now != null) eye.picture() else null
        shown = s; shownFrame = f
        val body = buildString {
            if (note.isNotEmpty()) appendLine(note)
            append("앱: ${name(s.pkg)} · 화면 ${s.space.w}x${s.space.h} · 녹화 ${if (ScreenService.now != null) "켜짐" else "꺼짐(사용자가 Phone Eye 앱에서 켜면 replay와 자동 반응을 쓸 수 있음)"}")
            if (s.keyboard) append(" · 키보드 열림")
            for (e in s.elements) append("\n").append(e)
            if (s.elements.isEmpty()) append("\n(읽을 수 있는 요소가 없음. 그림의 좌표로 누르세요)")
            if (s.cut) append("\n(요소가 많아 일부만 표시)")
            if (s.missed) append("\n(앱이 바빠 일부 요소를 읽지 못함. 찾는 것이 없으면 다시 보세요)")
            if (wantsPicture && f == null) append("\n(그림을 얻지 못함)")
        }
        val out = text(body)
        if (wantsPicture && f != null) out.put(picture(ScreenService.jpeg(f, 72)))
        return out
    }

    /** The screen, once the app in front can be told; an app that is just starting needs a moment. */
    private fun screen(): Snapshot {
        var s = eye.reader.snapshot()
        until(3000) { if (s.pkg == null) s = eye.reader.snapshot(); s.pkg != null }
        return s
    }

    private fun name(pkg: String?): String {
        if (pkg == null) return "알 수 없음"
        val pm = eye.packageManager
        return runCatching { "${pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))} ($pkg)" }.getOrDefault(pkg)
    }

    /** Refuses, and shows the screen as it is now so that no extra look is needed. */
    private fun refuse(why: String): Nothing = throw Refused(why, show(why, JSONObject()))

    // ---- single actions ----

    private fun act(args: JSONObject): JSONArray {
        val steps = args.getJSONArray("steps")
        val notes = ArrayList<String>()
        for (i in 0 until steps.length()) {
            val o = steps.getJSONObject(i)
            val tool = o.getString("tool")
            if (tool !in STEPS) throw Refused("act 안에서 쓸 수 없는 도구: $tool")
            if (SystemClock.uptimeMillis() >= deadline) {
                val note = (notes + "시간이 다 되어 남은 ${steps.length() - i}단계는 하지 않음. 이어서 하려면 다시 보내세요.").joinToString("\n")
                throw Refused(note, show(note, args))
            }
            try {
                notes += "${i + 1}. " + step(tool, o.optJSONObject("args") ?: JSONObject())
            } catch (e: Refused) {
                val note = (notes + "${i + 1}. 여기서 멈춤: ${e.message}" + "남은 ${steps.length() - i - 1}단계는 하지 않음").joinToString("\n")
                throw Refused(note, show(note, args))
            }
        }
        return show(notes.joinToString("\n"), args)
    }

    private fun step(tool: String, a: JSONObject): String = when (tool) {
        "tap" -> tap(a)
        "swipe" -> moving("밀었음") { swipe(a) }
        "type_text" -> type(a)
        "key" -> moving("${a.getString("key")} 키를 누름") {
            val k = when (val key = a.getString("key")) {
                "back" -> AccessibilityService.GLOBAL_ACTION_BACK
                "home" -> AccessibilityService.GLOBAL_ACTION_HOME
                "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
                "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                else -> throw Refused("모르는 키: $key")
            }
            if (!eye.performGlobalAction(k)) throw Refused("키를 누르지 못했습니다.")
        }
        "open_app" -> open(a.getString("name"))
        "wait" -> waitFor(a)
        else -> throw Refused("모르는 도구: $tool")
    }

    private fun tap(a: JSONObject): String {
        val now = screen()
        val long = a.optBoolean("long_press")
        if (a.has("id") || a.has("text")) {
            val e = if (a.has("id")) {
                val id = a.getInt("id")
                eye.reader.resolve(id, now) ?: refuse(
                    if (eye.reader.everKnew(id)) "[$id] 이(가) 사라졌거나 내용이 바뀌어 누르지 않았습니다. 지금 화면은 이렇습니다."
                    else "[$id] 은(는) 없는 번호입니다. 지금 화면은 이렇습니다.",
                )
            } else find(now, a.getString("text"))
            guard(now, e.label)
            if (e.kind.contains("비활성")) refuse("$e 은(는) 지금 비활성이라 누르지 않았습니다.")
            return moving("${e.kind} \"${e.label}\" 누름") {
                val target = generateSequence(e.node) { it.parent }.take(6).firstOrNull { if (long) it.isLongClickable else it.isClickable }
                val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                if (target?.performAction(action) != true) touch(now.space, e.cx, e.cy, long)
            }
        }
        val x = a.getInt("x"); val y = a.getInt("y")
        if (x !in 0 until now.space.w || y !in 0 until now.space.h) throw Refused("($x,$y)은(는) 화면 밖입니다. 화면은 ${now.space.w}x${now.space.h} 입니다.")
        if (!a.optBoolean("moving")) {
            val before = shown?.at(x, y); val after = now.at(x, y)
            val f = shownFrame; val live = if (f != null) eye.picture() else null
            if (shown == null) refuse("아직 화면을 본 적이 없어 누르지 않았습니다. 지금 화면은 이렇습니다.")
            if (before?.label != after?.label || f != null && live != null && Pixels.movedAt(f, live, x, y))
                refuse("($x,$y) 자리가 마지막으로 본 것과 달라져 누르지 않았습니다. 지금 화면을 보고 다시 정하세요. 계속 움직이는 화면이면 moving=true 를 쓰세요.")
        }
        guard(now, now.at(x, y)?.label)
        return moving("($x,$y) 누름") { touch(now.space, x, y, long) }
    }

    private fun touch(s: Space, x: Int, y: Int, long: Boolean, among: Boolean = false) {
        val rx = s.realX(x); val ry = s.realY(y)
        eye.finger(rx, ry, rx, ry, if (long) 700 else 60, among)?.let { throw Refused("누르기가 취소됐습니다. $it") }
    }

    private fun find(now: Snapshot, text: String): Element {
        val want = text.trim()
        val exact = now.elements.filter { it.label.equals(want, true) }
        val hits = exact.ifEmpty { now.elements.filter { it.label.contains(want, true) } }
        if (hits.isEmpty()) refuse("\"$want\" 이(가) 화면에 없어 누르지 않았습니다.")
        if (hits.size > 1) refuse("\"$want\" 이(가) 여러 개라 누르지 않았습니다. id 로 고르세요: ${hits.joinToString { "[${it.id}]" }}")
        return hits[0]
    }

    private fun guard(s: Snapshot, label: String?) {
        Guard.refuse(s.pkg, label?.ifEmpty { null }, prefs.consent)?.let { throw Refused(it) }
    }

    private fun swipe(a: JSONObject) {
        val s = screen()
        val ms = a.optLong("duration_ms", 300).coerceIn(20, 5000)
        val p = when (val d = a.optString("direction")) {
            "" -> listOf("x1", "y1", "x2", "y2").map { a.getInt(it) }
            "up" -> listOf(s.space.w / 2, s.space.h * 7 / 10, s.space.w / 2, s.space.h * 3 / 10)
            "down" -> listOf(s.space.w / 2, s.space.h * 3 / 10, s.space.w / 2, s.space.h * 7 / 10)
            "left" -> listOf(s.space.w * 8 / 10, s.space.h / 2, s.space.w * 2 / 10, s.space.h / 2)
            "right" -> listOf(s.space.w * 2 / 10, s.space.h / 2, s.space.w * 8 / 10, s.space.h / 2)
            else -> throw Refused("모르는 방향: $d")
        }
        // A swipe that hardly moves is a tap. A longer one counts by the button it starts on, if any.
        val from = s.at(p[0], p[1])?.label
        val short = maxOf(abs(p[0] - p[2]), abs(p[1] - p[3])) < 60
        guard(s, if (short) from else from?.ifEmpty { null } ?: Guard.NO_BUTTON)
        line(s.space, p[0], p[1], p[2], p[3], ms)
    }

    private fun line(s: Space, x1: Int, y1: Int, x2: Int, y2: Int, ms: Long, among: Boolean = false) {
        if (listOf(x1, x2).any { it !in 0 until s.w } || listOf(y1, y2).any { it !in 0 until s.h }) throw Refused("화면 밖으로는 밀 수 없습니다. 화면은 ${s.w}x${s.h} 입니다.")
        eye.finger(s.realX(x1), s.realY(y1), s.realX(x2), s.realY(y2), ms, among)?.let { throw Refused("밀기가 취소됐습니다. $it") }
    }

    private fun type(a: JSONObject): String {
        val s = screen()
        val node = if (a.has("id")) (eye.reader.resolve(a.getInt("id"), s) ?: refuse("그 입력칸이 지금 화면에 없습니다.")).node
        else eye.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: refuse("선택된 입력칸이 없습니다. id 로 입력칸을 고르세요.")
        guard(s, Guard.NO_BUTTON)
        if (node.isPassword) Guard.refusePassword(s.pkg, prefs.consent)?.let { throw Refused(it) }
        if (!node.isEditable) refuse("글을 쓸 수 있는 칸이 아닙니다.")
        val old = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val text = (if (a.optBoolean("append")) old else "") + a.getString("text")
        return moving("글 입력함") {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val b = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) throw Refused("이 칸은 글 입력을 받지 않습니다.")
            if (a.optBoolean("enter")) {
                Thread.sleep(150)
                node.refresh()
                if (!node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) throw Refused("글은 넣었지만 엔터를 누르지 못했습니다. 화면의 검색/보내기 버튼을 누르세요.")
            }
        }
    }

    private fun open(name: String): String {
        val pm = eye.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinct()
        val want = name.trim()
        fun key(s: String) = s.replace(" ", "").lowercase()
        val hits = apps.filter { it.second == want }
            .ifEmpty { apps.filter { key(it.first) == key(want) } }
            .ifEmpty { apps.filter { key(want) in key(it.first) } }
        if (hits.isEmpty()) throw Refused("'$want' 앱이 없습니다.")
        if (hits.size > 1) throw Refused("'$want' 에 맞는 앱이 여러 개입니다: ${hits.joinToString { "${it.first} (${it.second})" }}")
        val (label, pkg) = hits[0]
        if (Guard.hidden(pkg)) throw Refused("금융·결제 앱은 사용자가 직접 열어야 합니다.")
        return moving("$label 앱을 엶") {
            eye.startActivity(pm.getLaunchIntentForPackage(pkg)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            until(4000) { eye.reader.front() == pkg }
        } + reminder(pkg)
    }

    // ---- the book of mistakes ----

    private fun reminder(pkg: String?): String {
        val n = pkg?.let { notes.of(it).size } ?: 0
        return if (n == 0) "" else "\n이 앱의 오답노트가 ${n}개 있습니다. 시작하기 전에 notes 로 읽으세요."
    }

    private fun notes(a: JSONObject): JSONArray {
        val app = a.optString("app").trim().ifEmpty { screen().pkg } ?: throw Refused("어떤 앱인지 알 수 없습니다. app 에 패키지 이름을 쓰세요.")
        if (Guard.hidden(app)) throw Refused(Guard.whyHidden(app))
        fun given(k: String) = if (a.has(k)) a.getString(k) else null
        val did = try {
            when (val what = a.optString("action", "read")) {
                "read" -> ""
                "add" -> "적음: " + notes.add(app, given("wrong").orEmpty(), given("better").orEmpty())
                "change" -> "고침: " + notes.change(app, a.getInt("id"), given("wrong"), given("better"), a.optBoolean("again"))
                "remove" -> "[${a.getInt("id")}] 지움".also { notes.remove(app, a.getInt("id")) }
                else -> throw Refused("모르는 action: $what")
            }
        } catch (e: IllegalArgumentException) { throw Refused(e.message!!) }
        val list = notes.of(app)
        return text(listOf(did, "${name(app)} 오답노트 ${list.size}개").filter { it.isNotEmpty() }.joinToString("\n") + list.joinToString("") { "\n$it" })
    }

    private fun waitFor(a: JSONObject): String {
        val left = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(100)
        if (a.has("ms")) {
            val ms = a.getLong("ms").coerceIn(0, 40_000).coerceAtMost(left)
            Thread.sleep(ms)
            return "%.1f초 기다림".format(ms / 1000.0)
        }
        val limit = a.optLong("timeout_ms", 8000).coerceIn(100, 40_000).coerceAtMost(left)
        val text = a.optString("text"); val gone = a.optString("gone"); val see = a.optString("see")
        if (see.isNotEmpty()) return waitToSee(see, limit)
        fun there(t: String) = eye.reader.snapshot().elements.any { it.label.contains(t, true) }
        val start = SystemClock.uptimeMillis()
        val ok = when {
            text.isNotEmpty() -> until(limit) { there(text) }
            gone.isNotEmpty() -> until(limit) { !there(gone) }
            else -> settle(limit)
        }
        val took = "%.1f초".format((SystemClock.uptimeMillis() - start) / 1000.0)
        val what = if (text.isNotEmpty()) "\"$text\" 나타남" else if (gone.isNotEmpty()) "\"$gone\" 사라짐" else "화면이 멈춤"
        // Maps and games never rest; that is worth saying, but no reason to stop.
        if (!ok && text.isEmpty() && gone.isEmpty()) return "화면이 계속 움직이는 중 ($took 기다림)"
        if (!ok) throw Refused("$took 동안 기다렸지만 '$what' 이(가) 되지 않았습니다.")
        return "$what ($took)"
    }

    /** Games draw their own buttons, so there is no text to wait for; a learned picture does instead. */
    private fun waitToSee(name: String, limit: Long): String {
        val t = images[name] ?: throw Refused("'$name' 그림을 배운 적이 없습니다. 아는 그림: ${images.keys.sorted().joinToString().ifEmpty { "없음" }}")
        recording()
        val start = SystemClock.uptimeMillis()
        var best = 0.0; var at: Spot? = null; var last: Frame? = null
        val ok = until(limit) {
            val f = ScreenService.latest
            if (f != null && f !== last) { last = f; at = t.find(f); best = maxOf(best, at?.score ?: 0.0) }
            (at?.score ?: 0.0) >= 0.85
        }
        val took = "%.1f초".format((SystemClock.uptimeMillis() - start) / 1000.0)
        if (!ok) throw Refused("$took 동안 '$name' 그림이 나타나지 않았습니다(최고 일치 %.2f, 필요 0.85).".format(best))
        return "'$name' 그림이 (${at!!.x},${at!!.y})에 나타남 ($took)"
    }

    private fun until(ms: Long, done: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (!done()) {
            if (SystemClock.uptimeMillis() >= end) return false
            Thread.sleep(80)
        }
        return true
    }

    // ---- knowing when the screen is done ----

    private fun quietFor(): Long {
        val last = if (ScreenService.now != null) ScreenService.lastMove else eye.lastEvent
        return SystemClock.uptimeMillis() - last
    }

    private fun settle(limit: Long) = until(limit) { quietFor() >= 300 }

    /** Does something, waits until the screen is still, and says whether anything came of it. */
    private fun moving(did: String, block: () -> Unit): String {
        val before = eye.reader.snapshot().signature()
        val frame = ScreenService.latest?.let { Grid.of(it) }
        val start = SystemClock.uptimeMillis()
        block()
        val end = SystemClock.uptimeMillis()
        // Give the app a moment to start reacting before calling the screen still.
        // Games often answer late, so one that has not moved yet gets longer before that counts as nothing.
        until(1500) { (if (ScreenService.now != null) ScreenService.lastMove else eye.lastEvent) > start && SystemClock.uptimeMillis() - end > 100 }
        val still = settle(2500)
        val live = ScreenService.latest?.let { Grid.of(it) }
        val changed = eye.reader.snapshot().signature() != before || frame != null && live != null && frame.diff(live) > ScreenService.STILL
        return did + when {
            !still -> " → 화면이 계속 움직이는 중"
            changed -> " → 화면이 바뀜"
            else -> " → 화면 변화 없음(먹히지 않았을 수 있음)"
        }
    }

    // ---- the recording ----

    private fun recording() = ScreenService.now ?: throw Refused("화면 녹화가 꺼져 있습니다. 사용자가 폰의 Phone Eye 앱에서 '화면 녹화 시작'을 눌러야 합니다.")

    private fun replay(args: JSONObject): JSONArray {
        val s = recording()
        eye.reader.front().let { if (Guard.hidden(it)) throw Refused(Guard.whyHidden(it)) }
        val ms = (args.optDouble("seconds", 6.0).coerceIn(0.5, 30.0) * 1000).toLong()
        val all = s.recent(ms)
        val picked = pickMoments(all, args.optInt("max_frames", 4).coerceIn(1, 6)) { a, b -> a.grid.diff(b.grid) }
        if (picked.isEmpty()) return text("그동안 기록된 장면이 없습니다. 화면이 움직이지 않았거나, 기록이 이제 막 시작됐습니다.")
        val now = SystemClock.uptimeMillis()
        val out = text("최근 ${ms / 1000.0}초에서 기록된 ${all.size}장면 중 ${picked.size}장, 오래된 것부터.")
        for (k in picked) {
            out.put(JSONObject().put("type", "text").put("text", "%.1f초 전".format((now - k.at) / 1000.0)))
            out.put(picture(k.jpeg))
        }
        return out
    }

    private fun learn(a: JSONObject): JSONArray {
        val f = eye.picture() ?: throw Refused("그림을 얻지 못했습니다.")
        eye.reader.front().let { if (Guard.hidden(it)) throw Refused(Guard.whyHidden(it)) }
        val area = Area(a.getInt("x"), a.getInt("y"), a.getInt("w"), a.getInt("h")).clip(f.w, f.h)
        val name = a.getString("name").trim()
        if (name.isEmpty()) throw Refused("이름이 비었습니다.")
        if (!images.containsKey(name) && images.size >= 40) throw Refused("그림은 40개까지 기억합니다.")
        images[name] = try { Template.cut(f, area) } catch (e: IllegalArgumentException) { throw Refused(e.message!!) }
        // Show what was really cut out: the screen may have moved since Claude chose the spot.
        val px = ByteArray(area.w * area.h * 4)
        for (y in 0 until area.h) System.arraycopy(f.rgba, ((area.y + y) * f.w + area.x) * 4, px, y * area.w * 4, area.w * 4)
        return text("'$name' 그림을 기억했습니다(${area.w}x${area.h}). 아래가 잘라낸 부분이니 맞는지 확인하세요. 앱이 꺼지면 잊습니다.\n압축 전 실제 색: ${Pixels.mainColors(f, area).joinToString { (c, share) -> "#%06x %.1f%%".format(c, share * 100) }}")
            .put(picture(ScreenService.jpeg(Frame(area.w, area.h, px, f.at), 80)))
    }

    // ---- reflexes ----

    fun rulesRunning() = loop?.let { it.ended == null } ?: false
    fun stopRules(why: String) { loop?.stop(why) }

    @Synchronized private fun startRules(a: JSONObject): JSONArray {
        recording()
        val first = screen()
        val app = first.pkg
        guard(first, "")
        val parser = RuleParser(images.keys.toSet())
        val h = RuleHands(app)
        val l = try {
            RuleLoop(parser.rules(a.getJSONArray("rules")), a.optJSONObject("stop_when")?.let(parser::condition),
                a.optLong("max_seconds", 60).coerceIn(1, 600) * 1000, images::get, h, SystemClock::uptimeMillis, Thread::sleep)
        } catch (e: IllegalArgumentException) { throw Refused("규칙이 잘못됐습니다. ${e.message}") }
        // Wrong rules were refused above, so the old ones only end when the new ones can start.
        val old = loop?.takeIf { it.ended == null }
        val oldThread = runner
        old?.handOver("새 규칙으로 바꿈")
        loop = l; hands = h
        ScreenService.fast = true
        runner = thread(name = "rules") {
            // Two loops must not move the same fingers. A pass is short, but a rule may be waiting; its wait is cut off.
            if (old != null) oldThread?.let { it.interrupt(); it.join(1000) }
            try { l.run { if (ScreenService.now != null) ScreenService.latest else null } } finally { if (loop === l) ScreenService.fast = false }
        }
        return text("${name(app)} 에서 자동 반응을 ${if (old != null) "새 규칙으로 바꿨습니다. 누르고 있던 손가락은 떼지 않았습니다" else "시작했습니다"}. rules_status 로 지켜보세요. 사용자는 볼륨 내리기로 언제든 멈출 수 있습니다." + reminder(app))
    }

    private inner class RuleHands(private val app: String?) : Hands {
        private var checked = 0L

        /** A finger on its way down: it lands where it was checked, then goes to the newest place asked for. */
        private inner class Landing(var x: Int, var y: Int, var ms: Long)
        private val landings = HashMap<String, Landing>()
        private val checks = Executors.newSingleThreadScheduledExecutor()
        /** For the last check of a spot, which must not queue behind a look at the whole screen. */
        private val last = Executors.newSingleThreadExecutor()
        private val ready = Ready<Snapshot>()
        private var preparing = false
        /** Touches of this loop that did not go through the held fingers. */
        @Volatile private var touched = 0L
        private var waited = 0L
        private var atOnce = 0
        @Volatile private var looks = 0
        @Volatile private var looking = 0L
        private val began = SystemClock.uptimeMillis()
        private val windowsBefore = eye.windowEvents
        private val contentsBefore = eye.contentEvents
        @Volatile private var rechecks = 0
        @Volatile private var rechecking = 0L
        private var closed = false
        @Volatile private var refused: String? = null
        private var landed = 0
        private var slowest = 0L
        private val droppedBefore = eye.fingers.dropped

        fun report(): String = synchronized(landings) {
            if (landed == 0) "" else "\n손가락: 새로 댐 ${landed}회 (바로 ${atOnce}회, 나머지는 검사를 평균 ${if (landed > atOnce) waited / (landed - atOnce) else 0}ms, 최대 ${slowest}ms 기다림), 끊김 ${eye.fingers.dropped - droppedBefore}회" +
                "\n미리 보기: ${looks}회 (평균 ${if (looks > 0) looking / looks else 0}ms), 누르기 직전 확인 평균 ${if (rechecks > 0) rechecking / rechecks else 0}ms, 화면 바뀜 신호: 창 ${eye.windowEvents - windowsBefore}회, 내용 초당 ${(eye.contentEvents - contentsBefore) * 1000L / (SystemClock.uptimeMillis() - began).coerceAtLeast(1)}회"
        }

        override fun mustStop(): String? {
            refused?.let { return it }
            val t = SystemClock.uptimeMillis()
            if (t - checked < 200) return null
            checked = t
            if (!eye.getSystemService(PowerManager::class.java).isInteractive) return "화면이 꺼짐"
            ScreenService.lastCommand = t
            val front = eye.reader.front()
            return if (front != null && front != app) "다른 앱이 앞으로 나옴: ${name(front)}" else null
        }

        /** Every touch is checked against the live screen, so a payment sheet cannot be hit by a rule. */
        private fun check(x: Int, y: Int): Pair<Snapshot, String?> = screen().let { it to (judge(it, x, y) ?: recheck(it, x, y)) }

        /** A look at the whole screen is old by the time it is done, so the very spot is read once more just before the touch. */
        private fun recheck(s: Snapshot, x: Int, y: Int): String? = Guard.refuse(s.pkg, labelNow(s, x, y))

        private fun labelNow(s: Snapshot, x: Int, y: Int): String? {
            val t = SystemClock.uptimeMillis()
            return eye.reader.labelAt(s.space.realX(x).toInt(), s.space.realY(y).toInt())
                .also { rechecks++; rechecking += SystemClock.uptimeMillis() - t }
        }

        private fun judge(s: Snapshot, x: Int, y: Int): String? = when {
            s.pkg != app -> "다른 앱이 앞으로 나옴: ${name(s.pkg)}"
            x !in 0 until s.space.w || y !in 0 until s.space.h -> "($x,$y)은(는) 화면 밖"
            else -> Guard.refuse(s.pkg, s.at(x, y)?.label?.ifEmpty { null })
        }

        private fun touchedAt() = maxOf(touched, eye.fingers.touched)
        private fun prepared() = ready.get(SystemClock.uptimeMillis(), eye.windowEvents, eye.contentEvents, touchedAt())

        /** The look ahead that has just finished or only needs a moment, which is quicker than a new one. */
        private fun almost(): Snapshot? {
            val ms = ready.soon(SystemClock.uptimeMillis(), eye.windowEvents, eye.contentEvents, touchedAt()) ?: return null
            if (ms > 0) Thread.sleep(ms)
            return prepared()
        }

        /** Looks at the screen between touches, so that the next finger can go down without waiting. */
        private fun prepare() {
            val t = SystemClock.uptimeMillis(); val w = eye.windowEvents; val c = eye.contentEvents
            if (!ready.due(t, w, c, touchedAt())) return
            // A failed look only means that the next finger has to wait for its own.
            runCatching { eye.reader.snapshot() }.getOrNull()?.let { ready.put(t, w, c, it) }
            looks++; looking += SystemClock.uptimeMillis() - t
        }

        override fun tap(x: Int, y: Int): String? {
            val (s, why) = check(x, y)
            return why ?: attempt { touch(s.space, x, y, false, among = true) }.also { touched = SystemClock.uptimeMillis() }
        }

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): String? {
            val (s, why) = check(x1, y1)
            return why ?: attempt { line(s.space, x1, y1, x2, y2, ms, among = true) }.also { touched = SystemClock.uptimeMillis() }
        }

        override fun hold(finger: String, x: Int, y: Int, ms: Long, from: Pair<Int, Int>?): String? {
            val space = Space.of(eye)
            for ((px, py) in listOfNotNull(x to y, from)) if (px !in 0 until space.w || py !in 0 until space.h) return "($px,$py)은(는) 화면 밖"
            synchronized(landings) {
                val l = landings[finger]
                when {
                    closed -> {}
                    l != null -> { l.x = x; l.y = y; l.ms = ms }
                    // Where a finger lands decides what it presses; dragging it on presses nothing new.
                    eye.fingers.isDown(finger) -> eye.fingers.hold(finger, space.realX(x), space.realY(y), ms)
                    else -> {
                        if (!preparing) { preparing = true; checks.scheduleWithFixedDelay(::prepare, PREPARE, PREPARE, TimeUnit.MILLISECONDS) }
                        val s = prepared()
                        val (dx, dy) = from ?: (x to y)
                        s?.let { judge(it, dx, dy) }?.let { return it }
                        landings[finger] = Landing(x, y, ms)
                        val t = SystemClock.uptimeMillis()
                        (if (s == null) checks else last).execute { land(finger, dx, dy, t, s) }
                    }
                }
            }
            return null
        }

        /** Reading the screen takes a while, so it must not keep the fingers that are down already waiting. */
        private fun land(finger: String, x: Int, y: Int, t: Long, seen: Snapshot?) {
            val (s, why) = try { (seen ?: almost() ?: screen()).let { it to ((if (seen == null) judge(it, x, y) else null) ?: recheck(it, x, y)) } } catch (e: Exception) { null to "오류: ${e.message}" }
            synchronized(landings) {
                val l = landings.remove(finger) ?: return
                landed++
                if (seen != null) atOnce++ else { waited += SystemClock.uptimeMillis() - t; slowest = maxOf(slowest, SystemClock.uptimeMillis() - t) }
                if (closed) return
                if (why != null || s == null) { refused = why; return }
                if (l.ms == 0L) return // released meanwhile
                // Its time starts now, or a check slower than a short press would swallow the press.
                val space = s.space
                eye.fingers.hold(finger, space.realX(x), space.realY(y), l.ms)
                eye.fingers.hold(finger, space.realX(l.x), space.realY(l.y), l.ms)
            }
        }

        override fun release(finger: String) = synchronized(landings) { landings[finger]?.ms = 0; eye.fingers.release(finger) }
        override fun releaseAll() { handOver(); eye.fingers.releaseAll() }
        override fun handOver() = synchronized(landings) { closed = true; checks.shutdownNow(); last.shutdown(); Unit }

        private fun attempt(block: () -> Unit): String? = try { block(); null } catch (e: Refused) { e.message }
    }

    private fun status(a: JSONObject): JSONArray {
        val l = loop ?: throw Refused("시작한 자동 반응이 없습니다.")
        until(a.optLong("wait_seconds", 0).coerceIn(0, 40) * 1000) { l.ended != null }
        val out = text(l.report() + (hands?.report() ?: ""))
        if (a.optBoolean("image", true) && !Guard.hidden(eye.reader.front())) eye.picture()?.let { out.put(picture(ScreenService.jpeg(it, 65))) }
        return out
    }

    companion object {
        private const val PREPARE = 50L
        /** The relay gives up after 55 s. */
        private const val PATIENCE = 47_000L
        private val STEPS = setOf("tap", "swipe", "type_text", "key", "open_app", "wait")
        private val WHILE_RUNNING = setOf("look", "replay", "notes", "learn_image", "rules_start", "rules_status", "rules_stop")

        fun text(s: String): JSONArray = JSONArray().put(JSONObject().put("type", "text").put("text", s))
        private fun picture(jpeg: ByteArray): JSONObject =
            JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
    }
}
