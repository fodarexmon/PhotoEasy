package com.example.engine

import android.graphics.Bitmap
import android.graphics.PointF
import com.example.data.model.ColorAdjustments
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Photoshop's automatic Levels commands, as curves:
 *  - [Mode.TONE] (Auto Tone): each channel stretched on its own between its darkest and
 *    lightest values (0.1% clipped). It also removes colour casts, and reveals tiny colour
 *    differences (near-white stripes become vivid colours, as in Photoshop / Photopea);
 *  - [Mode.CONTRAST] (Auto Contrast): the three channels stretched together (colours kept);
 *  - [Mode.COLOR] (Auto Color): like Auto Tone, then near-neutral mid-tones made grey.
 * Unlike Smart Auto these do exactly what Photoshop does, without judging the scene.
 */
object AutoLevels {

    enum class Mode { TONE, CONTRAST, COLOR }

    /** Photoshop's default clipping (per end). */
    private const val CLIP = 0.001

    private fun percentile(hist: LongArray, total: Long, q: Double): Int {
        val target = (total * q).toLong()
        var acc = 0L
        for (v in 0..255) {
            acc += hist[v]
            if (acc > target) return v
        }
        return 255
    }

    /**
     * Straight line from [lo] to [hi] (output 0..255), with [mid] (input -> output) on it when
     * given. Points every few levels keep the app's smooth curve on the line.
     */
    internal fun levels(lo: Int, hi: Int, gamma: Double = 1.0): List<PointF> {
        if (hi <= lo) return listOf(PointF(0f, 0f), PointF(255f, 255f))
        val pts = ArrayList<PointF>()
        if (lo > 0) pts.add(PointF(0f, 0f))
        val n = min(hi - lo, 8)
        for (k in 0..n) {
            val x = lo + (hi - lo) * k / n.toFloat()
            val t = (x - lo) / (hi - lo)
            val y = Math.pow(t.toDouble(), 1.0 / gamma).toFloat() * 255f
            pts.add(PointF(x, y))
        }
        if (hi < 255) pts.add(PointF(255f, 255f))
        return pts
    }

    /** The curves (RGB, R, G, B) [mode] gives [source] as it looks with [current] (without its curves). */
    fun analyze(source: Bitmap, current: ColorAdjustments, mode: Mode): ColorAdjustments {
        val base = current.copy(
            curvesRgb = ColorAdjustments().curvesRgb, curvesRed = ColorAdjustments().curvesRed,
            curvesGreen = ColorAdjustments().curvesGreen, curvesBlue = ColorAdjustments().curvesBlue
        )
        val look = ImageProcessor.applyAdjustments(source, base)
        try {
            val w = look.width; val h = look.height
            val px = IntArray(w * h)
            look.getPixels(px, 0, w, 0, 0, w, h)
            val hist = Array(3) { LongArray(256) }
            val all = LongArray(256)
            var total = 0L
            for (c in px) {
                if ((c ushr 24) < 128) continue
                val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                hist[0][r]++; hist[1][g]++; hist[2][b]++
                all[r]++; all[g]++; all[b]++
                total++
            }
            if (total == 0L) return base
            val identity = ColorAdjustments().curvesRgb
            return when (mode) {
                Mode.CONTRAST -> {
                    val lo = percentile(all, total * 3, CLIP); val hi = percentile(all, total * 3, 1 - CLIP)
                    base.copy(curvesRgb = levels(lo, hi))
                }
                Mode.TONE, Mode.COLOR -> {
                    val lo = IntArray(3) { percentile(hist[it], total, CLIP) }
                    val hi = IntArray(3) { percentile(hist[it], total, 1 - CLIP) }
                    val gamma = DoubleArray(3) { 1.0 }
                    if (mode == Mode.COLOR) {
                        // Snap neutral mid-tones: pixels that are nearly grey after the stretch
                        // are made grey by each channel's mid-point (gamma).
                        val sum = DoubleArray(3); var n = 0
                        for (c in px) {
                            if ((c ushr 24) < 128) continue
                            val v = DoubleArray(3) { k ->
                                val x = (c shr (16 - 8 * k)) and 255
                                ((x - lo[k]).toDouble() / max(hi[k] - lo[k], 1)).coerceIn(0.0, 1.0)
                            }
                            val mx = max(v[0], max(v[1], v[2])); val mn = min(v[0], min(v[1], v[2]))
                            val l = (v[0] + v[1] + v[2]) / 3
                            if (l in 0.2..0.8 && mx - mn < 0.12) { for (k in 0..2) sum[k] += v[k]; n++ }
                        }
                        if (n > total / 200) {
                            val avg = DoubleArray(3) { sum[it] / n }
                            val grey = (avg[0] + avg[1] + avg[2]) / 3
                            for (k in 0..2) if (avg[k] in 0.02..0.98) {
                                // avg^(1/gamma) = grey
                                gamma[k] = (ln(avg[k]) / ln(grey)).coerceIn(0.6, 1.6)
                            }
                        }
                    }
                    base.copy(
                        curvesRgb = identity,
                        curvesRed = levels(lo[0], hi[0], gamma[0]),
                        curvesGreen = levels(lo[1], hi[1], gamma[1]),
                        curvesBlue = levels(lo[2], hi[2], gamma[2])
                    )
                }
            }
        } finally {
            if (look !== source && !look.isRecycled) look.recycle()
        }
    }
}
