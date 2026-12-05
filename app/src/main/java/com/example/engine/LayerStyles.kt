package com.example.engine

import android.graphics.Bitmap
import com.example.data.model.BlendModeType
import com.example.data.model.LayerStyle
import com.example.data.model.StrokePosition
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Photoshop's Layer Style effects, built from a layer's shape (the alpha of its rendered,
 * canvas-sized bitmap):
 *  - Drop Shadow and Outer Glow are drawn behind the layer ([behind]), each with its own blend
 *    mode (Multiply / Screen), hidden under the layer itself ("Layer knocks out drop shadow");
 *  - Inner Glow and Stroke are drawn into the layer's bitmap ([applyOnLayer]).
 * Fill opacity fades only the layer's own pixels, never its effects (as in Photoshop).
 */
object LayerStyles {

    /** Work area: the layer's opaque bounds grown by [margin], within the bitmap. */
    private class Region(val x0: Int, val y0: Int, val w: Int, val h: Int)

    private fun region(bmp: Bitmap, margin: Int): Region? {
        val w = bmp.width; val h = bmp.height
        val row = IntArray(w)
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var any = false
            for (x in 0 until w) if ((row[x] ushr 24) != 0) {
                any = true
                if (x < minX) minX = x
                if (x > maxX) maxX = x
            }
            if (any) { if (y < minY) minY = y; maxY = y }
        }
        if (maxX < 0) return null
        val x0 = (minX - margin).coerceAtLeast(0); val y0 = (minY - margin).coerceAtLeast(0)
        val x1 = (maxX + margin + 1).coerceAtMost(w); val y1 = (maxY + margin + 1).coerceAtMost(h)
        return Region(x0, y0, x1 - x0, y1 - y0)
    }

    private fun alphaOf(px: IntArray): FloatArray = FloatArray(px.size) { (px[it] ushr 24) / 255f }

    /** Three box blurs (about a Gaussian) whose total reach is about [size] pixels. */
    internal fun blur(src: FloatArray, w: Int, h: Int, size: Float): FloatArray {
        val r = (size / 3f).roundToInt()
        if (r < 1) return src.copyOf()
        var a = src.copyOf()
        var b = FloatArray(a.size)
        repeat(3) {
            // Horizontal.
            for (y in 0 until h) {
                val o = y * w
                var sum = 0f
                for (k in -r..r) sum += a[o + k.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    b[o + x] = sum / (2 * r + 1)
                    sum += a[o + (x + r + 1).coerceAtMost(w - 1)] - a[o + (x - r).coerceAtLeast(0)]
                }
            }
            // Vertical.
            for (x in 0 until w) {
                var sum = 0f
                for (k in -r..r) sum += b[k.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    a[y * w + x] = sum / (2 * r + 1)
                    sum += b[(y + r + 1).coerceAtMost(h - 1) * w + x] - b[(y - r).coerceAtLeast(0) * w + x]
                }
            }
        }
        return a
    }

    /** Spread / choke: a blurred matte made more solid (0 = soft, 1 = hard edge). */
    private fun spread(m: FloatArray, amount: Float) {
        if (amount <= 0.001f) return
        val k = 1f / max(1f - amount.coerceIn(0f, 1f), 0.02f)
        for (i in m.indices) m[i] = (m[i] * k).coerceAtMost(1f)
    }

    /**
     * Euclidean distance (pixels) from every pixel to the nearest pixel where [target] is true
     * (Felzenszwalb & Huttenlocher, exact).
     */
    internal fun distance(target: BooleanArray, w: Int, h: Int): FloatArray {
        // "Far": more than any real squared distance, small enough to keep float precision.
        val far = (w.toFloat() + h) * (w.toFloat() + h) * 2f
        val f = FloatArray(w * h) { if (target[it]) 0f else far }
        val n = max(w, h)
        val line = FloatArray(n); val out = FloatArray(n)
        val v = IntArray(n); val z = FloatArray(n + 1)
        // 1-D squared distance transform of line[0 until len] into out.
        fun pass(len: Int) {
            var k = 0
            v[0] = 0; z[0] = Float.NEGATIVE_INFINITY; z[1] = Float.POSITIVE_INFINITY
            for (q in 1 until len) {
                var s = ((line[q] + q.toFloat() * q) - (line[v[k]] + v[k].toFloat() * v[k])) / (2f * (q - v[k]))
                while (s <= z[k]) {
                    k--
                    s = ((line[q] + q.toFloat() * q) - (line[v[k]] + v[k].toFloat() * v[k])) / (2f * (q - v[k]))
                }
                k++
                v[k] = q; z[k] = s; z[k + 1] = Float.POSITIVE_INFINITY
            }
            k = 0
            for (q in 0 until len) {
                while (z[k + 1] < q) k++
                val p = v[k]
                out[q] = (q - p).toFloat() * (q - p) + line[p]
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) line[y] = f[y * w + x]
            pass(h)
            for (y in 0 until h) f[y * w + x] = out[y]
        }
        for (y in 0 until h) {
            System.arraycopy(f, y * w, line, 0, w)
            pass(w)
            System.arraycopy(out, 0, f, y * w, w)
        }
        for (i in f.indices) f[i] = sqrt(f[i])
        return f
    }

    private fun margin(st: LayerStyle, scale: Float): Int {
        var m = 0f
        if (st.shadowOn) m = max(m, (st.shadowSize + st.shadowDistance) * scale)
        if (st.glowOn) m = max(m, st.glowSize * scale)
        if (st.strokeOn) m = max(m, st.strokeSize * scale)
        return m.toInt() + 4
    }

    /**
     * Drop Shadow and Outer Glow of [layer] (canvas sized, [scale] = render pixels per document
     * pixel), each as a canvas-sized bitmap with its blend mode, to draw under the layer.
     */
    fun behind(layer: Bitmap, st: LayerStyle, scale: Float): List<Pair<Bitmap, BlendModeType>> {
        if (!st.shadowOn && !st.glowOn) return emptyList()
        val rg = region(layer, margin(st, scale)) ?: return emptyList()
        val w = rg.w; val h = rg.h
        val px = IntArray(w * h)
        layer.getPixels(px, 0, w, rg.x0, rg.y0, w, h)
        val a = alphaOf(px)
        val out = ArrayList<Pair<Bitmap, BlendModeType>>()
        fun emit(m: FloatArray, color: Int, opacity: Float, mode: BlendModeType) {
            val rgb = color and 0xFFFFFF
            val op = opacity.coerceIn(0f, 1f)
            val res = IntArray(w * h) { i ->
                // Hidden under the layer itself.
                val al = (m[i] * (1f - a[i]) * op * 255f + 0.5f).toInt().coerceIn(0, 255)
                if (al == 0) 0 else (al shl 24) or rgb
            }
            val bmp = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
            bmp.setPixels(res, 0, w, rg.x0, rg.y0, w, h)
            out.add(bmp to mode)
        }
        if (st.shadowOn) {
            // The light comes from [angle]: the shadow falls the other way.
            val rad = Math.toRadians(st.shadowAngle.toDouble())
            val dx = (-cos(rad) * st.shadowDistance * scale).roundToInt()
            val dy = (sin(rad) * st.shadowDistance * scale).roundToInt()
            val shifted = FloatArray(w * h)
            for (y in 0 until h) {
                val sy = y - dy
                if (sy !in 0 until h) continue
                for (x in 0 until w) {
                    val sx = x - dx
                    if (sx in 0 until w) shifted[y * w + x] = a[sy * w + sx]
                }
            }
            val m = blur(shifted, w, h, st.shadowSize * scale)
            spread(m, st.shadowSpread)
            emit(m, st.shadowColor, st.shadowOpacity, BlendModeType.MULTIPLY)
        }
        if (st.glowOn) {
            val m = blur(a, w, h, st.glowSize * scale)
            spread(m, st.glowSpread)
            // A glow is brighter than a plain blur reaching out: lift its falloff.
            for (i in m.indices) m[i] = sqrt(m[i])
            emit(m, st.glowColor, st.glowOpacity, BlendModeType.SCREEN)
        }
        return out
    }

    /** [s] (colour [sc], alpha [sa]) blended with [mode] over the unpremultiplied pixel [d]. */
    private fun over(d: Int, sc: Int, sa: Float, mode: BlendModeType, s: FloatArray, b: FloatArray, o: FloatArray): Int {
        if (sa <= 0f) return d
        val ab = (d ushr 24) / 255f
        s[0] = ((sc shr 16) and 255) / 255f; s[1] = ((sc shr 8) and 255) / 255f; s[2] = (sc and 255) / 255f
        b[0] = ((d shr 16) and 255) / 255f; b[1] = ((d shr 8) and 255) / 255f; b[2] = (d and 255) / 255f
        if (mode == BlendModeType.NORMAL) { o[0] = s[0]; o[1] = s[1]; o[2] = s[2] } else BlendMath.blend(mode, b, s, o)
        val ar = sa + ab * (1f - sa)
        if (ar <= 0f) return 0
        var c = 0
        for (k in 0..2) {
            val oc = (1f - ab) * s[k] + ab * o[k]
            val v = ((oc * sa + b[k] * ab * (1f - sa)) / ar * 255f + 0.5f).toInt().coerceIn(0, 255)
            c = (c shl 8) or v
        }
        return ((ar * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or c
    }

    /** [d] (normal) over the colour [sc] with alpha [sa]: the layer drawn on top of a stroke behind it. */
    private fun under(d: Int, sc: Int, sa: Float): Int {
        if (sa <= 0f) return d
        val ad = (d ushr 24) / 255f
        val ar = ad + sa * (1f - ad)
        if (ar <= 0f) return 0
        var c = 0
        for (sh in intArrayOf(16, 8, 0)) {
            val v = ((((d shr sh) and 255) * ad + ((sc shr sh) and 255) * sa * (1f - ad)) / ar + 0.5f).toInt().coerceIn(0, 255)
            c = (c shl 8) or v
        }
        return ((ar * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or c
    }

    /**
     * Fill opacity, Inner Glow and Stroke, applied to [layer] (mutable, canvas sized) in place.
     * After this the layer is drawn with Fill 100%.
     */
    fun applyOnLayer(layer: Bitmap, st: LayerStyle, scale: Float, fill: Float) {
        val needFx = st.innerGlowOn || st.strokeOn
        val f = fill.coerceIn(0f, 1f)
        if (!needFx && f >= 0.999f) return
        val rg = region(layer, if (st.strokeOn) (st.strokeSize * scale).toInt() + 4 else 2) ?: return
        val w = rg.w; val h = rg.h
        val px = IntArray(w * h)
        layer.getPixels(px, 0, w, rg.x0, rg.y0, w, h)
        val a = alphaOf(px)
        // Fill fades the layer's own pixels only.
        if (f < 0.999f) for (i in px.indices) {
            val al = ((px[i] ushr 24) * f + 0.5f).toInt()
            px[i] = (al shl 24) or (px[i] and 0xFFFFFF)
        }
        val s = FloatArray(3); val b = FloatArray(3); val o = FloatArray(3)
        if (st.innerGlowOn) {
            val size = st.innerGlowSize * scale
            val m = if (st.innerGlowCenter) {
                // From the centre: strongest far from the edges.
                val inside = BooleanArray(w * h) { a[it] < 0.5f }
                val d = distance(inside, w, h)
                FloatArray(w * h) { (1f - d[it] / size.coerceAtLeast(1f)).coerceIn(0f, 1f).let { t -> 1f - t } }
            } else {
                val inv = FloatArray(w * h) { 1f - a[it] }
                // The edge seen from inside: what is outside the shape, blurred inwards.
                blur(inv, w, h, size).also { spread(it, st.innerGlowChoke) }.also { m -> for (i in m.indices) m[i] = sqrt(m[i].coerceAtLeast(0f)) }
            }
            val op = st.innerGlowOpacity.coerceIn(0f, 1f)
            val gc = st.innerGlowColor
            for (i in px.indices) if (a[i] > 0f) {
                px[i] = over(px[i], gc, (m[i] * a[i] * op).coerceIn(0f, 1f), BlendModeType.SCREEN, s, b, o)
            }
        }
        if (st.strokeOn) {
            val size = (st.strokeSize * scale).coerceAtLeast(0.5f)
            val solid = BooleanArray(w * h) { a[it] >= 0.5f }
            val op = st.strokeOpacity.coerceIn(0f, 1f)
            val sc = st.strokeColor
            val outer = when (st.strokePosition) { StrokePosition.OUTSIDE -> size; StrokePosition.CENTER -> size / 2f; else -> 0f }
            val inner = when (st.strokePosition) { StrokePosition.INSIDE -> size; StrokePosition.CENTER -> size / 2f; else -> 0f }
            if (outer > 0f) {
                // Outside: behind the layer, reaching [outer] pixels out from its edge.
                val d = distance(solid, w, h)
                for (i in px.indices) {
                    // Only outside the shape (and in its soft edge), so a layer with Fill 0 stays hollow.
                    val cov = if (solid[i]) 1f - a[i] else (outer + 0.5f - d[i]).coerceIn(0f, 1f)
                    if (cov > 0f) px[i] = under(px[i], sc, cov * op)
                }
            }
            if (inner > 0f) {
                // Inside: over the layer, [inner] pixels in from its edge.
                val outside = BooleanArray(w * h) { !solid[it] }
                val d = distance(outside, w, h)
                for (i in px.indices) if (a[i] > 0f) {
                    val cov = (inner + 0.5f - d[i]).coerceIn(0f, 1f) * a[i]
                    if (cov > 0f) px[i] = over(px[i], sc, cov * op, BlendModeType.NORMAL, s, b, o)
                }
            }
        }
        layer.setPixels(px, 0, w, rg.x0, rg.y0, w, h)
    }
}
