package com.phoneeye.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.phoneeye.app.core.Frame
import com.phoneeye.app.core.Guard
import org.json.JSONArray
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Reads the screen, moves the finger, and answers Claude. */
class EyeService : AccessibilityService() {
    val reader = Reader(this)
    private lateinit var link: Link
    private lateinit var tools: Tools
    private lateinit var edge: Edge
    private lateinit var callbacks: HandlerThread
    lateinit var fingers: Fingers; private set
    private val work = Executors.newSingleThreadExecutor()
    private val side = Executors.newCachedThreadPool()
    @Volatile private var frontHidden = false
    @Volatile var lastEvent = 0L; private set
    /** How often the system reported new or changed windows, and changed contents. */
    @Volatile var windowEvents = 0; private set
    @Volatile var contentEvents = 0; private set

    override fun onServiceConnected() {
        callbacks = HandlerThread("callbacks").apply { start() }
        fingers = Fingers(this, Handler(callbacks.looper))
        tools = Tools(this)
        edge = Edge(this) { tools.rulesRunning() }
        link = Link(Prefs(this)) { tool, args, reply ->
            val received = SystemClock.uptimeMillis()
            // Stopping the reflex loop must never queue behind a slow action or a waiting status.
            (if (tool.startsWith("rules_")) side else work).execute {
                edge.show()
                val (content, isError) = try {
                    tools.run(tool, args, received) to false
                } catch (e: Refused) {
                    (e.content ?: Tools.text(e.message!!)) to true
                } catch (e: Exception) {
                    Tools.text("폰에서 오류가 났습니다: ${e.message ?: e.javaClass.simpleName}") to true
                }
                reply(content, isError)
            }
        }
        now = this
        link.start()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { link.hurry() }
        override fun onLost(network: Network) { link.cut() }
    }

    fun connectionChanged() {
        if (Prefs(this).on) link.start() else { tools.stopRules("사용자가 연결을 끔"); link.stop(); edge.close() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        lastEvent = SystemClock.uptimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) contentEvents++ else windowEvents++
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) frontHidden = Guard.hidden(reader.front())
    }

    /** The recording is kept only for apps Claude may see. */
    fun mayRecord() = !frontHidden && Prefs(this).on

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || !tools.rulesRunning()) return false
        if (event.action == KeyEvent.ACTION_DOWN) tools.stopRules("사용자가 볼륨 내리기로 멈춤")
        return true
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        now = null
        if (::link.isInitialized) {
            tools.stopRules("접근성 권한이 꺼짐")
            edge.close()
            link.stop()
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
            callbacks.quitSafely()
        }
        work.shutdown(); side.shutdown()
        super.onDestroy()
    }

    /**
     * One finger along a line, in real pixels. Null when done, else why not.
     * [among]: held fingers may come down meanwhile. Android cancels a running gesture when the same app sends another, so all must go through [fingers].
     */
    fun finger(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long, among: Boolean = false): String? {
        if (among || fingers.busy) return if (fingers.line(x1, y1, x2, y2, ms)) null else "다른 손가락을 누르고 있던 중에 끊겼습니다." // a gesture of its own would lift the held ones
        val path = Path().apply { moveTo(x1, y1); if (x1 != x2 || y1 != y2) lineTo(x2, y2) }
        val done = CountDownLatch(1)
        var ok = false
        val sent = dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            },
            Handler(callbacks.looper),
        )
        return when {
            !sent -> "안드로이드가 동작을 받지 않았습니다. 앱의 접근성 권한을 껐다 켜야 할 수 있습니다."
            !done.await(ms + 3000, TimeUnit.MILLISECONDS) -> "안드로이드가 3초 안에 답하지 않았습니다. 눌렸을 수도 있으니 화면을 확인하세요."
            !ok -> "다른 터치가 끼어들었습니다. 사용자가 화면을 만지는 중일 수 있습니다."
            else -> null
        }
    }

    /** The newest picture: from the stream, or a single screenshot when recording is off. */
    fun picture(): Frame? {
        if (ScreenService.now != null) return ScreenService.latest
        repeat(3) {
            var frame: Frame? = null
            var tooSoon = false
            val done = CountDownLatch(1)
            takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : TakeScreenshotCallback {
                override fun onSuccess(s: ScreenshotResult) {
                    s.hardwareBuffer.use { hb ->
                        val hard = Bitmap.wrapHardwareBuffer(hb, s.colorSpace)
                        if (hard != null) {
                            val space = Space.of(this@EyeService)
                            val soft = hard.copy(Bitmap.Config.ARGB_8888, false)
                            val small = Bitmap.createScaledBitmap(soft, space.w, space.h, true)
                            val bytes = ByteArray(small.byteCount)
                            small.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
                            frame = Frame(space.w, space.h, bytes, SystemClock.uptimeMillis())
                        }
                    }
                    done.countDown()
                }
                override fun onFailure(code: Int) { tooSoon = code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT; done.countDown() }
            })
            done.await(5, TimeUnit.SECONDS)
            if (frame != null || !tooSoon) return frame
            Thread.sleep(400)
        }
        return null
    }

    companion object {
        @Volatile var now: EyeService? = null; private set
    }
}

/** An action that was not done, with the reason, and the screen when that helps. */
class Refused(message: String, val content: JSONArray? = null) : Exception(message)
