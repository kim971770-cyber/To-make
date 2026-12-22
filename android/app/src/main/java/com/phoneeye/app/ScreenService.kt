package com.phoneeye.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import com.phoneeye.app.core.Frame
import com.phoneeye.app.core.Grid
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max

class KeyFrame(val at: Long, val jpeg: ByteArray, val grid: Grid)

/** Watches the screen as a stream. Android hands over a picture only when something was drawn. */
class ScreenService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var queued = false
    private var lastTake = 0L
    private var lastGrid: Grid? = null
    private val ring = ArrayDeque<KeyFrame>()

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("screen").apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP_ALL -> {
                Prefs(this).on = false
                EyeService.now?.connectionChanged()
                stopSelf()
            }
            START -> begin(intent)
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "화면 보기", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ScreenService::class.java).setAction(STOP_ALL), PendingIntent.FLAG_IMMUTABLE)
        startForeground(
            1,
            Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentTitle("Claude가 화면을 볼 수 있습니다")
                .setContentText("자동 반응은 볼륨 내리기 버튼으로도 멈춥니다").setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "모두 중지", stop).build()).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>(DATA) ?: return stopSelf()
        release()
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data) ?: return stopSelf()
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (projection === p) stopSelf() }
        }, handler)
        now = this
        handler.post { resize() }
        getSystemService(DisplayManager::class.java).registerDisplayListener(listener, handler)
    }

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) resize() }
    }

    /** Opens the stream, or reshapes it after a rotation so that the picture always fills it. */
    private fun resize() {
        val p = projection ?: return
        val s = Space.of(this)
        val old = reader
        if (old != null && old.width == s.w && old.height == s.h) return
        val r = ImageReader.newInstance(s.w, s.h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ queue() }, handler)
        reader = r
        lastGrid = null
        val d = display
        if (d == null) {
            display = p.createVirtualDisplay("phone-eye", s.w, s.h, 160, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        } else {
            d.resize(s.w, s.h, 160)
            d.surface = r.surface
        }
        old?.close()
    }

    /** Limits the rate, but never loses the last picture of a movement. */
    private fun queue() {
        if (queued) return
        queued = true
        val gap = if (fast) 40 else 100
        handler.postDelayed({ queued = false; take() }, (lastTake + gap - SystemClock.uptimeMillis()).coerceAtLeast(0))
    }

    private fun take() {
        lastTake = SystemClock.uptimeMillis()
        val image = reader?.acquireLatestImage() ?: return
        val f = image.use(::unpack)
        latest = f
        val g = Grid.of(f)
        val moved = lastGrid?.diff(g) ?: 1.0
        lastGrid = g
        if (moved > STILL) lastMove = f.at
        remember(f, g, 200)
        // Nothing arrives once the screen is still, so come back for the final state.
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, 300)
    }

    private val settle = Runnable { latest?.let { remember(it, lastGrid ?: return@let, 0) } }

    private fun remember(f: Frame, g: Grid, minGap: Long) {
        if (f.at - lastCommand > IDLE_MS || EyeService.now?.mayRecord() != true) {
            synchronized(ring) { ring.clear() }
            return
        }
        val last = synchronized(ring) { ring.lastOrNull() }
        if (last != null && (f.at - last.at < minGap || last.grid.diff(g) <= STILL)) return
        val k = KeyFrame(f.at, jpeg(f, 55), g)
        synchronized(ring) {
            ring.addLast(k)
            while (ring.size > 150 || ring.first().at < f.at - KEEP_MS) ring.removeFirst()
        }
    }

    fun recent(ms: Long): List<KeyFrame> {
        val from = SystemClock.uptimeMillis() - ms
        return synchronized(ring) {
            // What was on screen when the span began was drawn before it.
            val before = ring.lastOrNull { it.at < from }
            listOfNotNull(before) + ring.filter { it.at >= from }
        }
    }

    private fun release() {
        val p = projection
        projection = null
        handler.post { display?.release(); display = null; reader?.close(); reader = null }
        p?.stop()
    }

    override fun onDestroy() {
        if (now === this) { now = null; latest = null }
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(listener)
        release()
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val START = "start"
        const val STOP_ALL = "stop_all"
        const val DATA = "data"
        const val STILL = 0.002
        private const val CHANNEL = "screen"
        private const val IDLE_MS = 120_000L
        private const val KEEP_MS = 30_000L

        @Volatile var now: ScreenService? = null; private set
        @Volatile var latest: Frame? = null; private set
        @Volatile var lastMove = 0L; private set
        @Volatile var lastCommand = Long.MIN_VALUE / 2
        /** Rules need quicker pictures than Claude does. */
        @Volatile var fast = false

        fun unpack(image: Image): Frame {
            val w = image.width; val h = image.height
            val plane = image.planes[0]
            val out = ByteArray(w * h * 4)
            val buf = plane.buffer
            for (y in 0 until h) { buf.position(y * plane.rowStride); buf.get(out, y * w * 4, w * 4) }
            return Frame(w, h, out, SystemClock.uptimeMillis())
        }

        fun jpeg(f: Frame, quality: Int): ByteArray {
            val b = Bitmap.createBitmap(f.w, f.h, Bitmap.Config.ARGB_8888)
            b.copyPixelsFromBuffer(ByteBuffer.wrap(f.rgba))
            val out = ByteArrayOutputStream(200_000)
            b.compress(Bitmap.CompressFormat.JPEG, quality, out)
            b.recycle()
            return out.toByteArray()
        }
    }
}

/** The coordinates Claude sees: the display scaled so that its long side is at most 1280. */
class Space(val w: Int, val h: Int, val realW: Int, val realH: Int) {
    fun realX(x: Int) = (x + .5f) * realW / w
    fun realY(y: Int) = (y + .5f) * realH / h
    fun x(real: Int) = real * w / realW
    fun y(real: Int) = real * h / realH

    companion object {
        fun of(c: Context): Space {
            val m = android.graphics.Point()
            @Suppress("DEPRECATION")
            c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(m)
            val s = (1280.0 / max(m.x, m.y)).coerceAtMost(1.0)
            return Space((m.x * s).toInt() and 1.inv(), (m.y * s).toInt() and 1.inv(), m.x, m.y)
        }
    }
}
