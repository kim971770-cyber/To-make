package com.phoneeye.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Several fingers that stay on the screen, each moving on its own.
 * Android only takes finished gestures, so a held finger is a chain of short strokes that continue each other.
 */
class Fingers(private val service: AccessibilityService, private val callbacks: Handler) {
    private class Finger(startX: Float, startY: Float) {
        var x = startX.roundToInt().toFloat(); var y = startY.roundToInt().toFloat()
        var toX = x; var toY = y
        /** When [toX],[toY] should be reached; a past time means at once. */
        var arrive = 0L
        /** The finger lifts by itself when nobody renews it before this time. */
        var until = 0L
        var lift = false
        var stroke: StrokeDescription? = null
    }

    private val down = LinkedHashMap<String, Finger>()
    private var running = false
    /** How often Android broke off fingers that should have stayed down. */
    @Volatile var dropped = 0; private set
    /** When a finger last went down or up; moving one that is down presses nothing. */
    @Volatile var touched = 0L; private set

    val busy get() = synchronized(down) { down.isNotEmpty() }
    fun isDown(name: String) = synchronized(down) { down[name]?.lift == false }

    /** Puts a finger down, or moves it there when it is down already. It stays for [ms] unless renewed. */
    fun hold(name: String, x: Float, y: Float, ms: Long) = synchronized(down) {
        val f = down[name]?.takeIf { !it.lift } ?: if (name in down || down.size >= MOST) return@synchronized else Finger(x, y).also { down[name] = it }
        f.toX = x.roundToInt().toFloat(); f.toY = y.roundToInt().toFloat(); f.arrive = 0; f.until = SystemClock.uptimeMillis() + ms
        go()
    }

    fun release(name: String) = synchronized(down) { down[name]?.lift = true }
    fun releaseAll() = synchronized(down) { down.values.forEach { it.lift = true } }

    /** One more finger along a line while others stay down. Returns when it is up again. */
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        val f = Finger(x1, y1).apply { toX = x2; toY = y2; arrive = end; until = end }
        synchronized(down) { if (LINE in down || down.size >= MOST) return false; down[LINE] = f; go() }
        while (SystemClock.uptimeMillis() < end + 1000) {
            if (synchronized(down) { down[LINE] !== f }) return true
            Thread.sleep(5)
        }
        return false
    }

    private fun go() {
        if (running) return
        running = true
        thread(name = "fingers") {
            while (true) {
                val g = synchronized(down) { next().also { if (it == null) running = false } } ?: break
                if (!send(g)) synchronized(down) { dropped++; down.clear() } // the owner touched the screen; start afresh when asked again
            }
        }
    }

    /** The next short piece for every finger. All that were down must appear in it, or Android drops the chain. */
    private fun next(): GestureDescription? {
        down.values.removeAll { it.lift && (it.stroke == null || !it.stroke!!.willContinue()) }
        if (down.isEmpty()) return null
        val t = SystemClock.uptimeMillis()
        val b = GestureDescription.Builder()
        for (f in down.values) {
            if (t >= f.until) f.lift = true
            if (f.lift || f.stroke == null) touched = t + PIECE
            // A game reads touches once per frame. A finger that lands and slides within one frame seems to land where the slide ended.
            val part = if (f.stroke == null && !f.lift) 0f else if (f.arrive <= t + PIECE) 1f else PIECE.toFloat() / (f.arrive - t)
            // Whole pixels: the next piece must start exactly where Android thinks this one ended.
            var nx = (f.x + (f.toX - f.x) * part).roundToInt().toFloat()
            val ny = (f.y + (f.toY - f.y) * part).roundToInt().toFloat()
            // A piece without any movement has no events to send, and Android reports it as cancelled.
            if (nx == f.x && ny == f.y) nx += if (nx > f.toX || nx >= 2 && nx == f.toX) -1 else 1
            val path = Path().apply { moveTo(f.x, f.y); lineTo(nx, ny) }
            // Strokes that start at 0 must all be continuations, so a new finger comes a moment later.
            f.stroke = f.stroke?.continueStroke(path, 0, PIECE, !f.lift) ?: StrokeDescription(path, 1, PIECE - 1, !f.lift)
            f.x = nx; f.y = ny
            b.addStroke(f.stroke!!)
        }
        return b.build()
    }

    private fun send(g: GestureDescription): Boolean {
        val done = CountDownLatch(1)
        var ok = false
        val sent = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(d: GestureDescription?) { done.countDown() }
        }, callbacks)
        val answered = sent && done.await(PIECE + 2000, TimeUnit.MILLISECONDS)
        if (!ok) Log.w("PhoneEye", "fingers dropped: " + if (!sent) "not accepted" else if (!answered) "no answer" else "cancelled")
        return ok
    }

    companion object {
        private const val PIECE = 30L
        private const val MOST = 5
        private const val LINE = " line"
    }
}
