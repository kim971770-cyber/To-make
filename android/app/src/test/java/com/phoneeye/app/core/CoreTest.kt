package com.phoneeye.app.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class Canvas(val w: Int = 1280, val h: Int = 800, noise: Int = 0) {
    val px = ByteArray(w * h * 4)
    init {
        val r = Random(1)
        for (y in 0 until h) for (x in 0 until w) {
            val v = 60 + x * 80 / w + y * 40 / h + if (noise > 0) r.nextInt(-noise, noise + 1) else 0
            set(x, y, v, v, v)
        }
    }
    fun set(x: Int, y: Int, r: Int, g: Int, b: Int) {
        val i = (y * w + x) * 4
        px[i] = r.toByte(); px[i + 1] = g.toByte(); px[i + 2] = b.toByte(); px[i + 3] = -1
    }
    fun box(x: Int, y: Int, w: Int, h: Int, rgb: Int) = apply {
        for (py in y until y + h) for (px in x until x + w) set(px, py, rgb shr 16 and 255, rgb shr 8 and 255, rgb and 255)
    }
    /** A coin-like icon with an off-centre mark; dim makes the greyed-out version. */
    fun coin(x: Int, y: Int, size: Int = 64, dim: Boolean = false) = apply {
        for (dy in 0 until size) for (dx in 0 until size) {
            val cx = dx - size / 2; val cy = dy - size / 2
            if (cx * cx + cy * cy > size * size / 4) continue
            val mark = dx in size / 3..size / 2 && dy in size / 5..size * 3 / 4
            val v = (if (mark) 30 else 230).let { if (dim) 60 + it / 5 else it }
            set(x + dx, y + dy, v, v, if (mark) 10 else v / 4)
        }
    }
    fun frame(at: Long = 0) = Frame(w, h, px.copyOf(), at)
}

class CoreTest {
    @Test fun gridSeesSmallPopupsAndIgnoresNoise() {
        val a = Grid.of(Canvas(noise = 3).frame())
        assertEquals(0.0, a.diff(Grid.of(Canvas().frame())), 0.0)
        assertTrue(a.diff(Grid.of(Canvas(noise = 3).box(500, 700, 280, 50, 0x202020).frame())) > 0.005)
        assertEquals(1.0, a.diff(Grid.of(Canvas(800, 1280).frame())), 0.0)
    }

    @Test fun movedOnlyWhereItChanged() {
        val a = Canvas().coin(600, 400).frame(); val b = Canvas().coin(600, 520).frame()
        assertTrue(Pixels.movedAt(a, b, 632, 432))
        assertFalse(Pixels.movedAt(a, b, 100, 100))
        assertFalse(Pixels.movedAt(a, a, 0, 0))
    }

    @Test fun templateIsFoundWhereItMoved() {
        // Cropped inside the round icon, as the tool asks: its corners would show the old background.
        for (size in listOf(36, 48, 64, 120)) {
            val cut = size / 6
            val t = Template.cut(Canvas(noise = 4).coin(200, 200, size).frame(), Area(200 + cut, 200 + cut, size - 2 * cut, size - 2 * cut))
            for ((x, y) in listOf(0 to 0, 733 to 411, 1280 - size to 800 - size)) {
                val s = t.find(Canvas(noise = 4).coin(x, y, size).frame())!!
                assertTrue("size $size score ${s.score}", s.score >= 0.85)
                assertEquals(x + size / 2, s.x); assertEquals(y + size / 2, s.y)
            }
        }
    }

    @Test fun templateRejectsAbsentDimmedAndFlat() {
        val t = Template.cut(Canvas().coin(200, 200).frame(), Area(200, 200, 64, 64))
        assertTrue(t.find(Canvas(noise = 6).box(300, 300, 200, 80, 0xffffff).frame())!!.score < 0.7)
        assertTrue(t.find(Canvas().coin(500, 300, dim = true).frame())!!.score < 0.85)
        assertNull(t.find(Canvas().frame(), Area(0, 0, 30, 30)))
        assertThrows(IllegalArgumentException::class.java) { Template.cut(Canvas().box(0, 0, 100, 100, 0xffffff).frame(), Area(10, 10, 50, 50)) }
        assertThrows(IllegalArgumentException::class.java) { Template.cut(Canvas().frame(), Area(1270, 10, 50, 50)) }
    }

