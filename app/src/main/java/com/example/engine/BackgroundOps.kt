package com.example.engine

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel work behind "Remove background" and "Replace sky": a blurred background that never
 * contains the subject's colours, and a coloured image cover-fitted to a frame.
 */
object BackgroundOps {

    /**
     * Blurs only the background of [px] ([w]×[h] ARGB): [subject] (w×h, 0..255) is left out of
     * the average (normalised convolution) and grown a little first, so no halo of the subject
     * appears in the blur. Areas far inside a large subject take the nearest background colours.
     * [radius] in pixels. Returns an opaque image.
     */
    fun blurBehind(px: IntArray, w: Int, h: Int, subject: ByteArray, radius: Float, checkCancel: () -> Unit = {}): IntArray {
        val n = w * h
        val r = max(1, radius.roundToInt())
        // Background weight: 0 on and just around the subject.
        val grown = FloatArray(n) { (subject[it].toInt() and 255) / 255f }
        boxBlur(grown, w, h, max(1, r / 6)); boxBlur(grown, w, h, max(1, r / 6))
        val wt = FloatArray(n) { i ->
            val a = (px[i] ushr 24) / 255f
            ((1f - 3f * grown[i]).coerceIn(0f, 1f)) * a
        }
        val cr = FloatArray(n); val cg = FloatArray(n); val cb = FloatArray(n)
        for (i in 0 until n) {
            val p = px[i]; val k = wt[i]
            cr[i] = ((p shr 16) and 0xFF) * k; cg[i] = ((p shr 8) and 0xFF) * k; cb[i] = (p and 0xFF) * k
        }
        val out = IntArray(n)
        val done = BooleanArray(n)
        var rad = r
        var pass = 0
        while (true) {
            val wr = cr.copyOf(); val wg = cg.copyOf(); val wb = cb.copyOf(); val ww = wt.copyOf()
            // Three box passes ≈ Gaussian.
            val rb = max(1, rad / 2)
            for (rep in 0 until 3) { checkCancel(); for (a in arrayOf(wr, wg, wb, ww)) boxBlur(a, w, h, rb) }
            var missing = 0
            for (i in 0 until n) {
                if (done[i]) continue
                val k = ww[i]
                if (k > 1e-3f || pass >= 4) {
                    val inv = if (k > 1e-6f) 1f / k else 0f
                    out[i] = (0xFF shl 24) or ((wr[i] * inv).roundToInt().coerceIn(0, 255) shl 16) or
                        ((wg[i] * inv).roundToInt().coerceIn(0, 255) shl 8) or (wb[i] * inv).roundToInt().coerceIn(0, 255)
                    done[i] = true
                } else missing++
            }
            if (missing == 0) break
            // Deep inside a big subject: fill from further away.
            rad *= 3; pass++
        }
        return out
    }

    /** In-place box blur (horizontal then vertical) of radius [r], edges clamped. */
    internal fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val tmp = FloatArray(max(w, h))
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val o = y * w
            var s = 0f
            for (k in -r..r) s += a[o + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[x] = s * inv
                s += a[o + min(w - 1, x + r + 1)] - a[o + max(0, x - r)]
            }
            System.arraycopy(tmp, 0, a, o, w)
        }
        for (x in 0 until w) {
            var s = 0f
            for (k in -r..r) s += a[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                tmp[y] = s * inv
                s += a[min(h - 1, y + r + 1) * w + x] - a[max(0, y - r) * w + x]
            }
            for (y in 0 until h) a[y * w + x] = tmp[y]
        }
    }

    /** Source rectangle (l, t, r, b) of a [sw]×[sh] image that cover-fits a [dw]×[dh] frame, centred. */
    fun coverRect(sw: Int, sh: Int, dw: Int, dh: Int, focusY: Float = 0.5f): FloatArray {
        val s = max(dw / sw.toFloat(), dh / sh.toFloat())
        val cw = dw / s; val ch = dh / s
        val l = (sw - cw) / 2f
        val t = ((sh - ch) * focusY.coerceIn(0f, 1f))
        return floatArrayOf(l, t, l + cw, t + ch)
    }
}
