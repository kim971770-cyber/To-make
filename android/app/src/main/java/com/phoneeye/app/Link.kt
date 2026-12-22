package com.phoneeye.app

import android.os.Handler
import android.os.Looper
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
    private val http = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).connectTimeout(15, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var tries = 0
    private val again = Runnable { open() }

    fun start() = main.post { shut(); tries = 0; open() }
    fun stop() = main.post { shut(); state = "꺼짐" }
    /** The network came back: do not sit out the rest of the delay. */
    fun hurry() = main.post { if (prefs.on && socket == null) { tries = 0; main.removeCallbacks(again); open() } }

    private fun shut() {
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
            override fun onOpen(webSocket: WebSocket, response: Response) = ours(webSocket) { tries = 0; state = "연결됨" }

            override fun onMessage(webSocket: WebSocket, text: String) = ours(webSocket) {
                val m = JSONObject(text)
                onCall(m.getString("tool"), m.optJSONObject("args") ?: JSONObject()) { content, isError ->
                    webSocket.send(JSONObject().put("id", m.getString("id")).put("content", content).put("isError", isError).toString())
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code == 4000) ours(webSocket) { socket = null; prefs.on = false; state = "다른 기기가 같은 주소로 연결되어 꺼짐" }
                else lost(webSocket, "연결 끊김")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                lost(webSocket, if (response != null) "서버 응답 ${response.code}" else "서버에 닿지 않음")
        })
    }

    private fun ours(w: WebSocket, block: () -> Unit) { main.post { if (w === socket) block() } }

    private fun lost(w: WebSocket, why: String) = ours(w) {
        socket = null
        val delay = (1000L shl tries.coerceAtMost(5)).coerceAtMost(30_000)
        tries++
        state = "$why · ${delay / 1000}초 뒤 다시 연결"
        main.postDelayed(again, delay)
    }

    companion object {
        @Volatile var state = "꺼짐"; private set
    }
}
