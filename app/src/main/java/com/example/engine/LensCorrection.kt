package com.example.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Lens correction settings (Photoshop's / Lightroom's manual lens corrections).
 *
 * @param distortion -100..100: positive removes barrel distortion (straight lines bulging
 *   outwards), negative removes pincushion.
 * @param redCyan, blueYellow -100..100: lateral chromatic aberration — the red / blue channel is
 *   scaled about the centre so colour edges line up with green again.
 * @param purpleFringe, greenFringe 0..100: removes purple / green fringes next to high-contrast
 *   edges (longitudinal aberration, which scaling cannot fix).
 * @param fringeWidth pixels around edges that are treated.
 * @param vignette -100..100: positive brightens dark corners, negative darkens them.
 * @param midpoint 0..100: how far from the centre the vignette correction starts.
 * @param autoScale enlarge so no empty areas appear at the edges.
 */
data class LensOptions(
    val distortion: Float = 0f,
    val redCyan: Float = 0f,
    val blueYellow: Float = 0f,
    val purpleFringe: Float = 0f,
    val greenFringe: Float = 0f,
    val fringeWidth: Float = 3f,
    val vignette: Float = 0f,
    val midpoint: Float = 50f,
    val autoScale: Boolean = true
)

object LensCorrection {

    /** Radial model on the radius normalised to the half diagonal: r_src = r * (1 - k r²). */
    private fun k(o: LensOptions) = o.distortion / 100f * 0.35f

    /** Source radius factor for an output radius² [r2] (before the auto scale). */
    private fun factor(k: Float, r2: Float) = 1f - k * r2

    /** Scale that keeps every sampled point inside the source (1 = none needed). */
    internal fun fitScale(w: Int, h: Int, o: LensOptions): Float {
        if (!o.autoScale) return 1f
        val kk = k(o)
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
        val norm = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        val ca = 1f + max(0f, max(abs(o.redCyan), abs(o.blueYellow)) / 100f * 0.006f)
        var need = 1f
        // Sample the border of the output: the needed shrink is the worst ratio.
        val n = 64
        for (i in 0..n) {
            val t = i / n.toFloat()
            for ((x, y) in listOf(t * (w - 1) to 0f, t * (w - 1) to (h - 1f), 0f to t * (h - 1), (w - 1f) to t * (h - 1))) {
                val dx = x - cx; val dy = y - cy
                val r2 = (dx * dx + dy * dy) / (norm * norm)
                val f = factor(kk, r2) * ca
                if (abs(dx) > 1e-3f) need = max(need, abs(dx * f) / cx)
                if (abs(dy) > 1e-3f) need = max(need, abs(dy * f) / cy)
            }
        }
        return 1f / need
    }

    fun isIdentity(o: LensOptions) = o.distortion == 0f && o.redCyan == 0f && o.blueYellow == 0f &&
        o.purpleFringe == 0f && o.greenFringe == 0f && o.vignette == 0f

    /** Corrected copy of [src] ([w]×[h] ARGB). */
    fun apply(src: IntArray, w: Int, h: Int, o: LensOptions, checkCancel: () -> Unit = {}): IntArray {
        if (isIdentity(o) || w < 2 || h < 2) return src.copyOf()
        var out = geometry(src, w, h, o, checkCancel)
        if (o.purpleFringe > 0f || o.greenFringe > 0f) out = defringe(out, w, h, o, checkCancel)
        if (o.vignette != 0f) vignette(out, w, h, o)
        return out
    }

    private fun geometry(src: IntArray, w: Int, h: Int, o: LensOptions, checkCancel: () -> Unit): IntArray {
        val kk = k(o)
        val rScale = 1f + o.redCyan / 100f * 0.006f
        val bScale = 1f + o.blueYellow / 100f * 0.006f
        if (kk == 0f && rScale == 1f && bScale == 1f) return src.copyOf()
        val s = fitScale(w, h, o)
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
        val inv = 1f / (cx * cx + cy * cy).coerceAtLeast(1f)
        val out = IntArray(w * h)
        ImageProcessor.parallelRows(h) { y0, y1 ->
            for (y in y0 until y1) {
                if (y % 32 == 0) checkCancel()
                val dy = y - cy
                for (x in 0 until w) {
                    val dx = x - cx
                    val f = factor(kk, (dx * dx + dy * dy) * inv) * s
                    // Green (and alpha) at the corrected position; red and blue scaled about the centre.
                    val g = sample(src, w, h, cx + dx * f, cy + dy * f)
                    if (g == 0) { out[y * w + x] = 0; continue }
                    val r = if (rScale == 1f) g else sample(src, w, h, cx + dx * f * rScale, cy + dy * f * rScale)
                    val b = if (bScale == 1f) g else sample(src, w, h, cx + dx * f * bScale, cy + dy * f * bScale)
                    out[y * w + x] = (g and 0xFF00FF00.toInt()) or (r and 0x00FF0000) or (b and 0xFF)
                }
            }
        }
        return out
    }

