package com.example.engine

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Puppet Warp: pins on the image; moving pins bends the image around them while it stays as
 * stiff as possible (moving least squares, Schaefer et al. 2006). [rigid] keeps shapes rigid
 * (no stretching); otherwise similarity (shapes may grow or shrink). Pins are in the image's
 * own pixels (any scale: the result is the same at preview and full size).
 */
object PuppetWarp {

    class Pin(val sx: Float, val sy: Float, var tx: Float, var ty: Float)

    /** Where the image point ([x], [y]) goes; [alpha] sets how local each pin's pull is. */
    fun map(x: Float, y: Float, pins: List<Pin>, rigid: Boolean, alpha: Float = 1.5f, out: FloatArray) {
        if (pins.isEmpty()) { out[0] = x; out[1] = y; return }
        if (pins.size == 1) { out[0] = x + pins[0].tx - pins[0].sx; out[1] = y + pins[0].ty - pins[0].sy; return }
        var sw = 0.0; var px = 0.0; var py = 0.0; var qx = 0.0; var qy = 0.0
        val w = DoubleArray(pins.size)
        for ((i, p) in pins.withIndex()) {
            val d2 = ((p.sx - x) * (p.sx - x) + (p.sy - y) * (p.sy - y)).toDouble()
            if (d2 < 1e-8) { out[0] = p.tx; out[1] = p.ty; return }
            w[i] = 1.0 / d2.pow(alpha.toDouble())
            sw += w[i]; px += w[i] * p.sx; py += w[i] * p.sy; qx += w[i] * p.tx; qy += w[i] * p.ty
        }
        px /= sw; py /= sw; qx /= sw; qy /= sw
        val dx = x - px; val dy = y - py
        // Complex form: f(v) = Σ w q̂ conj(p̂) (v − p*) / μ.
        var fr = 0.0; var fi = 0.0; var mu = 0.0
        for ((i, p) in pins.withIndex()) {
            val ax = p.sx - px; val ay = p.sy - py
            val bx = p.tx - qx; val by = p.ty - qy
            // q̂ · conj(p̂)
            val cr = bx * ax + by * ay; val ci = by * ax - bx * ay
            fr += w[i] * (cr * dx - ci * dy); fi += w[i] * (cr * dy + ci * dx)
            mu += w[i] * (ax * ax + ay * ay)
        }
        if (rigid) {
            val len = hypot(fr, fi)
            val dl = sqrt(dx * dx + dy * dy)
            if (len > 1e-12) { fr = fr / len * dl; fi = fi / len * dl } else { fr = dx; fi = dy }
        } else if (mu > 1e-12) { fr /= mu; fi /= mu }
        out[0] = (fr + qx).toFloat(); out[1] = (fi + qy).toFloat()
    }

    /**
     * Mesh vertices ((grid+1)² points, x, y) of a [w]×[h] image warped by [pins]; and their
     * bounds (left, top, right, bottom).
     */
    fun mesh(w: Float, h: Float, pins: List<Pin>, rigid: Boolean, grid: Int = 40): Pair<FloatArray, FloatArray> {
        val verts = FloatArray((grid + 1) * (grid + 1) * 2)
        val o = FloatArray(2)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        var k = 0
        for (j in 0..grid) for (i in 0..grid) {
            map(i * w / grid, j * h / grid, pins, rigid, out = o)
            verts[k++] = o[0]; verts[k++] = o[1]
            l = min(l, o[0]); t = min(t, o[1]); r = max(r, o[0]); b = max(b, o[1])
        }
        return verts to floatArrayOf(l, t, r, b)
    }
}

/**
 * Content-Aware Scale (seam carving, Avidan & Shamir 2007): changes the width and height by
 * removing or doubling the least noticeable paths of pixels, so people, objects and [protect]ed
 * areas keep their shape. The seams are found on a small copy; the full-size image is then
 * resampled along them, so it stays fast at any resolution.
 */
object ContentAwareScale {