    @Test fun colorAreaReturnsAPointOfThatColor() {
        // Two blobs: their average lies between them, on neither.
        val f = Canvas().box(100, 100, 40, 40, 0xff0000).box(400, 100, 60, 40, 0xff0000).frame()
        val s = Pixels.colorArea(f, Area(0, 0, 600, 300), intArrayOf(0x0000ff, 0xff0000), 20, 0.01)!!
        assertTrue(Pixels.near(f, s.x, s.y, 0xff0000, 20))
        assertNull(Pixels.colorArea(f, Area(0, 0, 600, 300), intArrayOf(0x00ff00), 20, 0.0))
    }

    @Test fun momentsKeepTheFlash() {
        val picked = pickMoments(listOf(0, 0, 0, 9, 0, 1, 1), 4) { a, b -> kotlin.math.abs(a - b).toDouble() }
        assertEquals(4, picked.size); assertTrue(9 in picked); assertEquals(1, picked.last())
        assertEquals(listOf(3), pickMoments(listOf(1, 2, 3), 1) { _, _ -> 1.0 })
        assertEquals(emptyList<Int>(), pickMoments(emptyList<Int>(), 4) { _, _ -> 1.0 })
    }

    private class FakeHands(val clock: () -> Long) : Hands {
        val log = ArrayList<String>(); var stop: String? = null; var refuse: String? = null
        override fun tap(x: Int, y: Int): String? { log += "tap $x,$y"; return refuse }
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): String? { log += "swipe"; return refuse }
        override fun hold(finger: String, x: Int, y: Int, ms: Long, from: Pair<Int, Int>?): String? { log += "hold $finger $x,$y" + (from?.let { " from ${it.first},${it.second}" } ?: ""); return refuse }
        override fun release(finger: String) { log += "release $finger" }
        override fun releaseAll() { log += "release all" }
        override fun handOver() { log += "hand over" }
        override fun mustStop() = stop
    }
    private var t = 0L
    private val hands = FakeHands { t }
    private val coin = Template.cut(Canvas().coin(200, 200).frame(), Area(200, 200, 64, 64))
    private fun loop(rules: String, stop: String? = null, maxMs: Long = 60_000): RuleLoop {
        val p = RuleParser(setOf("coin"))
        return RuleLoop(p.rules(JSONArray(rules)), stop?.let { p.condition(JSONObject(it)) }, maxMs, { coin }, hands, { t }, { t += it })
    }

    @Test fun newRulesTakeOverWithoutLiftingTheFingers() {
        val rules = """[{"when":{"type":"always"},"do":[{"type":"hold","finger":"stick","x":330,"y":558}],"cooldown_ms":0}]"""
        val first = loop(rules)
        var n = 0
        first.run { if (++n == 3) first.handOver("새 규칙으로 바꿈"); Canvas().frame() }
        assertEquals("hand over", hands.log.last()); assertFalse("release all" in hands.log)
        val second = loop(rules); n = 0
        second.run { if (++n == 2) second.stop("끝"); Canvas().frame() }
        assertEquals("release all", hands.log.last())
    }

    @Test fun tapsTheCoinWhereverItIsAndHonoursCooldown() {
        val l = loop("""[{"when":{"type":"image","name":"coin"},"do":[{"type":"tap_match","dy":5}],"cooldown_ms":100}]""")
        l.pass(Canvas().frame()); assertEquals(emptyList<String>(), hands.log)
        l.pass(Canvas().coin(300, 300).frame()); l.pass(Canvas().coin(500, 300).frame())
        assertEquals(listOf("tap 332,337"), hands.log)
        t += 100; l.pass(Canvas().coin(500, 300).frame(at = 50))
        assertEquals("tap 532,337", hands.log.last())
        assertTrue(l.report().contains("2회"))
    }

    @Test fun doesNotActTwiceOnTheSamePicture() {
        val l = loop("""[{"when":{"type":"image","name":"coin"},"do":[{"type":"tap_match"}],"cooldown_ms":0}]""")
        t = 1000; val old = Canvas().coin(300, 300).frame(at = 990)
        l.pass(old); t += 100; l.pass(old); assertEquals(1, hands.log.size)
        l.pass(Canvas().coin(500, 300).frame(at = 1090)); assertEquals(2, hands.log.size)
        t += 600; l.pass(old); assertEquals(3, hands.log.size) // still screen: try again after a while
    }

    @Test fun firstRuleWinsAndNotAllCombine() {
        val l = loop("""[
          {"when":{"type":"all","of":[{"type":"color","x":10,"y":10,"color":"#ff0000"},{"type":"not","of":{"type":"image","name":"coin"}}]},"do":[{"type":"tap","x":1,"y":1}],"cooldown_ms":0},
          {"when":{"type":"always"},"do":[{"type":"tap","x":2,"y":2}],"cooldown_ms":0}]""")
        l.pass(Canvas().box(0, 0, 20, 20, 0xff0000).frame())
        l.pass(Canvas().box(0, 0, 20, 20, 0xff0000).coin(400, 400).frame(at = 1))
        l.pass(Canvas().frame(at = 2))
        assertEquals(listOf("tap 1,1", "tap 2,2", "tap 2,2"), hands.log)
    }

    @Test fun changeComparesWithThePreviousPass() {
        val l = loop("""[{"when":{"type":"change","region":{"x":0,"y":0,"w":200,"h":200}},"do":[{"type":"tap","x":1,"y":1}],"cooldown_ms":0}]""")
        val plain = Canvas().frame(); val hit = Canvas().box(0, 0, 200, 100, 0xffffff).frame()
        l.pass(plain); l.pass(plain); assertEquals(0, hands.log.size)
        l.pass(hit); assertEquals(1, hands.log.size)
        l.pass(hit); assertEquals(1, hands.log.size)
    }

    @Test fun everyWayOfStopping() {
        val always = """[{"when":{"type":"always"},"do":[{"type":"tap","x":1,"y":1}],"cooldown_ms":0,"max_times":3}]"""
        val f = Canvas().frame()
        loop(always).let { it.run { f }; assertTrue(it.ended!!.contains("횟수")); assertEquals(3, hands.log.count { it.startsWith("tap") }) }
        val many = always.replace("3}", "99999}")
        loop(many, maxMs = 1000).let { it.run { f }; assertTrue(it.ended!!.contains("시간")) }
        loop(many).let { it.run { null }; assertTrue(it.ended!!.contains("녹화")) }
        loop(many, """{"type":"image","name":"coin"}""").let { it.run { Canvas().coin(9, 9).frame() }; assertTrue(it.ended!!.contains("조건")) }
        hands.refuse = "거절"; loop(many).let { it.run { f }; assertEquals("거절", it.ended) }
        hands.log.clear(); hands.stop = "다른 앱"; loop(many).let { it.run { f }; assertEquals("다른 앱", it.ended); assertEquals(listOf("release all"), hands.log) }
    }

    @Test fun heldFingersFollowTheMatchTogether() {
        val road = """{"type":"color_area","region":{"x":0,"y":100,"w":1000,"h":20},"colors":["#2040c0","#a07050"],"tolerance":20,"min_ratio":0.05}"""
        val l = loop("""[
          {"when":$road,"do":[{"type":"hold","finger":"steer","x_map":[300,700,100,200],"y":600}],"cooldown_ms":0},
          {"when":{"type":"always"},"do":[{"type":"hold","finger":"steer","x":1,"y":600}],"cooldown_ms":0},
          {"when":{"type":"color","x":900,"y":500,"color":"#ff0000"},"do":[{"type":"hold","finger":"drift","x":800,"y":600}],"cooldown_ms":0},
          {"when":{"type":"always"},"do":[{"type":"release","finger":"drift"}],"cooldown_ms":0}]""")
        fun at(x: Int, rgb: Int) = Canvas().box(x, 90, 200, 40, rgb)
        l.pass(at(400, 0x2040c0).box(890, 490, 20, 20, 0xff0000).frame(at = 1))
        assertEquals(listOf("hold steer 150,600", "hold drift 800,600"), hands.log)
        hands.log.clear(); l.pass(at(800, 0xa07050).frame(at = 2))
        assertEquals(listOf("hold steer 200,600", "release drift"), hands.log)
        hands.log.clear(); l.pass(Canvas().frame(at = 3))
        assertEquals(listOf("hold steer 1,600", "release drift"), hands.log)
    }

    @Test fun aHeldFingerIsNotTakenOverWhileThePictureIsTheSame() {
        val l = loop("""[
          {"when":{"type":"image","name":"coin"},"do":[{"type":"hold","finger":"stick","x":290,"y":500}],"cooldown_ms":0},
          {"when":{"type":"always"},"do":[{"type":"hold","finger":"stick","x":213,"y":558}],"cooldown_ms":0}]""")
        t = 1000; val same = Canvas().coin(300, 300).frame(at = 990)
        repeat(4) { l.pass(same); t += 33 }
        assertEquals(4, hands.log.size); assertTrue(hands.log.toString(), hands.log.all { "290,500" in it })
    }

    @Test fun aJoystickFingerLandsOnItsMiddle() {
        val l = loop("""[{"when":{"type":"always"},"do":[{"type":"hold","finger":"stick","x":260,"y":540,"from":[213,558]}],"cooldown_ms":0}]""")
        l.pass(Canvas().frame()); assertEquals(listOf("hold stick 260,540 from 213,558"), hands.log)
        assertThrows(IllegalArgumentException::class.java) { loop("""[{"when":{"type":"always"},"do":[{"type":"hold","finger":"s","x":1,"y":1,"from":[2]}]}]""") }
    }

    @Test fun theReportTellsHowFarOffAColorWas() {
        val l = loop("""[{"when":{"type":"color_area","region":{"x":0,"y":0,"w":100,"h":100},"color":"#ff0000","min_ratio":0.5},"do":[{"type":"tap","x":1,"y":1}]}]""")
        l.pass(Canvas().box(0, 0, 100, 20, 0xff0000).frame()); l.pass(Canvas().frame(at = 1))
        assertTrue(l.report(), l.report().contains("최고 0.2000/필요 0.5000"))
    }

    @Test fun mainColorsAreTheRealOnes() {
        val c = Pixels.mainColors(Canvas().box(0, 0, 30, 30, 0x202020).box(0, 0, 30, 10, 0xffe000).frame(), Area(0, 0, 30, 30))
        assertEquals(listOf(0x202020, 0xffe000), c.map { it.first }); assertEquals(1 / 3.0, c[1].second, 0.001)
    }

    @Test fun notesKeepMistakesPerApp() {
        var stored = "broken"
        val n = Notes({ stored }, { stored = it })
        assertTrue(n.of("game").isEmpty())
        n.add("game", "슛이  골대를 넘음", "짧게 누르기"); n.add("game", "b", "c"); n.add("other", "x", "y")
        assertEquals("[1] 잘못: 슛이 골대를 넘음 → 다음엔: 짧게 누르기", n.of("game")[0].toString())
        n.change("game", 1, null, "상자 안에서만", again = true)
        assertEquals("[1] 잘못: 슛이 골대를 넘음 → 다음엔: 상자 안에서만 (2번 틀림)", Notes({ stored }, {}).of("game")[0].toString())
        n.remove("game", 1); assertEquals(listOf(2), n.of("game").map { it.id }); assertEquals(3, n.add("game", "d", "e").id)
        n.remove("other", 1); assertEquals(listOf("game"), n.apps())
        for (bad in listOf<() -> Any>({ n.add("game", " ", "x") }, { n.add("game", "x", "y".repeat(301)) }, { n.remove("game", 99) }, { n.change("game", 99, null, null, true) }))
            assertThrows(IllegalArgumentException::class.java) { bad() }
        repeat(Notes.MOST - 2) { n.add("game", "w", "b") }
        assertThrows(IllegalArgumentException::class.java) { n.add("game", "w", "b") }
    }

    @Test fun badRulesAreExplained() {
        fun msg(r: String) = assertThrows(IllegalArgumentException::class.java) { loop(r) }.message!!
        assertTrue(msg("""[{"when":{"type":"image","name":"gem"},"do":[{"type":"tap_match"}]}]""").contains("gem"))
        assertTrue(msg("""[{"when":{"type":"always"},"do":[{"type":"tap_match"}]}]""").contains("tap_match"))
        assertTrue(msg("""[{"when":{"type":"color","x":1,"y":1,"color":"red"},"do":[{"type":"tap","x":1,"y":1}]}]""").contains("#RRGGBB"))
        assertTrue(msg("""[{"when":{"type":"always"},"do":[{"type":"tap","x":1}]}]""").startsWith("규칙1"))
        assertTrue(msg("""[{"when":{"type":"always"},"do":[{"type":"hold","x":1,"y":1}]}]""").contains("finger"))
        assertTrue(msg("""[{"when":{"type":"always"},"do":[{"type":"hold","finger":"a","x_map":[0,9,0,9],"y":1}]}]""").contains("x_map"))
    }

    @Test fun guardStopsMoneyButNotOrdinaryButtons() {
        assertNotNull(Guard.refuse("com.shop", "결제하기")); assertNotNull(Guard.refuse("com.shop", "Buy now"))
        assertNotNull(Guard.refuse("com.android.vending", "1탭 구매")); assertNotNull(Guard.refuse("com.android.vending", "₩1,200"))
        assertNotNull(Guard.refuse("com.android.vending", null)); assertNotNull(Guard.refuse("com.kakaobank.channel", "확인"))
        assertNotNull(Guard.refuse("com.google.android.permissioncontroller", "허용")); assertNotNull(Guard.refuse(Guard.SELF, "시작"))
        assertNotNull(Guard.refuse("com.android.systemui", null)); assertNotNull(Guard.refuse(null, "확인")); assertTrue(Guard.hidden(null))
        assertNull(Guard.refuse("com.shop", "구매내역")); assertNull(Guard.refuse("com.google.android.youtube", "구독"))
        assertNull(Guard.refuse("com.game", null)); assertNull(Guard.refuse("com.android.vending", "설치"))
        assertNull(Guard.refuse("com.game", "Play"))
        // The owner's switch opens install and permission dialogs, and nothing that costs money.
        for (p in listOf("com.google.android.packageinstaller", "com.google.android.permissioncontroller")) {
            assertNotNull(Guard.refuse(p, "설치")); assertNull(Guard.refuse(p, "설치", true)); assertNotNull(Guard.refuse(p, null, true))
        }
        assertNotNull(Guard.refuse("com.shop", "결제하기", true)); assertNotNull(Guard.refuse("com.android.vending", "₩1,200", true))
        assertNotNull(Guard.refuse("com.kakaobank.channel", "확인", true)); assertNotNull(Guard.refuse(Guard.SELF, "맡기기", true))
        assertNull(Guard.refuse("com.android.vending", Guard.NO_BUTTON)); assertNotNull(Guard.refuse("com.kakaobank.channel", Guard.NO_BUTTON, true))
        assertNotNull(Guard.refusePassword("com.game", false)); assertNull(Guard.refusePassword("com.game", true))
        assertNotNull(Guard.refusePassword("com.android.vending", true))
    }

    @Test fun guardTellsTopUpFromBatteryCharging() {
        for (t in listOf("충전", "충전하기", "캐시 충전", "포인트를 충전", "다이아 충전하기", "10,000원 충전")) assertNotNull(t, Guard.refuse("com.game", t))
        for (t in listOf("앱 배터리 사용량 · 마지막으로 완전히 충전한 이후 0% 사용", "충전 중", "고속 충전", "배터리 충전 최적화")) assertNull(t, Guard.refuse("com.android.settings", t))
    }

    @Test fun searchIsFastEnough() {
        val f = Canvas(noise = 5).coin(1100, 700).frame()
        repeat(5) { coin.find(f) }
        val start = System.nanoTime(); repeat(10) { coin.find(f) }
        val ms = (System.nanoTime() - start) / 10e6
        println("full-screen search: %.1f ms".format(ms))
        assertTrue("$ms ms", ms < 150)
    }

    @Test fun aLookAheadCountsLongWhenNothingChanged() {
        val r = Ready<String>(maxAge = 3000, young = 1000, settle = 100, quiet = 300)
        assertTrue(r.due(1000, 1, 5, 0))
        assertNull(r.soon(1000, 1, 5, 0))
        r.put(1000, 1, 5, "a")
        assertEquals("a", r.get(3900, 1, 5, 0))
        assertFalse(r.due(1900, 1, 5, 0))
        assertTrue("renewed before it runs out", r.due(2100, 1, 5, 0))
        assertNull("too old", r.soon(4001, 1, 5, 0))
        assertNull("a touch may still be taking effect", r.get(1500, 1, 5, 1300))
        assertEquals(100L, r.soon(1500, 1, 5, 1300))
        assertEquals("the touch changed nothing", "a", r.get(1600, 1, 5, 1300))
        assertFalse("not while a touch takes effect", r.due(2100, 1, 5, 2050))
    }

    @Test fun aLookAheadIsCarefulWhenTheScreenKeepsChanging() {
        val r = Ready<String>(maxAge = 3000, young = 1000, settle = 100, quiet = 300)
        r.put(1000, 1, 5, "a")
        assertNull("a new window", r.soon(1100, 2, 5, 0))
        assertTrue(r.due(1100, 2, 5, 0))
        assertEquals("young enough", "a", r.get(2000, 1, 9, 0))
        assertNull("too old", r.get(2001, 1, 9, 0))
        assertTrue(r.due(1501, 1, 9, 0))
        assertNull("the touch may be what changed it", r.soon(1700, 1, 9, 1200))
        assertNull("it began right after a touch", r.soon(1700, 1, 9, 950))
        assertTrue("so look again soon", r.due(1301, 1, 9, 1200))
    }
}
