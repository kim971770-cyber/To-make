package com.phoneeye.app

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.GradientDrawable.Orientation
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * A band around the screen that tells the owner that Claude is using the device.
 * It takes no touches, and it stands still, because Phone Eye itself waits for the screen to rest.
 */
class Edge(private val service: AccessibilityService, private val busy: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private var strips = emptyList<View>()
    private val hide = object : Runnable {
        override fun run() { if (busy()) main.postDelayed(this, STAY) else clear() }
    }

    /** Shows the band, or keeps it up. Returns once it is on the screen, so that it is not taken for a change there. */
    fun show() {
        val drawn = CountDownLatch(1)
        var fresh = false
        main.post {
            main.removeCallbacks(hide); main.postDelayed(hide, STAY)
            if (strips.isNotEmpty()) return@post drawn.countDown()
            fresh = true
            put()
            var left = strips.size
            if (left == 0) drawn.countDown()
            strips.forEach { v -> v.viewTreeObserver.registerFrameCommitCallback { main.post { if (--left == 0) drawn.countDown() } } }
        }
        if (drawn.await(2, TimeUnit.SECONDS) && fresh) Thread.sleep(100)
    }

    fun close() { main.post { main.removeCallbacks(hide); clear() } }

    /** Four thin windows: one see-through window over a whole game would slow the game down. */
    private fun put() {
        // As wide in the pictures Claude sees on a small screen as on a large one.
        val long = service.resources.displayMetrics.run { maxOf(widthPixels, heightPixels) }
        val wide = (long * GLOW_PART).roundToInt()
        val full = LayoutParams.MATCH_PARENT
        strips = listOf(
            Side(Gravity.TOP, full, wide, Orientation.TOP_BOTTOM), Side(Gravity.BOTTOM, full, wide, Orientation.BOTTOM_TOP),
            Side(Gravity.LEFT, wide, full, Orientation.LEFT_RIGHT), Side(Gravity.RIGHT, wide, full, Orientation.RIGHT_LEFT),
        ).mapNotNull { (side, w, h, inward) ->
            val p = LayoutParams(
                w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_KEEP_SCREEN_ON or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = side
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "Phone Eye"
            }
            val v = View(service).apply { background = glow(inward); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            // Without the band everything still works, so a phone that refuses it goes on.
            v.takeIf { runCatching { windows.addView(v, p) }.isSuccess }
        }
    }

    /** Solid at the rim, then fading out toward the middle of the screen. */
    private fun glow(inward: Orientation) = GradientDrawable().apply {
        orientation = inward
        val stops = floatArrayOf(0f, CORE, 0.35f, 0.55f, 0.75f, 1f)
        val alphas = intArrayOf(255, 230, 130, 70, 25, 0)
        setColors(IntArray(stops.size) { (alphas[it] shl 24) or COLOR }, stops)
    }

    private data class Side(val gravity: Int, val width: Int, val height: Int, val inward: Orientation)

    private fun clear() { strips.forEach { runCatching { windows.removeViewImmediate(it) } }; strips = emptyList() }

    private companion object {
        const val STAY = 20_000L
        const val GLOW_PART = 30f / 1280
        const val CORE = 0.13f
        const val COLOR = 0xFF6A00 // fluorescent orange, without alpha
    }
}
