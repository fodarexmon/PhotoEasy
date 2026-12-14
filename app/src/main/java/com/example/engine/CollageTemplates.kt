package com.example.engine

import kotlin.math.ceil
import kotlin.math.sqrt

/** Collage layouts: cells as (left, top, right, bottom) fractions of the canvas. */
object CollageTemplates {

    private fun r(l: Float, t: Float, rr: Float, b: Float) = floatArrayOf(l, t, rr, b)

    /** A plain grid of [n] cells ([cols] across), the last row centred. */
    fun grid(n: Int, cols: Int): List<FloatArray> {
        val rows = ceil(n / cols.toFloat()).toInt()
        val out = ArrayList<FloatArray>()
        for (k in 0 until n) {
            val row = k / cols
            val inRow = if (row == rows - 1) n - row * cols else cols
            val col = k % cols
            val w = 1f / inRow
            out += r(col * w, row / rows.toFloat(), (col + 1) * w, (row + 1) / rows.toFloat())
        }
        return out
    }

    /** Layouts for [n] photos (at least one: a plain grid). */
    fun forCount(n: Int): List<List<FloatArray>> {
        val c = n.coerceIn(1, 9)
        val list = ArrayList<List<FloatArray>>()
        when (c) {
            1 -> list += listOf(listOf(r(0f, 0f, 1f, 1f)))
            2 -> {
                list += listOf(r(0f, 0f, 0.5f, 1f), r(0.5f, 0f, 1f, 1f))
                list += listOf(r(0f, 0f, 1f, 0.5f), r(0f, 0.5f, 1f, 1f))
                list += listOf(r(0f, 0f, 0.62f, 1f), r(0.62f, 0f, 1f, 1f))
            }
            3 -> {
                list += listOf(r(0f, 0f, 0.6f, 1f), r(0.6f, 0f, 1f, 0.5f), r(0.6f, 0.5f, 1f, 1f))
                list += listOf(r(0f, 0f, 1f, 0.6f), r(0f, 0.6f, 0.5f, 1f), r(0.5f, 0.6f, 1f, 1f))
                list += grid(3, 3)
                list += listOf(r(0f, 0f, 1f, 1f / 3), r(0f, 1f / 3, 1f, 2f / 3), r(0f, 2f / 3, 1f, 1f))
            }
            4 -> {
                list += grid(4, 2)
                list += listOf(r(0f, 0f, 1f, 0.6f), r(0f, 0.6f, 1f / 3, 1f), r(1f / 3, 0.6f, 2f / 3, 1f), r(2f / 3, 0.6f, 1f, 1f))
                list += listOf(r(0f, 0f, 0.6f, 1f), r(0.6f, 0f, 1f, 1f / 3), r(0.6f, 1f / 3, 1f, 2f / 3), r(0.6f, 2f / 3, 1f, 1f))
            }
            5 -> {
                list += listOf(r(0f, 0f, 0.5f, 0.5f), r(0.5f, 0f, 1f, 0.5f), r(0f, 0.5f, 1f / 3, 1f), r(1f / 3, 0.5f, 2f / 3, 1f), r(2f / 3, 0.5f, 1f, 1f))
                list += listOf(r(0f, 0f, 0.6f, 0.6f), r(0.6f, 0f, 1f, 0.3f), r(0.6f, 0.3f, 1f, 0.6f), r(0f, 0.6f, 0.5f, 1f), r(0.5f, 0.6f, 1f, 1f))
                list += grid(5, 3)
            }
            6 -> { list += grid(6, 3); list += grid(6, 2)
                list += listOf(r(0f, 0f, 2f / 3, 2f / 3), r(2f / 3, 0f, 1f, 1f / 3), r(2f / 3, 1f / 3, 1f, 2f / 3), r(0f, 2f / 3, 1f / 3, 1f), r(1f / 3, 2f / 3, 2f / 3, 1f), r(2f / 3, 2f / 3, 1f, 1f)) }
            else -> { list += grid(c, 3); list += grid(c, ceil(sqrt(c.toFloat())).toInt().coerceAtLeast(2)) }
        }
        return list
    }

    /** A cell inset for the spacing [gap] (fraction of the short side), in pixels of a [w]×[h] canvas. */
    fun cellRect(cell: FloatArray, w: Int, h: Int, gap: Float): FloatArray {
        val g = gap * kotlin.math.min(w, h)
        // Outer edges get a full gap, inner edges half (so all gaps look equal).
        fun inset(v: Float, size: Int, start: Boolean): Float {
            val edge = (start && v <= 0.0001f) || (!start && v >= 0.9999f)
            return v * size + (if (start) 1 else -1) * (if (edge) g else g / 2f)
        }
        return floatArrayOf(inset(cell[0], w, true), inset(cell[1], h, true), inset(cell[2], w, false), inset(cell[3], h, false))
    }
}
