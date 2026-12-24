package com.phoneeye.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Keeps the socket to the relay open. All state lives on the main thread. */
class Link(private val prefs: Prefs, private val onCall: (tool: String, args: JSONObject, reply: (JSONArray, Boolean) -> Unit) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().pingInterval(10, TimeUnit.SECONDS).connectTimeout(15, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var tries = 0
    private var connected = false
    /**
     * The last answers and when they were ready. A connection can be dead for a while before anyone notices, and what
     * is sent then is lost, so these go out again over the next one. The relay ignores answers it already has.
     */
    private val recent = ArrayDeque<Pair<Long, String>>()
    private val again = Runnable { open() }

    fun start() = main.post { shut(); tries = 0; open() }
    fun stop() = main.post { shut(); state = "꺼짐" }
    /** The network came back: do not sit out the rest of the delay. */
    fun hurry() = main.post { if (prefs.on && socket == null) { tries = 0; main.removeCallbacks(again); open() } }

    /** Over the connection there is now, which need not be the one the call came in on. */
    private fun answer(text: String) = main.post {
        recent += SystemClock.elapsedRealtime() to text
        while (recent.size > 4) recent.removeFirst()
        if (connected) socket?.send(text)
    }

    /** The network went away: the socket is dead, whatever it says. */
    fun cut() = main.post { socket?.cancel() }

    private fun shut() {
        connected = false
        main.removeCallbacks(again)
        val s = socket
        socket = null
        s?.close(1000, null)
    }

    private fun open() {
        if (!prefs.on || prefs.relay.isEmpty() || socket != null) return
        state = "연결 중"
        val request = Request.Builder().url(prefs.relay + "/phone").header("Authorization", "Bearer ${prefs.key}").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = ours(webSocket) {
                tries = 0; state = "연결됨"; connected = true
                val t = SystemClock.elapsedRealtime()
                recent.removeAll { t - it.first > KEEP }
                recent.forEach { webSocket.send(it.second) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) = ours(webSocket) {
                val m = JSONObject(text)
                onCall(m.getString("tool"), m.optJSONObject("args") ?: JSONObject()) { content, isError ->
                    answer(JSONObject().put("id", m.getString("id")).put("content", content).put("isError", isError).toString())
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code == 4000) ours(webSocket) { socket = null; connected = false; prefs.on = false; state = "다른 기기가 같은 주소로 연결되어 꺼짐" }
                else lost(webSocket, "연결 끊김")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                lost(webSocket, if (response != null) "서버 응답 ${response.code}" else "서버에 닿지 않음")
        })
    }

    private fun ours(w: WebSocket, block: () -> Unit) { main.post { if (w === socket) block() } }

    private fun lost(w: WebSocket, why: String) = ours(w) {
        socket = null; connected = false
        val delay = (1000L shl tries.coerceAtMost(5)).coerceAtMost(30_000)
        tries++
        state = "$why · ${delay / 1000}초 뒤 다시 연결"
        main.postDelayed(again, delay)
    }

    companion object {
        /** The relay waits no longer than this for an answer. */
        private const val KEEP = 55_000L
        @Volatile var state = "꺼짐"; private set
    }
}
