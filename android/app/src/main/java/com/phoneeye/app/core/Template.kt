package com.phoneeye.app.core

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** A remembered part of the screen that can be found again anywhere on it. */
class Template private constructor(val w: Int, val h: Int, private val gray: IntArray) {
    private val step = if (min(w, h) >= 48) 4 else 2
    private val sw = w / step
    private val sh = h / step
    private val small = IntArray(sw * sh) { block(gray, w, it % sw * step, it / sw * step) }

    private fun block(px: IntArray, stride: Int, x: Int, y: Int): Int {
        var s = 0
        for (dy in 0 until step) for (dx in 0 until step) s += px[(y + dy) * stride + x + dx]
        return s / (step * step)
    }

    /** Best place in the area, with a 0..1 score. Null when the area is smaller than the template. */
    fun find(f: Frame, area: Area = Area(0, 0, f.w, f.h)): Spot? {
        val a = area.clip(f.w, f.h)
        if (a.w < w || a.h < h) return null
        val full = IntArray(a.w * a.h) { f.gray(a.x + it % a.w, a.y + it / a.w) }
        val fw = a.w / step; val fh = a.h / step
        val shrunk = IntArray(fw * fh) { block(full, a.w, it % fw * step, it / fw * step) }

        // Coarse pass: keep a few separate candidates, since shrinking blurs the winner.
        val tops = ArrayList<IntArray>() // x, y, sad
        for (y in 0..fh - sh) for (x in 0..fw - sw) {
            val limit = if (tops.size < KEEP) Int.MAX_VALUE else tops.last()[2]
            var sad = 0
            var ty = 0
            while (ty < sh && sad < limit) {
                val o = (y + ty) * fw + x; val t = ty * sw
                for (tx in 0 until sw) sad += abs(shrunk[o + tx] - small[t + tx])
                ty++
            }
            if (sad >= limit) continue
            val close = tops.indexOfFirst { abs(it[0] - x) <= 2 && abs(it[1] - y) <= 2 }
            if (close >= 0) { if (tops[close][2] <= sad) continue; tops.removeAt(close) }
            tops.add(intArrayOf(x, y, sad)); tops.sortBy { it[2] }
            if (tops.size > KEEP) tops.removeAt(KEEP)
        }

        var best: Spot? = null
        for (c in tops) {
            val cx = c[0] * step; val cy = c[1] * step
            for (y in (cy - step).coerceAtLeast(0)..min(cy + step, a.h - h))
                for (x in (cx - step).coerceAtLeast(0)..min(cx + step, a.w - w)) {
                    val s = score(full, a.w, x, y)
                    if (best == null || s > best!!.score) best = Spot(a.x + x + w / 2, a.y + y + h / 2, s)
                }
        }
        return best
    }

    /** Shape must correlate and brightness must agree, so a greyed-out button is not taken for a live one. */
    private fun score(px: IntArray, stride: Int, x: Int, y: Int): Double {
        var n = 0; var a = 0.0; var b = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0; var off = 0.0
        val skip = if (w * h > 4096) 2 else 1
        for (ty in 0 until h step skip) for (tx in 0 until w step skip) {
            val p = px[(y + ty) * stride + x + tx].toDouble(); val t = gray[ty * w + tx].toDouble()
            n++; a += p; b += t; aa += p * p; bb += t * t; ab += p * t; off += abs(p - t)
        }
        val d = sqrt((aa - a * a / n) * (bb - b * b / n))
        val shape = if (d < 1e-6) 0.0 else (ab - a * b / n) / d
        return min(shape, 1 - off / n / 100).coerceIn(0.0, 1.0)
    }

    companion object {
        private const val KEEP = 6
        const val MIN = 24

        fun cut(f: Frame, area: Area): Template {
            val a = area.clip(f.w, f.h)
            require(a.w >= MIN && a.h >= MIN) { "너무 작습니다. 가로세로 ${MIN} 이상으로 잡으세요." }
            require(a.w <= 400 && a.h <= 400) { "너무 큽니다. 특징 있는 부분만 400 이하로 잡으세요." }
            val gray = IntArray(a.w * a.h) { f.gray(a.x + it % a.w, a.y + it / a.w) }
            val mean = gray.average()
            require(sqrt(gray.sumOf { (it - mean) * (it - mean) } / gray.size) >= 8) { "무늬가 거의 없는 부분이라 다시 찾을 수 없습니다. 글자나 그림이 들어가게 잡으세요." }
            return Template(a.w, a.h, gray)
        }
    }
}
