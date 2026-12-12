package com.example.engine

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Camera Raw style Noise Reduction and Grain as non-destructive adjustments, on unpremultiplied
 * ARGB pixels in place.
 */
object NoiseAndGrain {

    // --- Noise reduction ----------------------------------------------------------------------

    fun reduceNoise(px: IntArray, w: Int, h: Int, amount: Float, checkCancel: () -> Unit = {}, pixelScale: Float = 1f) {
        if (amount <= 0f || w < 3 || h < 3) return
        // The same engine as the Noise Reduction filter (noise measured first, wavelets), with
        // one amount for brightness and colour noise.
        val res = Denoise.apply(px, w, h, DenoiseOptions(luminance = amount, color = amount), checkCancel, pixelScale)
        System.arraycopy(res, 0, px, 0, px.size)
    }

    // --- Grain -------------------------------------------------------------------------------

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 362437
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFFFF) / 16777215f * 2f - 1f
    }

    /** Smooth value noise (-1..1) with cells [cell] pixels wide. */
    private fun valueNoise(x: Float, y: Float, cell: Float, seed: Int): Float {
        val fx = x / cell; val fy = y / cell
        val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
        var tx = fx - x0; var ty = fy - y0
        tx = tx * tx * (3f - 2f * tx); ty = ty * ty * (3f - 2f * ty)
        val a = hash(x0, y0, seed); val b = hash(x0 + 1, y0, seed)
        val c = hash(x0, y0 + 1, seed); val d = hash(x0 + 1, y0 + 1, seed)
        val top = a + (b - a) * tx; val bot = c + (d - c) * tx
        return top + (bot - top) * ty
    }

    /**
     * Film grain: [amount] 0..100 strength, [size] 0..100 grain size (relative to the image, so
     * a preview and the export look alike), [roughness] 0..100 (smooth to clumpy). Monochrome,
     * strongest in the mid-tones, fixed pattern (the same every render).
     */
    fun addGrain(px: IntArray, w: Int, h: Int, amount: Float, size: Float, roughness: Float) {
        if (amount <= 0f || w == 0 || h == 0) return
        val short = min(w, h).toFloat()
        val cell = max(0.7f, short * (0.0006f + size.coerceIn(0f, 100f) / 100f * 0.004f))
        // The cell follows the image size, so the pattern lines up across resolutions.
        val rough = roughness.coerceIn(0f, 100f) / 100f
        val strength = amount.coerceIn(0f, 100f) / 100f * 0.22f
        ImageProcessor.parallelRows(h) { y0, y1 ->
            for (y in y0 until y1) for (x in 0 until w) {
                val i = y * w + x
                val c = px[i]
                val a = c ushr 24
                if (a == 0) continue
                var nz = valueNoise(x.toFloat(), y.toFloat(), cell, 1)
                if (rough > 0f) nz = nz * (1f - rough * 0.5f) + valueNoise(x.toFloat(), y.toFloat(), cell * 0.5f, 2) * rough * 0.7f
                val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                val l = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val mid = 0.35f + 0.65f * 4f * l * (1f - l)
                val d = nz * strength * mid * 255f
                fun q(v: Int) = (v + d + 0.5f).toInt().coerceIn(0, 255)
                px[i] = (a shl 24) or (q(r) shl 16) or (q(g) shl 8) or q(b)
            }
        }
    }
}
