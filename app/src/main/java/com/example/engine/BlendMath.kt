package com.example.engine

import android.graphics.Bitmap
import com.example.data.model.BlendModeType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Photoshop's layer compositing computed per pixel: every blend mode (including those Android
 * lacks), Fill apart from Opacity (with Photoshop's different behaviour for the "special eight"
 * modes), Advanced Blending channels, Dissolve and knockout.
 */
object BlendMath {

    /** Modes where Fill works inside the blend instead of as transparency (Photoshop's special eight). */
    val SPECIAL_EIGHT = setOf(
        BlendModeType.COLOR_BURN, BlendModeType.LINEAR_BURN, BlendModeType.COLOR_DODGE, BlendModeType.ADD,
        BlendModeType.VIVID_LIGHT, BlendModeType.LINEAR_LIGHT, BlendModeType.HARD_MIX, BlendModeType.DIFFERENCE
    )

    /** Modes the platform blender cannot draw. */
    private val SOFTWARE_ONLY = setOf(
        BlendModeType.DISSOLVE, BlendModeType.DARKER_COLOR, BlendModeType.LIGHTER_COLOR, BlendModeType.LINEAR_BURN,
        BlendModeType.VIVID_LIGHT, BlendModeType.PIN_LIGHT, BlendModeType.HARD_MIX, BlendModeType.SUBTRACT,
        BlendModeType.DIVIDE, BlendModeType.LINEAR_LIGHT
    )

    /** Modes Android has only from API 29. */
    private val API29 = setOf(
        BlendModeType.SOFT_LIGHT, BlendModeType.HARD_LIGHT, BlendModeType.DIFFERENCE, BlendModeType.COLOR_DODGE,
        BlendModeType.COLOR_BURN, BlendModeType.EXCLUSION, BlendModeType.HUE, BlendModeType.SATURATION,
        BlendModeType.COLOR, BlendModeType.LUMINOSITY
    )

    fun needsSoftware(mode: BlendModeType, fill: Float, channels: Int, knockout: Boolean): Boolean =
        mode in SOFTWARE_ONLY || fill < 0.999f || (channels and 7) != 7 || knockout ||
            (android.os.Build.VERSION.SDK_INT < 29 && mode in API29)

