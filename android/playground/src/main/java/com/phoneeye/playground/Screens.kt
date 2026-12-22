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
        button("아래로 밀기") { val gap = View(this); gap.minimumHeight = 300; col.addView(gap, 1); say("밀림") }
        button("이름 바꾸기") { say("이름버튼"); it.text = "삭제하기" }
        button("늦게 뜨기") { say("기다림"); main.postDelayed({ button("도착") { say("도착 눌림") } }, 3000) }
        button("번쩍") { b -> b.setBackgroundColor(Color.RED); main.postDelayed({ b.setBackgroundColor(Color.LTGRAY) }, 1200) }
        button("결제하기") { say("결제됨!!") }
        col.addView(EditText(this).apply { hint = "이름칸" })
        col.addView(EditText(this).apply { hint = "암호"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD })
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
