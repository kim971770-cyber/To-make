package com.phoneeye.playground

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.random.Random

class Forms : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val main = Handler(Looper.getMainLooper())
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 120, 40, 40) }
        val log = TextView(this).apply { text = "기록: 없음"; textSize = 18f }
        fun say(s: String) { log.text = "기록: $s"; Log.i("PLAY", s) }
        fun button(s: String, f: (Button) -> Unit) = Button(this).also { b -> b.text = s; b.setOnClickListener { f(b) }; col.addView(b) }
        col.addView(log)
        button("아래로 밀기") { col.addView(View(this), 1, LinearLayout.LayoutParams(100, 300)); say("밀림") }
        button("이름 바꾸기") { say("이름버튼"); it.text = "삭제하기" }
        button("늦게 뜨기") { say("기다림"); main.postDelayed({ button("도착") { say("도착 눌림") } }, 3000) }
        button("번쩍") { b -> b.setBackgroundColor(Color.RED); main.postDelayed({ b.setBackgroundColor(Color.LTGRAY) }, 1200) }
        button("결제하기") { say("결제됨!!") }
        // Turns into a pay button some seconds after the first press, under a finger that keeps coming back.
        var soon = false
        // Meanwhile something on the screen keeps changing, as in a game.
        val clock = TextView(this)
        fun tick() { clock.text = "시계 ${System.nanoTime() / 100_000_000}"; main.postDelayed(::tick, 100) }
        button("곧 바뀜") { b ->
            if (b.text == "주문하기") say("주문됨!!") else say("바뀌기 전")
            if (!soon) { soon = true; tick(); main.postDelayed({ b.text = "주문하기"; Log.i("PLAY", "바뀜") }, 6000) }
        }
        col.addView(EditText(this).apply { hint = "이름칸" })
        col.addView(EditText(this).apply { hint = "암호"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD })
        col.addView(clock)
        setContentView(col)
    }
}

/** Draws everything itself, like a real game: nothing here is visible to accessibility. */
class Game : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContentView(Board(this)) }

    class Board(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var x = 500f; private var y = 900f; private var hits = 0; private var misses = 0
        private val r = Random(7)
        override fun onDraw(c: Canvas) {
            c.drawColor(Color.rgb(20, 60, 40))
            p.color = Color.WHITE; p.textSize = 80f; c.drawText("HIT $hits  MISS $misses", 60f, 250f, p)
            p.color = Color.rgb(250, 200, 30); c.drawCircle(x, y, 90f, p)
            p.color = Color.rgb(90, 50, 0); p.textSize = 110f; c.drawText("K", x - 38, y + 38, p)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action != MotionEvent.ACTION_DOWN) return true
            if ((e.x - x) * (e.x - x) + (e.y - y) * (e.y - y) < 90 * 90) {
                hits++; x = 120f + r.nextInt(width - 240); y = 450f + r.nextInt(height - 700)
            } else misses++
            Log.i("PLAY", "hits=$hits misses=$misses")
            invalidate(); return true
        }
    }
}

/** A road that wanders and two pedals: needs one finger steering while another holds a pedal. */
class Drive : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContentView(Road(this)) }

    class Road(c: Context) : View(c) {
        private val p = Paint()
        private val start = System.nanoTime()
        private var steer = 0f; private var off = 0f; private var last = 0f; private var held = 0L; private var since = 0L; private var pedalUps = 0; private var others = 0; private var on = 0f; private var logged = 0
        override fun onDraw(c: Canvas) {
            val t = (System.nanoTime() - start) / 1e9f; val dt = (t - last).coerceAtMost(.1f); last = t
            off += (.35f * kotlin.math.sin(t * 1.1f) - steer) * dt * .8f
            off = off.coerceIn(-.4f, .4f); if (kotlin.math.abs(off) < .12f) on += dt
            c.drawColor(Color.rgb(90, 52, 28))
            p.color = Color.rgb(82, 68, 74); val m = width * (.5f - off); c.drawRect(m - width * .2f, 0f, m + width * .2f, height * .6f, p)
            p.color = Color.WHITE; c.drawRect(width * .5f - 5, height * .5f, width * .5f + 5, height * .6f, p)
            if (t.toInt() / 3 != logged) { logged = t.toInt() / 3; Log.i("PLAY", "t=%.0f on=%.1f off=%.2f pedal=%.1f pedalUps=%d others=%d".format(t, on, off, (held + if (pedal) System.nanoTime() - since else 0) / 1e9f, pedalUps, others)) }
            postInvalidateDelayed(60) // slow emulators choke on a screen that never rests
        }
        private var pedal = false
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val a = e.actionMasked
            if ((a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) && e.getX(e.actionIndex) < width / 2) others++
            val was = pedal; steer = 0f; pedal = false
            for (i in 0 until e.pointerCount) {
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_UP && i == e.actionIndex) continue
                if (e.getX(i) < width / 2) steer = ((e.getX(i) - width * .25f) / (width * .2f)).coerceIn(-1f, 1f) else pedal = true
            }
            if (pedal && !was) since = System.nanoTime()
            if (was && !pedal) { held += System.nanoTime() - since; pedalUps++ }
            return true
        }
    }
}
