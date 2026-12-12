package com.example.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Noise reduction in the manner of Lightroom / Camera Raw (and darktable's wavelet denoise).
 * Strengths are 0..100 except where noted.
 *
 * @param luminance grain in the brightness.
 * @param detail how much fine detail luminance reduction keeps (higher = more texture).
 * @param contrast how much local contrast it keeps at larger scales (Lightroom's Contrast).
 * @param color colour blotches.
 * @param colorDetail fine colour detail kept (higher = thinner colour edges stay).
 * @param smoothness how far colour reduction reaches into large, soft blotches.
 * @param sharpen sharpen the cleaned fine detail (noise is not sharpened).
 * @param blue extra reduction in the blue channel, where camera noise is strongest.
 * @param jpeg smooth the 8 x 8 block edges of strong JPEG compression first.
 */
data class DenoiseOptions(
    val luminance: Float = 0f,
    val detail: Float = 50f,
    val contrast: Float = 0f,
    val color: Float = 0f,
    val colorDetail: Float = 50f,
    val smoothness: Float = 50f,
    val sharpen: Float = 0f,
    val blue: Float = 0f,
    val jpeg: Boolean = false
) {
    fun isIdentity(): Boolean = luminance <= 0f && color <= 0f && blue <= 0f && !jpeg
}

/**
 * The noise level is measured first (Immerkaer's method), so each strength is relative to the
 * noise actually in the picture: a clean photo is barely touched, a noisy one is cleaned.
 * Brightness and colour are split (YCbCr) and decomposed with an a-trous wavelet: each scale's
 * coefficients are shrunk (non-negative garrote) by a threshold set from that scale's share of the noise. Colour gets
 * more scales (blotches of phone noise are large). Works in horizontal bands with overlap, so
 * memory stays small on large photos.
 */
object Denoise {

    /** Standard deviation of white noise at each a-trous (B3 spline) scale, for unit noise. */
    private val NOISE_PER_LEVEL = floatArrayOf(0.8908f, 0.2007f, 0.0856f, 0.0413f, 0.0205f, 0.0103f)
    /** Colour noise is correlated (demosaicing, JPEG): it keeps more energy at larger scales. */
    private val COLOR_PER_LEVEL = floatArrayOf(0.89f, 0.40f, 0.25f, 0.18f, 0.13f, 0.10f)
    private const val LUMA_LEVELS = 5
    private const val CHROMA_LEVELS = 6

    /**
     * Noise (standard deviation) of one channel of [px] ([sel] gives it, 0..1): Immerkaer's
     * Laplacian mask, but robust to texture: the lower quartile of the responses (fine texture
     * and edges only add large ones) instead of their mean. Sampled.
     */
    internal fun estimateSigma(px: IntArray, w: Int, h: Int, sel: (Int) -> Float): Float {
        if (w < 3 || h < 3) return 0f
        val stepY = max(1, h / 300); val stepX = max(1, w / 300)
        val vals = FloatArray(((h - 2) / stepY + 1) * ((w - 2) / stepX + 1))
        var n = 0
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val i = y * w + x
                fun c(j: Int) = sel(px[j])
                val v = c(i - w - 1) - 2 * c(i - w) + c(i - w + 1) -
                    2 * c(i - 1) + 4 * c(i) - 2 * c(i + 1) +
                    c(i + w - 1) - 2 * c(i + w) + c(i + w + 1)
                if (n < vals.size) vals[n++] = abs(v)
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return 0f
        java.util.Arrays.sort(vals, 0, n)
        // For Gaussian noise the mask's response has sd 6 sigma; its |.| lower quartile is 0.3186 sd.
        return vals[n / 4] / (0.3186f * 6f)
    }

    /** Immerkaer's fast noise estimate (standard deviation) of [ch] (0..1 floats), sampled. */
    internal fun estimateSigma(ch: FloatArray, w: Int, h: Int): Float {
        if (w < 3 || h < 3) return 0f
        val stepY = max(1, h / 400); val stepX = max(1, w / 400)
        var sum = 0.0; var n = 0L
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val i = y * w + x
                val v = ch[i - w - 1] - 2 * ch[i - w] + ch[i - w + 1] -
                    2 * ch[i - 1] + 4 * ch[i] - 2 * ch[i + 1] +
                    ch[i + w - 1] - 2 * ch[i + w] + ch[i + w + 1]
                sum += abs(v); n++
                x += stepX
            }
            y += stepY
        }
        if (n == 0L) return 0f
        return (sqrt(Math.PI / 2.0) / 6.0 * sum / n).toFloat()
    }

    /** One a-trous smoothing pass ([1 4 6 4 1] / 16 with holes of [step]), clamped borders. */
    private fun atrous(src: FloatArray, dst: FloatArray, tmp: FloatArray, w: Int, h: Int, step: Int) {
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                val a = src[r + max(0, x - 2 * step)]; val b = src[r + max(0, x - step)]
                val c = src[r + x]
                val d = src[r + min(w - 1, x + step)]; val e = src[r + min(w - 1, x + 2 * step)]
                tmp[r + x] = (a + e + 4f * (b + d) + 6f * c) * 0.0625f
            }
        }
        for (y in 0 until h) {
            val ra = max(0, y - 2 * step) * w; val rb = max(0, y - step) * w
            val rd = min(h - 1, y + step) * w; val re = min(h - 1, y + 2 * step) * w
            val r = y * w
            for (x in 0 until w) {
                dst[r + x] = (tmp[ra + x] + tmp[re + x] + 4f * (tmp[rb + x] + tmp[rd + x]) + 6f * tmp[r + x]) * 0.0625f
            }
        }
    }

    /**
     * Wavelet shrinkage of [ch] in place: [thr] gives each level's threshold (absolute);
     * [keep] each level's share of what was removed that is put back (0 = none).
     * [fine] receives the cleaned finest two levels (for sharpening), when given.
     */
    private fun shrink(ch: FloatArray, w: Int, h: Int, thr: FloatArray, keep: FloatArray, fine: FloatArray?) {
        val n = w * h
        var cur = ch.copyOf()
        val next = FloatArray(n); val tmp = FloatArray(n)
        val acc = FloatArray(n)
        fine?.fill(0f)
        for (k in thr.indices) {
            atrous(cur, next, tmp, w, h, 1 shl k)
            val t = thr[k]; val kp = keep[k]
            for (i in 0 until n) {
                val d = cur[i] - next[i]
                val ad = abs(d)
                // Non-negative garrote: noise-sized coefficients go, strong ones (edges) stay
                // almost untouched (soft thresholding would dull every edge by the threshold).
                val s = if (ad <= t) 0f else d - t * t / d
                val v = s + (d - s) * kp
                acc[i] += v
                if (fine != null && k < 2) fine[i] += if (k == 0) v else v * 0.5f
            }
            System.arraycopy(next, 0, cur, 0, n)
        }
        for (i in 0 until n) ch[i] = cur[i] + acc[i]
    }

    /** Softens 8 x 8 JPEG block edges in [ch] where the step across them is small (not an edge). */
    private fun deblock(ch: FloatArray, w: Int, h: Int, rowOffset: Int, t: Float) {
        // Vertical block edges.
        for (y in 0 until h) {
            val r = y * w
            var x = 8
            while (x < w - 1) {
                val a = ch[r + x - 2]; val b = ch[r + x - 1]; val c = ch[r + x]; val d = ch[r + x + 1]
                val step = c - b
                if (abs(step) < t && abs(b - a) < t * 0.5f && abs(d - c) < t * 0.5f) {
                    ch[r + x - 2] = a + step * 0.125f; ch[r + x - 1] = b + step * 0.375f
                    ch[r + x] = c - step * 0.375f; ch[r + x + 1] = d - step * 0.125f
                }
                x += 8
            }
        }
        // Horizontal block edges, aligned with the whole image.
        var y = (8 - rowOffset % 8) % 8
        if (y < 2) y += 8
        while (y < h - 1) {
            val r0 = (y - 2) * w; val r1 = (y - 1) * w; val r2 = y * w; val r3 = (y + 1) * w
            for (x in 0 until w) {
                val a = ch[r0 + x]; val b = ch[r1 + x]; val c = ch[r2 + x]; val d = ch[r3 + x]
                val step = c - b
                if (abs(step) < t && abs(b - a) < t * 0.5f && abs(d - c) < t * 0.5f) {
                    ch[r0 + x] = a + step * 0.125f; ch[r1 + x] = b + step * 0.375f
                    ch[r2 + x] = c - step * 0.375f; ch[r3 + x] = d - step * 0.125f
                }
            }
            y += 8
        }
    }

    /**
     * Cleans [src] (unpremultiplied ARGB, [w] x [h]); returns a new array. [checkCancel] is called
     * between bands.
     */
    fun apply(src: IntArray, w: Int, h: Int, o: DenoiseOptions, checkCancel: () -> Unit = {}, pixelScale: Float = 1f): IntArray {
        val out = src.copyOf()
        if (o.isIdentity() || w < 3 || h < 3) return out
        val lum = (o.luminance / 100f).coerceIn(0f, 1f)
        val col = (o.color / 100f).coerceIn(0f, 1f)
        val det = (o.detail / 100f).coerceIn(0f, 1f)
        val con = (o.contrast / 100f).coerceIn(0f, 1f)
        val cdet = (o.colorDetail / 100f).coerceIn(0f, 1f)
        val smooth = (o.smoothness / 100f).coerceIn(0f, 1f)
        val sharp = (o.sharpen / 100f).coerceIn(0f, 1f)
        val blue = (o.blue / 100f).coerceIn(0f, 1f)

        // Noise levels, measured on the whole picture (sampled, no full-size copies).
        fun r(c: Int) = ((c shr 16) and 255) / 255f
        fun g(c: Int) = ((c shr 8) and 255) / 255f
        fun b(c: Int) = (c and 255) / 255f
        fun l(c: Int) = 0.299f * r(c) + 0.587f * g(c) + 0.114f * b(c)
        // A floor keeps the sliders useful on clean pictures (and on smooth synthetic ones).
        val sY = max(estimateSigma(src, w, h) { l(it) }, 0.004f)
        val sC = max((estimateSigma(src, w, h) { (b(it) - l(it)) * 0.564f } + estimateSigma(src, w, h) { (r(it) - l(it)) * 0.713f }) / 2f, 0.003f)
        val sB = max(estimateSigma(src, w, h) { b(it) }, 0.004f)
        checkCancel()

        // A reduced copy (preview): the noise is measured on it, so the thresholds already fit
        // it; fewer levels keep the same reach in the full image (each level doubles the reach).
        val sc = pixelScale.coerceIn(0.02f, 1f)
        val octaves = (kotlin.math.ln(1f / sc) / kotlin.math.ln(2f)).coerceAtLeast(0f)
        val shift = octaves.roundToInt()
        // Strong reductions average away more noise than is measured on them, so small previews
        // need a little more strength to look like the export.
        val boost = 1.25f.pow((octaves - 1f).coerceAtLeast(0f))
        val lumaLevels = max(1, LUMA_LEVELS - shift)
        val chromaLevels = max(2, CHROMA_LEVELS - shift)
        val thrY = FloatArray(lumaLevels) { k ->
            val detailFactor = when (k) { 0 -> 1f - 0.55f * det; 1 -> 1f - 0.3f * det; else -> 1f }
            sY * boost * NOISE_PER_LEVEL[k] * 3.2f * lum * detailFactor
        }
        val keepY = FloatArray(lumaLevels) { k -> if (k >= 2) con * 0.6f else 0f }
        val thrC = FloatArray(chromaLevels) { k ->
            val f = when (k) { 0 -> 1f - 0.5f * cdet; 1 -> 1f - 0.3f * cdet; else -> 0.5f + 1.5f * smooth }
            sC * boost * COLOR_PER_LEVEL[k] * 4f * col * f
        }
        val keepC = FloatArray(chromaLevels)
        val thrB = FloatArray(3) { k -> sB * NOISE_PER_LEVEL[k] * 3f * blue }
        val keep0 = FloatArray(3)

        val pad = 2 * ((1 shl CHROMA_LEVELS) - 1) + 4
        val core = max(256, pad)
        var y0 = 0
        while (y0 < h) {
            checkCancel()
            val y1 = min(h, y0 + core)
            val ps = max(0, y0 - pad); val pe = min(h, y1 + pad)
            val sh = pe - ps
            val n = w * sh
            val yy = FloatArray(n); val cb = FloatArray(n); val cr = FloatArray(n)
            for (i in 0 until n) {
                val c = src[ps * w + i]
                val lv = l(c)
                yy[i] = lv; cb[i] = (b(c) - lv) * 0.564f; cr[i] = (r(c) - lv) * 0.713f
            }
            if (o.jpeg) {
                val t = max(sY * 6f, 0.03f)
                deblock(yy, w, sh, ps, t)
                deblock(cb, w, sh, ps, t)
                deblock(cr, w, sh, ps, t)
            }
            val fine = if (sharp > 0f) FloatArray(n) else null
            if (lum > 0f) shrink(yy, w, sh, thrY, keepY, fine)
            if (col > 0f) { shrink(cb, w, sh, thrC, keepC, null); shrink(cr, w, sh, thrC, keepC, null) }
            if (fine != null) {
                // Sharpen only the detail that survived the noise threshold.
                val k = sharp * 1.4f
                for (i in 0 until n) yy[i] += fine[i] * k
            }
            // Back to RGB.
            val bb = FloatArray(n); val rr = FloatArray(n); val gg = FloatArray(n)
            for (i in 0 until n) {
                val l = yy[i]
                val r = l + cr[i] / 0.713f
                val b = l + cb[i] / 0.564f
                rr[i] = r; bb[i] = b
                gg[i] = (l - 0.299f * r - 0.114f * b) / 0.587f
            }
            if (blue > 0f) shrink(bb, w, sh, thrB, keep0, null)
            for (row in (y0 - ps) until (y1 - ps)) {
                for (x in 0 until w) {
                    val i = row * w + x
                    val gi = (ps + row) * w + x
                    val c = src[gi]
                    if ((c ushr 24) == 0) continue
                    fun q(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
                    out[gi] = (c and 0xFF000000.toInt()) or (q(rr[i]) shl 16) or (q(gg[i]) shl 8) or q(bb[i])
                }
            }
            y0 = y1
        }
        return out
    }
}
