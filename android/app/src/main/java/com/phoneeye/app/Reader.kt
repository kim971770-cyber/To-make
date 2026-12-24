package com.phoneeye.app

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.phoneeye.app.core.Area

class Element(val id: Int, val node: AccessibilityNodeInfo, val kind: String, val label: String, val area: Area) {
    val cx get() = area.x + area.w / 2
    val cy get() = area.y + area.h / 2
    override fun toString() = "[$id] $kind \"$label\" (${area.x},${area.y} ${area.w}x${area.h})"
}

class Snapshot(val space: Space, val pkg: String?, val elements: List<Element>, val keyboard: Boolean, val cut: Boolean, val missed: Boolean) {
    fun at(x: Int, y: Int): Element? = elements.filter { it.area.contains(x, y) }.minByOrNull { it.area.w * it.area.h }
    fun signature() = elements.joinToString("|") { "${it.kind}${it.label}${it.area}" }.hashCode()
}

/** Turns the accessibility tree into a short list. Ids are handed out once and never mean anything else. */
class Reader(private val service: EyeService) {
    private val ids = HashMap<String, Int>()
    private val known = LinkedHashMap<Int, Element>()
    private var nextId = 1

    fun front(): String? = service.windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .maxByOrNull { (if (it.isActive) 1000 else 0) + it.layer }?.root?.packageName?.toString()
        ?: service.rootInActiveWindow?.packageName?.toString()

    @Synchronized fun snapshot(): Snapshot {
        val space = Space.of(service)
        val out = ArrayList<Element>()
        val above = ArrayList<Rect>()
        val seen = HashMap<String, Int>()
        var keyboard = false
        var cut = false
        var missed = false

        fun visit(n: AccessibilityNodeInfo, depth: Int, covered: List<Rect>, insideTouch: Boolean) {
            if (depth > 60 || !n.isVisibleToUser) return
            if (out.size >= MAX) { cut = true; return }
            val r = Rect().also(n::getBoundsInScreen)
            val touch = n.isClickable || n.isLongClickable || n.isEditable || n.isCheckable
            val own = own(n)
            if (!r.isEmpty && r.intersect(0, 0, space.realW, space.realH) &&
                (touch || n.isScrollable || own.isNotEmpty() && !insideTouch) && covered.none { it.contains(r.centerX(), r.centerY()) }
            ) {
                val text = if (n.isPassword) "비밀번호 칸" else if (touch) label(n) else own
                val kind = kind(n, touch)
                val area = Area(space.x(r.left), space.y(r.top), space.x(r.right) - space.x(r.left), space.y(r.bottom) - space.y(r.top))
                val base = "${n.windowId}|${n.packageName}|${n.viewIdResourceName}|$kind|$text|$area"
                val nth = seen.merge(base, 1, Int::plus)
                val id = ids.getOrPut("$base|$nth") { nextId++ }
                val e = Element(id, n, kind, text, area)
                known.remove(id); known[id] = e
                out += e
            }
            for (i in 0 until n.childCount) {
                // A busy app may fail to answer in time; a button must not go missing without a word.
                val c = n.getChild(i) ?: n.getChild(i)
                if (c == null) missed = true else visit(c, depth + 1, covered, touch || insideTouch)
            }
        }

        for (w in service.windows.sortedByDescending { it.layer }) {
            val r = Rect().also(w::getBoundsInScreen)
            when (w.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> { keyboard = true; above += r; continue }
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> continue
                AccessibilityWindowInfo.TYPE_SYSTEM -> if (r.height() < space.realH / 5) continue // status and navigation bars
            }
            val root = w.root ?: continue
            visit(root, 0, above.toList(), false)
            above += r
        }
        while (known.size > 3000) known.remove(known.keys.first())
        if (ids.size > 6000) ids.values.retainAll(known.keys)
        return Snapshot(space, front(), out, keyboard, cut, missed)
    }

    /**
     * What a finger at this real pixel would press right now. Much quicker than a whole look:
     * it only follows the parts of the screen that lie under the point. Null when nothing there says what it is.
     */
    fun labelAt(x: Int, y: Int): String? {
        var best: AccessibilityNodeInfo? = null
        var size = Long.MAX_VALUE
        var bestTouch = false
        fun visit(n: AccessibilityNodeInfo, depth: Int, insideTouch: Boolean) {
            if (depth > 60 || !n.isVisibleToUser) return
            val r = Rect().also(n::getBoundsInScreen)
            val touch = n.isClickable || n.isLongClickable || n.isEditable || n.isCheckable
            if (r.contains(x, y) && (touch || n.isScrollable || !insideTouch && own(n).isNotEmpty())) {
                val area = r.width().toLong() * r.height()
                if (area <= size) { best = n; size = area; bestTouch = touch }
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                c.getBoundsInScreen(r)
                if (r.contains(x, y)) visit(c, depth + 1, touch || insideTouch)
            }
        }
        for (w in service.windows.sortedByDescending { it.layer }) {
            val r = Rect().also(w::getBoundsInScreen)
            if (!r.contains(x, y) || w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            visit(w.root ?: continue, 0, false)
            break
        }
        // Finding it may use what Android remembers, which every reported change clears. Its words are asked anew, and last,
        // because the time from here to the touch is the time in which a button can still turn into another.
        return best?.let { it.refresh(); if (it.isPassword) "비밀번호 칸" else if (bestTouch) label(it, true) else own(it) }?.ifEmpty { null }
    }

    /** The words on a button, or those of the parts it is made of. */
    private fun label(n: AccessibilityNodeInfo, anew: Boolean = false): String {
        val own = own(n)
        if (own.isNotEmpty()) return own
        val parts = ArrayList<String>()
        fun walk(c: AccessibilityNodeInfo, depth: Int) {
            if (depth > 12 || parts.size >= 8) return
            for (i in 0 until c.childCount) {
                val k = c.getChild(i) ?: continue
                if (anew && !k.refresh() || !k.isVisibleToUser) continue
                val t = own(k)
                if (t.isNotEmpty()) parts += t
                if (!k.isClickable) walk(k, depth + 1)
            }
        }
        walk(n, 0)
        return parts.joinToString(" · ").take(200)
    }

    /** The same thing on the screen as it is now, or null when it is gone or says something else. */
    @Synchronized fun resolve(id: Int, now: Snapshot): Element? {
        now.elements.firstOrNull { it.id == id }?.let { return it }
        val old = known[id] ?: return null
        if (!old.node.refresh()) return null
        return now.elements.firstOrNull { it.node == old.node && it.label == old.label }
    }

    @Synchronized fun everKnew(id: Int) = id in known

    private fun own(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return ""
        val t = n.text?.toString()?.trim().orEmpty()
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (n.isShowingHintText || t.isEmpty()) n.hintText?.toString()?.trim().orEmpty() else ""
        return t.ifEmpty { d }.ifEmpty { hint }.replace(Regex("\\s+"), " ").take(200)
    }

    private fun kind(n: AccessibilityNodeInfo, touch: Boolean): String {
        val base = when {
            n.isEditable -> "입력칸"
            n.isCheckable -> if (n.isChecked) "켜짐" else "꺼짐"
            touch -> "버튼"
            n.isScrollable -> "스크롤"
            else -> "글"
        }
        return base + (if (n.isSelected) "(선택됨)" else "") + if (touch && !n.isEnabled) "(비활성)" else ""
    }

    private companion object { const val MAX = 250 }
}
