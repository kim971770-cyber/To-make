package com.phoneeye.app

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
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
        val wide = (WIDTH * service.resources.displayMetrics.density).roundToInt()
        val full = LayoutParams.MATCH_PARENT
        strips = listOf(
            Triple(Gravity.TOP, full, wide), Triple(Gravity.BOTTOM, full, wide),
            Triple(Gravity.LEFT, wide, full), Triple(Gravity.RIGHT, wide, full),
        ).mapNotNull { (side, w, h) ->
            val p = LayoutParams(
                w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE,
            ).apply {
                gravity = side
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "Phone Eye"
            }
            val v = View(service).apply { setBackgroundColor(COLOR); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            // Without the band everything still works, so a phone that refuses it goes on.
            v.takeIf { runCatching { windows.addView(v, p) }.isSuccess }
        }
    }

    private fun clear() { strips.forEach { runCatching { windows.removeViewImmediate(it) } }; strips = emptyList() }

    private companion object {
        const val STAY = 20_000L
        const val WIDTH = 5
        const val COLOR = 0xFFE8743B.toInt()
    }
}