    /** Bilinear sample (straight colour weighted by alpha); 0 outside the image. */
    private fun sample(px: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        if (x < -0.5f || y < -0.5f || x > w - 0.5f || y > h - 0.5f) return 0
        val xf = x.coerceIn(0f, w - 1f); val yf = y.coerceIn(0f, h - 1f)
        val x0 = xf.toInt(); val y0 = yf.toInt()
        val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
        val fx = xf - x0; val fy = yf - y0
        val p00 = px[y0 * w + x0]; val p10 = px[y0 * w + x1]; val p01 = px[y1 * w + x0]; val p11 = px[y1 * w + x1]
        val w00 = (1 - fx) * (1 - fy) * (p00 ushr 24); val w10 = fx * (1 - fy) * (p10 ushr 24)
        val w01 = (1 - fx) * fy * (p01 ushr 24); val w11 = fx * fy * (p11 ushr 24)
        val ws = w00 + w10 + w01 + w11
        if (ws <= 0f) return 0
        val a = ((1 - fx) * (1 - fy) * (p00 ushr 24) + fx * (1 - fy) * (p10 ushr 24) + (1 - fx) * fy * (p01 ushr 24) + fx * fy * (p11 ushr 24))
        fun ch(sh: Int) = ((((p00 shr sh) and 0xFF) * w00 + ((p10 shr sh) and 0xFF) * w10 + ((p01 shr sh) and 0xFF) * w01 + ((p11 shr sh) and 0xFF) * w11) / ws)
        return ((a + 0.5f).toInt().coerceIn(0, 255) shl 24) or ((ch(16) + 0.5f).toInt().coerceIn(0, 255) shl 16) or
            ((ch(8) + 0.5f).toInt().coerceIn(0, 255) shl 8) or (ch(0) + 0.5f).toInt().coerceIn(0, 255)
    }

    /**
     * Purple / green fringes: near strong luminance edges, pixels of those hues lose their
     * colour (luminance kept), so the fringe turns into a neutral edge.
     */
    private fun defringe(px: IntArray, w: Int, h: Int, o: LensOptions, checkCancel: () -> Unit): IntArray {
        val n = w * h
        val y = FloatArray(n) { val p = px[it]; 0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF) }
        // Edge strength, then spread over the fringe width (separable running max).
        val e = FloatArray(n)
        for (yy in 1 until h - 1) for (x in 1 until w - 1) {
            val i = yy * w + x
            val gx = y[i + 1] - y[i - 1]; val gy = y[i + w] - y[i - w]
            e[i] = min(1f, sqrt(gx * gx + gy * gy) / 60f)
        }
        checkCancel()
        val rad = o.fringeWidth.coerceIn(0.5f, 30f).toInt().coerceAtLeast(1)
        val tmp = FloatArray(n)
        for (yy in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (d in -rad..rad) { val xx = x + d; if (xx in 0 until w) m = max(m, e[yy * w + xx]) }
            tmp[yy * w + x] = m
        }
        for (yy in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (d in -rad..rad) { val q = yy + d; if (q in 0 until h) m = max(m, tmp[q * w + x]) }
            e[yy * w + x] = m
        }
        checkCancel()
        val pAmt = o.purpleFringe / 100f; val gAmt = o.greenFringe / 100f
        val out = px.copyOf()
        for (i in 0 until n) {
            val ei = e[i]
            if (ei < 0.05f) continue
            val p = px[i]
            val r = ((p shr 16) and 0xFF) / 255f; val g = ((p shr 8) and 0xFF) / 255f; val b = (p and 0xFF) / 255f
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val c = mx - mn
            if (c < 0.04f) continue
            val hue = when (mx) {
                r -> 60f * (((g - b) / c) % 6f)
                g -> 60f * ((b - r) / c + 2f)
                else -> 60f * ((r - g) / c + 4f)
            }.let { if (it < 0) it + 360f else it }
            // Soft hue windows: purple-magenta 250..330°, green 80..160°.
            fun window(lo: Float, hi: Float, soft: Float): Float = when {
                hue < lo - soft || hue > hi + soft -> 0f
                hue < lo -> (hue - (lo - soft)) / soft
                hue > hi -> ((hi + soft) - hue) / soft
                else -> 1f
            }
            val wgt = max(pAmt * window(250f, 330f, 20f), gAmt * window(80f, 160f, 20f)) * ei * min(1f, c / 0.15f)
            if (wgt <= 0f) continue
            val t = min(1f, wgt * 1.4f)
            val l = y[i] / 255f
            fun mixc(v: Float) = ((v + (l - v) * t) * 255f + 0.5f).toInt().coerceIn(0, 255)
            out[i] = (p and 0xFF000000.toInt()) or (mixc(r) shl 16) or (mixc(g) shl 8) or mixc(b)
        }
        return out
    }

    /** Brightens (or darkens) towards the corners, in linear light. */
    private fun vignette(px: IntArray, w: Int, h: Int, o: LensOptions) {
        val amt = o.vignette / 100f
        val m0 = (o.midpoint / 100f).coerceIn(0f, 1f) * 0.8f
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
        val inv = 1f / (cx * cx + cy * cy).coerceAtLeast(1f)
        val toLin = FloatArray(256) { (it / 255f).pow(2.2f) }
        ImageProcessor.parallelRows(h) { y0, y1 ->
            for (y in y0 until y1) for (x in 0 until w) {
                val i = y * w + x
                val p = px[i]
                if (p ushr 24 == 0) continue
                val r = sqrt(((x - cx) * (x - cx) + (y - cy) * (y - cy)) * inv)
                val t = ((r - m0) / (1f - m0)).coerceIn(0f, 1f)
                val gain = if (amt >= 0) 1f + amt * 1.5f * t * t else 1f / (1f - amt * 1.5f * t * t)
                if (gain == 1f) continue
                fun ch(sh: Int): Int {
                    val v = toLin[(p shr sh) and 0xFF] * gain
                    return (v.coerceIn(0f, 1f).pow(1f / 2.2f) * 255f + 0.5f).toInt()
                }
                px[i] = (p and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
    }
}
