package com.phoneeye.app.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One picture of the screen, RGBA, tightly packed. */
class Frame(val w: Int, val h: Int, val rgba: ByteArray, val at: Long) {
    fun r(x: Int, y: Int) = rgba[(y * w + x) * 4].toInt() and 255
    fun g(x: Int, y: Int) = rgba[(y * w + x) * 4 + 1].toInt() and 255
    fun b(x: Int, y: Int) = rgba[(y * w + x) * 4 + 2].toInt() and 255
    fun gray(x: Int, y: Int) = (r(x, y) * 77 + g(x, y) * 150 + b(x, y) * 29) shr 8
    fun has(x: Int, y: Int) = x in 0 until w && y in 0 until h
}

data class Area(val x: Int, val y: Int, val w: Int, val h: Int) {
    fun clip(fw: Int, fh: Int): Area {
        val l = x.coerceIn(0, fw); val t = y.coerceIn(0, fh)
        return Area(l, t, (x + w).coerceIn(l, fw) - l, (y + h).coerceIn(t, fh) - t)
    }
    fun contains(px: Int, py: Int) = px in x until x + w && py in y until y + h
}

/** [mx],[my]: the middle of everything that matched, which need not be a matching point itself. */
data class Spot(val x: Int, val y: Int, val score: Double = 1.0, val mx: Int = x, val my: Int = y)

/** Coarse brightness map of an area; cheap to keep and compare. */
class Grid private constructor(private val w: Int, private val h: Int, private val cells: IntArray) {
    /** Share of cells that differ noticeably, 0..1. A different shape counts as all changed. */
    fun diff(o: Grid): Double {
        if (w != o.w || h != o.h) return 1.0
        return cells.indices.count { abs(cells[it] - o.cells[it]) > 8 }.toDouble() / cells.size
    }

    companion object {
        private const val CELL = 20
        private const val STEP = 4

        fun of(f: Frame, area: Area = Area(0, 0, f.w, f.h)): Grid {
            val a = area.clip(f.w, f.h)
            val gw = max(1, (a.w + CELL - 1) / CELL); val gh = max(1, (a.h + CELL - 1) / CELL)
            val sum = IntArray(gw * gh); val n = IntArray(gw * gh)
            for (y in 0 until a.h step STEP) for (x in 0 until a.w step STEP) {
                val i = y / CELL * gw + x / CELL
                sum[i] += f.gray(a.x + x, a.y + y); n[i]++
            }
            for (i in sum.indices) if (n[i] > 0) sum[i] /= n[i]
            return Grid(gw, gh, sum)
        }
    }
}

object Pixels {
    private const val HALF = 48

    /** True when what surrounds a point no longer looks the way it did. */
    fun movedAt(before: Frame, now: Frame, x: Int, y: Int): Boolean {
        if (before.w != now.w || before.h != now.h) return true
        var sum = 0; var n = 0
        for (py in max(0, y - HALF) until min(now.h, y + HALF) step 3)
            for (px in max(0, x - HALF) until min(now.w, x + HALF) step 3) {
                sum += abs(before.r(px, py) - now.r(px, py)) +
                    abs(before.g(px, py) - now.g(px, py)) + abs(before.b(px, py) - now.b(px, py))
                n += 3
            }
        return n == 0 || sum.toDouble() / n > 14
    }

    fun near(f: Frame, x: Int, y: Int, rgb: Int, tolerance: Int): Boolean =
        abs(f.r(x, y) - (rgb shr 16 and 255)) <= tolerance &&
            abs(f.g(x, y) - (rgb shr 8 and 255)) <= tolerance &&
            abs(f.b(x, y) - (rgb and 255)) <= tolerance

    /** Finds enough of one or more colors in an area and returns a point that really has one, near the middle of them. */
    fun colorArea(f: Frame, area: Area, rgb: IntArray, tolerance: Int, minRatio: Double, seen: (Double) -> Unit = {}): Spot? {
        val a = area.clip(f.w, f.h)
        fun hit(x: Int, y: Int) = rgb.any { near(f, x, y, it, tolerance) }
        var hits = 0; var n = 0; var sx = 0L; var sy = 0L
        for (y in a.y until a.y + a.h step 2) for (x in a.x until a.x + a.w step 2) {
            n++
            if (hit(x, y)) { hits++; sx += x; sy += y }
        }
        if (n > 0) seen(hits.toDouble() / n)
        if (n == 0 || hits == 0 || hits.toDouble() / n < minRatio) return null
        val cx = (sx / hits).toInt(); val cy = (sy / hits).toInt()
        var bx = cx; var by = cy; var far = Int.MAX_VALUE
        for (y in a.y until a.y + a.h step 2) for (x in a.x until a.x + a.w step 2) {
            val d = (x - cx) * (x - cx) + (y - cy) * (y - cy)
            if (d < far && hit(x, y)) { far = d; bx = x; by = y }
        }
        return Spot(bx, by, hits.toDouble() / n, cx, cy)
    }

    /** The colors an area is mostly made of, most common first, with their share. Pictures sent to Claude are compressed and blur small things. */
    fun mainColors(f: Frame, area: Area, max: Int = 5): List<Pair<Int, Double>> {
        val a = area.clip(f.w, f.h)
        val bins = HashMap<Int, LongArray>() // count, r, g, b
        for (y in a.y until a.y + a.h) for (x in a.x until a.x + a.w) {
            val r = f.r(x, y); val g = f.g(x, y); val b = f.b(x, y)
            val s = bins.getOrPut((r shr 5 shl 6) or (g shr 5 shl 3) or (b shr 5)) { LongArray(4) }
            s[0]++; s[1] += r.toLong(); s[2] += g.toLong(); s[3] += b.toLong()
        }
        return bins.values.sortedByDescending { it[0] }.take(max)
            .map { s -> ((s[1] / s[0]).toInt() shl 16 or ((s[2] / s[0]).toInt() shl 8) or (s[3] / s[0]).toInt()) to s[0].toDouble() / (a.w * a.h) }
    }
}

/** Moments worth showing: drops the ones that add least until [max] remain. The first and last always stay. */
fun <T> pickMoments(all: List<T>, max: Int, diff: (T, T) -> Double): List<T> {
    if (max <= 1) return all.takeLast(1)
    val kept = all.toMutableList()
    while (kept.size > max) {
        val weakest = (1 until kept.size - 1).minByOrNull { min(diff(kept[it - 1], kept[it]), diff(kept[it], kept[it + 1])) }
        kept.removeAt(weakest ?: 0)
    }
    return kept
}