    /**
     * For a [w]×[h] image ([lum] lightness 0..1) and an output width [nw]: for every output
     * row, the source x of each output column (a monotonic map). [protect] (0..1) raises the
     * cost of passing through an area.
     */
    internal fun columnMaps(lum: FloatArray, w: Int, h: Int, nw: Int, protect: FloatArray?): Array<FloatArray> {
        if (nw == w) return Array(h) { FloatArray(w) { x -> x.toFloat() } }
        val k = kotlin.math.abs(nw - w).coerceAtMost(w - 2)
        // Energy: gradient magnitude, plus the protected areas.
        val e = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val gx = lum[y * w + min(w - 1, x + 1)] - lum[y * w + max(0, x - 1)]
            val gy = lum[min(h - 1, y + 1) * w + x] - lum[max(0, y - 1) * w + x]
            e[i] = kotlin.math.abs(gx) + kotlin.math.abs(gy) + (protect?.get(i) ?: 0f) * 10f
        }
        // Remove k seams from an index image, remembering which source columns went.
        val idx = Array(h) { IntArray(w) { it } }
        val en = Array(h) { y -> FloatArray(w) { x -> e[y * w + x] } }
        var cw = w
        val removed = Array(h) { ArrayList<Int>(k) }
        val cost = Array(h) { FloatArray(w) }
        val from = Array(h) { IntArray(w) }
        repeat(k) {
            for (x in 0 until cw) cost[0][x] = en[0][x]
            for (y in 1 until h) for (x in 0 until cw) {
                var best = cost[y - 1][x]; var bx = x
                if (x > 0 && cost[y - 1][x - 1] < best) { best = cost[y - 1][x - 1]; bx = x - 1 }
                if (x < cw - 1 && cost[y - 1][x + 1] < best) { best = cost[y - 1][x + 1]; bx = x + 1 }
                cost[y][x] = en[y][x] + best; from[y][x] = bx
            }
            var x = 0
            for (c in 1 until cw) if (cost[h - 1][c] < cost[h - 1][x]) x = c
            for (y in h - 1 downTo 0) {
                removed[y].add(idx[y][x])
                // Neighbours of a removed pixel become a little costlier (seams spread out).
                if (x > 0) en[y][x - 1] += en[y][x] * 0.5f
                if (x < cw - 1) en[y][x + 1] += en[y][x] * 0.5f
                System.arraycopy(idx[y], x + 1, idx[y], x, cw - x - 1)
                System.arraycopy(en[y], x + 1, en[y], x, cw - x - 1)
                if (y > 0) x = from[y][x]
            }
            cw--
        }
        return Array(h) { y ->
            if (nw < w) FloatArray(nw) { c -> idx[y][c].toFloat() }
            else {
                // Enlarging: the k cheapest seams are doubled (the copy sits between neighbours).
                val dup = removed[y].toHashSet()
                val row = FloatArray(nw)
                var o = 0
                for (x in 0 until w) {
                    if (o < nw) row[o++] = x.toFloat()
                    if (x in dup && o < nw) row[o++] = (x + if (x < w - 1) 0.5f else 0f)
                }
                while (o < nw) { row[o] = (w - 1).toFloat(); o++ }
                row
            }
        }
    }

    /**
     * [px] ([w]×[h] ARGB) resized to [nw]×[nh] content-aware. [protect] (w×h 0..1, optional)
     * marks areas to keep. Seams are found at most [work] px wide/high.
     */
    fun scale(px: IntArray, w: Int, h: Int, nw: Int, nh: Int, protect: FloatArray?, work: Int = 400, checkCancel: () -> Unit = {}): IntArray {
        var cur = px; var cw = w; var ch = h
        var prot = protect
        if (nw != w) {
            cur = scaleWidth(cur, cw, ch, nw, prot, work, checkCancel)
            prot = prot?.let { resampleProtect(it, cw, ch, nw, ch) }
            cw = nw
        }
        if (nh != h) {
            checkCancel()
            val t = transpose(cur, cw, ch)
            val tp = prot?.let { transposeF(it, cw, ch) }
            val r = scaleWidth(t, ch, cw, nh, tp, work, checkCancel)
            cur = transpose(r, nh, cw); ch = nh
        }
        return cur
    }

    private fun scaleWidth(px: IntArray, w: Int, h: Int, nw: Int, protect: FloatArray?, work: Int, checkCancel: () -> Unit): IntArray {
        // Seams on a copy at most [work] px wide; heights reduced by the same factor.
        val s = min(1f, work / max(w, h).toFloat())
        val sw = max(4, (w * s).toInt()); val sh = max(4, (h * s).toInt())
        val lum = FloatArray(sw * sh); val prot = protect?.let { FloatArray(sw * sh) }
        for (y in 0 until sh) for (x in 0 until sw) {
            val sx = min(w - 1, (x * w / sw)); val sy = min(h - 1, (y * h / sh))
            val p = px[sy * w + sx]
            lum[y * sw + x] = (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f
            if (prot != null) prot[y * sw + x] = protect[sy * w + sx]
        }
        val tw = max(2, (sw * nw / w.toFloat()).toInt().let { if (nw > w) max(it, sw + 1) else it })
        // Enlarging more than double goes through several rounds of at most doubling.
        val maps = columnMaps(lum, sw, sh, min(tw, sw * 2 - 2).coerceAtLeast(2), prot)
        val mw = maps[0].size
        checkCancel()
        val out = IntArray(nw * h)
        for (y in 0 until h) {
            if (y % 64 == 0) checkCancel()
            val fy = ((y + 0.5f) * sh / h - 0.5f).coerceIn(0f, sh - 1f)
            val y0 = fy.toInt(); val y1 = min(sh - 1, y0 + 1); val ty = fy - y0
            val r0 = maps[y0]; val r1 = maps[y1]
            for (x in 0 until nw) {
                val u = ((x + 0.5f) * mw / nw - 0.5f).coerceIn(0f, mw - 1f)
                val u0 = u.toInt(); val u1 = min(mw - 1, u0 + 1); val tu = u - u0
                val a = r0[u0] + (r0[u1] - r0[u0]) * tu
                val b = r1[u0] + (r1[u1] - r1[u0]) * tu
                val srcSmall = a + (b - a) * ty
                val sxF = ((srcSmall + 0.5f) * w / sw - 0.5f).coerceIn(0f, w - 1f)
                out[y * nw + x] = sample(px, w, sxF, y)
            }
        }
        return out
    }

    private fun sample(px: IntArray, w: Int, x: Float, y: Int): Int {
        val x0 = x.toInt(); val x1 = min(w - 1, x0 + 1); val t = x - x0
        val a = px[y * w + x0]; val b = px[y * w + x1]
        fun ch(sh: Int): Int = ((((a ushr sh) and 255) * (1 - t) + ((b ushr sh) and 255) * t) + 0.5f).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun transpose(px: IntArray, w: Int, h: Int): IntArray { val o = IntArray(w * h); for (y in 0 until h) for (x in 0 until w) o[x * h + y] = px[y * w + x]; return o }
    private fun transposeF(px: FloatArray, w: Int, h: Int): FloatArray { val o = FloatArray(w * h); for (y in 0 until h) for (x in 0 until w) o[x * h + y] = px[y * w + x]; return o }
    private fun resampleProtect(p: FloatArray, w: Int, h: Int, nw: Int, nh: Int) = FloatArray(nw * nh) { i -> p[min(h - 1, (i / nw) * h / nh) * w + min(w - 1, (i % nw) * w / nw)] }
}