    /**
     * Composites [layer] over [target] (same size, unpremultiplied ARGB) in place.
     * [channels]: bit 0 = R, 1 = G, 2 = B (Advanced Blending). [knockBase]: what a knockout
     * reveals under the layer (null = no knockout).
     */
    fun compose(
        target: Bitmap, layer: Bitmap, mode: BlendModeType, opacity: Float, fill: Float = 1f,
        channels: Int = 7, knockBase: Bitmap? = null
    ) {
        val w = min(target.width, layer.width); val h = min(target.height, layer.height)
        val op = opacity.coerceIn(0f, 1f); val fl = fill.coerceIn(0f, 1f)
        val special = mode in SPECIAL_EIGHT
        ImageProcessor.parallelRows(h) { y0, y1 ->
            val tb = IntArray(w); val lb = IntArray(w); val kb = if (knockBase != null) IntArray(w) else null
            val s = FloatArray(3); val d = FloatArray(3); val o = FloatArray(3)
            for (y in y0 until y1) {
                target.getPixels(tb, 0, w, 0, y, w, 1)
                layer.getPixels(lb, 0, w, 0, y, w, 1)
                kb?.let { knockBase!!.getPixels(it, 0, w, 0, y, min(w, knockBase.width), 1) }
                for (x in 0 until w) {
                    val lc = lb[x]
                    val la = (lc ushr 24) / 255f
                    if (la <= 0f) continue
                    var bc = tb[x]
                    // Knockout: under the layer the backdrop becomes the knockout base.
                    if (kb != null) bc = mixArgb(bc, kb[x], la * op)
                    var ab = (bc ushr 24) / 255f
                    // Source alpha: Fill is transparency except for the special eight.
                    var aS = la * op * (if (special) 1f else fl)
                    if (mode == BlendModeType.DISSOLVE) {
                        if (hash(x, y) >= aS) { tb[x] = bc; continue }
                        aS = 1f
                    }
                    if (aS <= 0f) { tb[x] = bc; continue }
                    s[0] = ((lc shr 16) and 255) / 255f; s[1] = ((lc shr 8) and 255) / 255f; s[2] = (lc and 255) / 255f
                    d[0] = ((bc shr 16) and 255) / 255f; d[1] = ((bc shr 8) and 255) / 255f; d[2] = (bc and 255) / 255f
                    if (special && fl < 0.999f && mode != BlendModeType.HARD_MIX) {
                        // Special eight: Fill fades the layer towards the mode's neutral colour.
                        val n = neutral(mode)
                        for (c in 0..2) s[c] = n + (s[c] - n) * fl
                    }
                    blend(mode, d, s, o, fl)
                    // Where the backdrop is transparent the layer shows as it is.
                    for (c in 0..2) o[c] = (1f - ab) * s[c] + ab * o[c]
                    // Channels left out of Advanced Blending keep the backdrop.
                    if ((channels and 7) != 7) for (c in 0..2) if ((channels shr c) and 1 == 0) o[c] = if (ab > 0f) d[c] else 0f
                    val ar = aS + ab * (1f - aS)
                    if (ar <= 0f) { tb[x] = 0; continue }
                    var r = 0; var g = 0; var b = 0
                    for (c in 0..2) {
                        val v = ((o[c] * aS + d[c] * ab * (1f - aS)) / ar).coerceIn(0f, 1f)
                        val iv = (v * 255f + 0.5f).toInt()
                        when (c) { 0 -> r = iv; 1 -> g = iv; else -> b = iv }
                    }
                    ab = ar
                    tb[x] = ((ab * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or (r shl 16) or (g shl 8) or b
                }
                target.setPixels(tb, 0, w, 0, y, w, 1)
            }
        }
    }

    private fun neutral(mode: BlendModeType): Float = when (mode) {
        BlendModeType.COLOR_BURN, BlendModeType.LINEAR_BURN -> 1f
        BlendModeType.VIVID_LIGHT, BlendModeType.LINEAR_LIGHT -> 0.5f
        else -> 0f // Color Dodge, Linear Dodge (Add), Difference
    }

    private fun mixArgb(a: Int, b: Int, t: Float): Int {
        if (t <= 0f) return a
        if (t >= 1f) return b
        fun ch(sh: Int) = (((a shr sh) and 255) * (1 - t) + ((b shr sh) and 255) * t + 0.5f).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Dissolve's per-pixel threshold (stable for a position). */
    private fun hash(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65536f
    }

    private fun lum(c: FloatArray) = 0.3f * c[0] + 0.59f * c[1] + 0.11f * c[2]

    private fun clipColor(c: FloatArray) {
        val l = lum(c); val n = min(c[0], min(c[1], c[2])); val x = max(c[0], max(c[1], c[2]))
        if (n < 0f) for (i in 0..2) c[i] = l + (c[i] - l) * l / (l - n).coerceAtLeast(1e-6f)
        if (x > 1f) for (i in 0..2) c[i] = l + (c[i] - l) * (1f - l) / (x - l).coerceAtLeast(1e-6f)
    }

    private fun setLum(c: FloatArray, l: Float) {
        val dl = l - lum(c)
        for (i in 0..2) c[i] += dl
        clipColor(c)
    }

    private fun sat(c: FloatArray) = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))

    private fun setSat(c: FloatArray, sv: Float) {
        val mx = max(c[0], max(c[1], c[2])); val mn = min(c[0], min(c[1], c[2]))
        for (i in 0..2) c[i] = if (mx > mn) (c[i] - mn) * sv / (mx - mn) else 0f
    }

    private fun colorBurn(a: Float, b: Float) = when { a >= 1f -> 1f; b <= 0f -> 0f; else -> 1f - min(1f, (1f - a) / b) }
    private fun colorDodge(a: Float, b: Float) = when { a <= 0f -> 0f; b >= 1f -> 1f; else -> min(1f, a / (1f - b)) }

    /** [o] = mode(backdrop [d], source [s]); [fill] only matters for Hard Mix. */
    internal fun blend(mode: BlendModeType, d: FloatArray, s: FloatArray, o: FloatArray, fill: Float = 1f) {
        when (mode) {
            BlendModeType.DARKER_COLOR -> { val src = lum(s) < lum(d); for (i in 0..2) o[i] = if (src) s[i] else d[i]; return }
            BlendModeType.LIGHTER_COLOR -> { val src = lum(s) > lum(d); for (i in 0..2) o[i] = if (src) s[i] else d[i]; return }
            BlendModeType.HUE -> { for (i in 0..2) o[i] = s[i]; setSat(o, sat(d)); setLum(o, lum(d)); return }
            BlendModeType.SATURATION -> { for (i in 0..2) o[i] = d[i]; setSat(o, sat(s)); setLum(o, lum(d)); return }
            BlendModeType.COLOR -> { for (i in 0..2) o[i] = s[i]; setLum(o, lum(d)); return }
            BlendModeType.LUMINOSITY -> { for (i in 0..2) o[i] = d[i]; setLum(o, lum(s)); return }
            else -> {}
        }
        for (i in 0..2) {
            val a = d[i]; val b = s[i]
            o[i] = when (mode) {
                BlendModeType.MULTIPLY -> a * b
                BlendModeType.SCREEN -> a + b - a * b
                BlendModeType.OVERLAY -> if (a <= 0.5f) 2f * a * b else 1f - 2f * (1f - a) * (1f - b)
                BlendModeType.DARKEN -> min(a, b)
                BlendModeType.LIGHTEN -> max(a, b)
                BlendModeType.SOFT_LIGHT -> if (b <= 0.5f) a - (1f - 2f * b) * a * (1f - a) else {
                    val dd = if (a <= 0.25f) ((16f * a - 12f) * a + 4f) * a else sqrt(a)
                    a + (2f * b - 1f) * (dd - a)
                }
                BlendModeType.HARD_LIGHT -> if (b <= 0.5f) 2f * a * b else 1f - 2f * (1f - a) * (1f - b)
                BlendModeType.DIFFERENCE -> abs(a - b)
                BlendModeType.EXCLUSION -> a + b - 2f * a * b
                BlendModeType.ADD -> min(1f, a + b)
                BlendModeType.COLOR_DODGE -> colorDodge(a, b)
                BlendModeType.COLOR_BURN -> colorBurn(a, b)
                BlendModeType.LINEAR_BURN -> max(0f, a + b - 1f)
                BlendModeType.LINEAR_LIGHT -> (a + 2f * b - 1f).coerceIn(0f, 1f)
                BlendModeType.VIVID_LIGHT -> if (b <= 0.5f) colorBurn(a, 2f * b) else colorDodge(a, 2f * (b - 0.5f))
                BlendModeType.PIN_LIGHT -> if (b <= 0.5f) min(a, 2f * b) else max(a, 2f * b - 1f)
                BlendModeType.HARD_MIX -> if (fill >= 0.999f) (if (a + b >= 1f) 1f else 0f)
                    else ((a - fill * (1f - b)) / (1f - fill)).coerceIn(0f, 1f)
                BlendModeType.SUBTRACT -> max(0f, a - b)
                BlendModeType.DIVIDE -> if (b <= 0f) (if (a > 0f) 1f else 0f) else min(1f, a / b)
                else -> b // Normal, Dissolve, Pass Through
            }
        }
    }
}
