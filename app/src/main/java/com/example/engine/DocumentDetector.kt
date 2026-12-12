package com.example.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A document outline: corners TL, TR, BR, BL as x0, y0 … x3, y3 in source pixels, and a score
 * in 0..1 (how well its sides lie on real edges with contrast across them).
 */
class DocumentQuad(val points: FloatArray, val score: Float) {
    val isConfident: Boolean get() = score >= DocumentDetector.CONFIDENT
}

/**
 * Finds documents, posters, screens and boards in a photo, the way scanner apps do:
 * colour-aware edges → straight lines (oriented Hough transform) → every four-sided shape the
 * lines can form (plus the largest region unlike the background) → scored by edge support along
 * the sides, contrast across them, shape and size → the best ones refined on the full-resolution
 * image to sub-pixel accuracy. Corners come from intersecting the sides, so a finger over a
 * corner, a folded or rounded corner does not pull it off, and a corner cut off by the frame
 * is placed where it really is, outside the photo.
 *
 * Pure Kotlin (no Android types), so it runs anywhere.
 */
object DocumentDetector {
    private const val WORK = 512
    private const val MAX_LINES = 22
    internal const val CONFIDENT = 0.55f
    private const val MIN_SCORE = 0.33f

    private class Line(val theta: Double, val rho: Double, val votes: Int, val border: Boolean) {
        val nx = cos(theta); val ny = sin(theta)
    }

    private class Work(
        val w: Int, val h: Int,
        val y: FloatArray, val cb: FloatArray, val cr: FloatArray,
        val gx: FloatArray, val gy: FloatArray, val mag: FloatArray, val edgeT: Float
    )

    /**
     * Up to [maxCandidates] distinct outlines in [px] ([w]×[h] ARGB), best first; empty when
     * nothing convincing is found. [hint]: corners proposed by the neural network (in [px]
     * pixels) with its page probability [hintProb]; scored like every other candidate.
     */
    fun detect(
        px: IntArray, w: Int, h: Int, maxCandidates: Int = 3,
        hint: FloatArray? = null, hintProb: Float = 0f,
        checkCancel: () -> Unit = {}
    ): List<DocumentQuad> {
        if (w < 16 || h < 16 || px.size < w * h) return emptyList()
        val f = max(1, ceil(max(w, h) / WORK.toDouble()).toInt())
        val work = prepare(px, w, h, f)
        checkCancel()
        val lines = houghLines(work)
        checkCancel()
        val quads = ArrayList<Pair<FloatArray, Float>>()
        // Four-sided shapes made of two roughly parallel pairs of lines.
        val all = lines + borderLines(work)
        val pairs = ArrayList<IntArray>()
        val minSep = 0.12 * min(work.w, work.h)
        for (i in all.indices) for (j in i + 1 until all.size) {
            val a = all[i]; val b = all[j]
            if (a.border && b.border) continue
            if (angleBetween(a.theta, b.theta) > Math.toRadians(32.0)) continue
            val cx = work.w / 2.0; val cy = work.h / 2.0
            val da = a.nx * cx + a.ny * cy - a.rho
            val db = b.nx * cx + b.ny * cy - b.rho
            // Distance between the lines at the centre (normals may point opposite ways).
            val sep = if (a.nx * b.nx + a.ny * b.ny > 0) abs(da - db) else abs(da + db)
            if (sep < minSep) continue
            pairs.add(intArrayOf(i, j))
        }
        for (p in pairs.indices) {
            if (p % 16 == 0) checkCancel()
            for (q in p + 1 until pairs.size) {
                val p1 = pairs[p]; val p2 = pairs[q]
                if (p1[0] == p2[0] || p1[0] == p2[1] || p1[1] == p2[0] || p1[1] == p2[1]) continue
                val borders = listOf(p1[0], p1[1], p2[0], p2[1]).count { all[it].border }
                if (borders > 2) continue
                if (angleBetween(meanAngle(all[p1[0]], all[p1[1]]), meanAngle(all[p2[0]], all[p2[1]])) < Math.toRadians(50.0)) continue
                val c = quadFromLines(all[p1[0]], all[p2[0]], all[p1[1]], all[p2[1]]) ?: continue
                val s = scoreQuad(work, c)
                if (s >= MIN_SCORE) quads.add(c to s)
            }
        }
        // The largest region whose colour differs from the border, as one more candidate.
        regionQuad(work)?.let { c -> val s = scoreQuad(work, c); if (s >= MIN_SCORE) quads.add(c to s) }
        // The network's outline: a small preference when its edges check out; when they are too
        // faint to measure, still offered (as unsure) if the network is sure and the shape is sane.
        if (hint != null && hint.size >= 8 && hint.all { it.isFinite() }) {
            val c = order(FloatArray(8) { k -> (hint[k] + 0.5f) / f - 0.5f })
            var s = scoreQuad(work, c)
            if (s > 0f) s = min(1f, s + 0.06f * hintProb.coerceIn(0f, 1f))
            else if (hintProb >= 0.9f && shapeOk(work, c)) s = 0.4f
            if (s >= MIN_SCORE) quads.add(c to s)
        }
        checkCancel()
        quads.sortByDescending { it.second }
        val diag = hypot(work.w.toDouble(), work.h.toDouble()).toFloat()
        val picked = ArrayList<Pair<FloatArray, Float>>()
        for (q in quads) {
            if (picked.any { maxCornerDistance(it.first, q.first) < diag * 0.05f }) continue
            picked.add(q)
            if (picked.size >= maxCandidates) break
        }
        return picked.map { (c, s) ->
            checkCancel()
            val full = FloatArray(8) { k -> ((c[k] + 0.5f) * f - 0.5f) }
            val refined = refine(px, w, h, full, f)
            DocumentQuad(order(clampToImage(refined, w, h, 2f * f)), s)
        }
    }

    // ---------------------------------------------------------------- preparation

    private fun prepare(px: IntArray, w: Int, h: Int, f: Int): Work {
        val sw = max(8, w / f); val sh = max(8, h / f)
        val y = FloatArray(sw * sh); val cb = FloatArray(sw * sh); val cr = FloatArray(sw * sh)
        val inv = 1f / (f * f)
        for (sy in 0 until sh) for (sx in 0 until sw) {
            var r = 0; var g = 0; var b = 0
            for (dy in 0 until f) {
                val row = min(h - 1, sy * f + dy) * w
                for (dx in 0 until f) {
                    val p = px[row + min(w - 1, sx * f + dx)]
                    r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                }
            }
            val rf = r * inv; val gf = g * inv; val bf = b * inv
            val l = 0.299f * rf + 0.587f * gf + 0.114f * bf
            val i = sy * sw + sx
            y[i] = l; cb[i] = (bf - l) * 0.564f; cr[i] = (rf - l) * 0.713f
        }
        for (ch in arrayOf(y, cb, cr)) blur(ch, sw, sh)
        val gx = FloatArray(sw * sh); val gy = FloatArray(sw * sh); val mag = FloatArray(sw * sh)
        for (yy in 1 until sh - 1) for (xx in 1 until sw - 1) {
            val i = yy * sw + xx
            var bx = 0f; var by = 0f; var bm = -1f
            for ((k, ch) in arrayOf(y, cb, cr).withIndex()) {
                val wgt = if (k == 0) 1f else 1.6f
                val sx = (ch[i - sw + 1] + 2 * ch[i + 1] + ch[i + sw + 1] - ch[i - sw - 1] - 2 * ch[i - 1] - ch[i + sw - 1]) * 0.25f * wgt
                val sy = (ch[i + sw - 1] + 2 * ch[i + sw] + ch[i + sw + 1] - ch[i - sw - 1] - 2 * ch[i - sw] - ch[i - sw + 1]) * 0.25f * wgt
                val m = sx * sx + sy * sy
                if (m > bm) { bm = m; bx = sx; by = sy }
            }
            gx[i] = bx; gy[i] = by; mag[i] = sqrt(bm)
        }
        // Edge threshold from the picture itself: well above the noise, a share of the strong edges.
        val hist = IntArray(256)
        var n = 0
        for (yy in 1 until sh - 1) for (xx in 1 until sw - 1) { hist[mag[yy * sw + xx].toInt().coerceIn(0, 255)]++; n++ }
        fun pct(p: Float): Float { var acc = 0; val target = (n * p).toInt(); for (t in 0..255) { acc += hist[t]; if (acc >= target) return t.toFloat() }; return 255f }
        val edgeT = max(3.5f, pct(0.5f) * 2.5f)
        return Work(sw, sh, y, cb, cr, gx, gy, mag, edgeT)
    }

    private fun blur(ch: FloatArray, w: Int, h: Int) {
        val tmp = FloatArray(ch.size)
        for (y in 0 until h) for (x in 0 until w) {
            val r = y * w
            fun at(xx: Int) = ch[r + xx.coerceIn(0, w - 1)]
            tmp[r + x] = (at(x - 2) + 4 * at(x - 1) + 6 * at(x) + 4 * at(x + 1) + at(x + 2)) / 16f
        }
        for (y in 0 until h) for (x in 0 until w) {
            fun at(yy: Int) = tmp[yy.coerceIn(0, h - 1) * w + x]
            ch[y * w + x] = (at(y - 2) + 4 * at(y - 1) + 6 * at(y) + 4 * at(y + 1) + at(y + 2)) / 16f
        }
    }

    // ---------------------------------------------------------------- lines

    private fun houghLines(wk: Work): List<Line> {
        val w = wk.w; val h = wk.h
        val d = ceil(hypot(w.toDouble(), h.toDouble())).toInt()
        val rhoN = 2 * d + 1
        val acc = IntArray(180 * rhoN)
        val cosT = DoubleArray(180) { cos(Math.toRadians(it.toDouble())) }
        val sinT = DoubleArray(180) { sin(Math.toRadians(it.toDouble())) }
        for (y in 2 until h - 2) for (x in 2 until w - 2) {
            val i = y * w + x
            val m = wk.mag[i]
            if (m < wk.edgeT) continue
            // Thin edges: keep only the maximum across the edge.
            val gx = wk.gx[i] / m; val gy = wk.gy[i] / m
            val ox = gx.roundToInt(); val oy = gy.roundToInt()
            if (wk.mag[i + oy * w + ox] > m || wk.mag[i - oy * w - ox] >= m) continue
            var t0 = Math.toDegrees(atan2(gy.toDouble(), gx.toDouble()))
            if (t0 < 0) t0 += 180.0
            if (t0 >= 180) t0 -= 180.0
            val tc = t0.roundToInt()
            for (dt in -3..3) {
                var t = tc + dt
                if (t < 0) t += 180
                if (t >= 180) t -= 180
                val rho = (x * cosT[t] + y * sinT[t]).roundToInt() + d
                acc[t * rhoN + rho]++
            }
        }
        val minVotes = max(12, (0.07 * min(w, h)).toInt())
        val peaks = ArrayList<Int>()
        for (t in 0 until 180) for (r in 0 until rhoN) {
            val v = acc[t * rhoN + r]
            if (v < minVotes) continue
            var isMax = true
            loop@ for (dt in -2..2) for (dr in -2..2) {
                if (dt == 0 && dr == 0) continue
                val tt = t + dt; val rr = r + dr
                if (tt !in 0 until 180 || rr !in 0 until rhoN) continue
                val o = acc[tt * rhoN + rr]
                if (o > v || (o == v && (dt < 0 || (dt == 0 && dr < 0)))) { isMax = false; break@loop }
            }
            if (isMax) peaks.add(t * rhoN + r)
        }
        peaks.sortByDescending { acc[it] }
        val out = ArrayList<Line>()
        for (pk in peaks) {
            val t = pk / rhoN; val r = pk % rhoN - d
            val th = Math.toRadians(t.toDouble())
            val line = Line(th, r.toDouble(), acc[pk], false)
            if (out.any { sameLine(it, line) }) continue
            out.add(line)
            if (out.size >= MAX_LINES) break
        }
        return out
    }

    private fun sameLine(a: Line, b: Line): Boolean {
        val dot = a.nx * b.nx + a.ny * b.ny
        if (abs(dot) < cos(Math.toRadians(5.0))) return false
        return if (dot > 0) abs(a.rho - b.rho) < 6 else abs(a.rho + b.rho) < 6
    }

    private fun borderLines(wk: Work) = listOf(
        Line(0.0, 0.0, 0, true), Line(0.0, (wk.w - 1).toDouble(), 0, true),
        Line(PI / 2, 0.0, 0, true), Line(PI / 2, (wk.h - 1).toDouble(), 0, true)
    )

    private fun angleBetween(a: Double, b: Double): Double {
        var d = abs(a - b) % PI
        if (d > PI / 2) d = PI - d
        return d
    }

    private fun meanAngle(a: Line, b: Line): Double {
        // Directions are defined modulo PI: average on the doubled angle.
        val s = sin(2 * a.theta) + sin(2 * b.theta); val c = cos(2 * a.theta) + cos(2 * b.theta)
        return atan2(s, c) / 2
    }

    private fun intersect(a: Line, b: Line): DoubleArray? {
        val det = a.nx * b.ny - a.ny * b.nx
        if (abs(det) < 1e-6) return null
        return doubleArrayOf((a.rho * b.ny - a.ny * b.rho) / det, (a.nx * b.rho - a.rho * b.nx) / det)
    }

    /** Corners of the quad bounded by [a1]‖[a2] and [b1]‖[b2], or null when it is not a sensible one. */
    private fun quadFromLines(a1: Line, b1: Line, a2: Line, b2: Line): FloatArray? {
        val p0 = intersect(a1, b1) ?: return null
        val p1 = intersect(a1, b2) ?: return null
        val p2 = intersect(a2, b2) ?: return null
        val p3 = intersect(a2, b1) ?: return null
        return floatArrayOf(
            p0[0].toFloat(), p0[1].toFloat(), p1[0].toFloat(), p1[1].toFloat(),
            p2[0].toFloat(), p2[1].toFloat(), p3[0].toFloat(), p3[1].toFloat()
        )
    }

    // ---------------------------------------------------------------- region candidate

    private fun regionQuad(wk: Work): FloatArray? {
        val w = wk.w; val h = wk.h
        val idx = ArrayList<Int>()
        for (x in 0 until w) { idx.add(x); idx.add((h - 1) * w + x) }
        for (y in 0 until h) { idx.add(y * w); idx.add(y * w + w - 1) }
        fun med(a: FloatArray) = idx.map { a[it] }.sorted()[idx.size / 2]
        val by = med(wk.y); val bcb = med(wk.cb); val bcr = med(wk.cr)
        val diff = IntArray(w * h) { i ->
            val dy = wk.y[i] - by; val db = (wk.cb[i] - bcb) * 1.6f; val dr = (wk.cr[i] - bcr) * 1.6f
            sqrt(dy * dy + db * db + dr * dr).toInt().coerceIn(0, 441)
        }
        val hist = IntArray(442)
        diff.forEach { hist[it]++ }
        var sumAll = 0.0
        for (t in hist.indices) sumAll += t * hist[t].toDouble()
        var sumB = 0.0; var wB = 0; var best = 0.0; var thr = 20
        for (t in hist.indices) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = diff.size - wB
            if (wF == 0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB; val mF = (sumAll - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; thr = t }
        }
        thr = thr.coerceAtLeast(15)
        val label = IntArray(w * h) { -1 }
        var stack = IntArray(4096)
        var bestLabel = -1; var bestSize = 0; var next = 0
        for (s in diff.indices) {
            if (diff[s] <= thr || label[s] >= 0) continue
            var sp = 0; var size = 0
            label[s] = next; stack[sp++] = s
            while (sp > 0) {
                val i = stack[--sp]; size++
                val x = i % w; val y = i / w
                for (j in intArrayOf(if (x > 0) i - 1 else -1, if (x < w - 1) i + 1 else -1, if (y > 0) i - w else -1, if (y < h - 1) i + w else -1)) {
                    if (j >= 0 && diff[j] > thr && label[j] < 0) {
                        label[j] = next
                        if (sp == stack.size) stack = stack.copyOf(stack.size * 2)
                        stack[sp++] = j
                    }
                }
            }
            if (size > bestSize) { bestSize = size; bestLabel = next }
            next++
        }
        val total = w * h
        if (bestLabel < 0 || bestSize < total * 0.06f || bestSize > total * 0.97f) return null
        // Corners: the region's points farthest along the four diagonal directions, then the
        // same along the axes; keep whichever set encloses more of the region.
        fun extremes(dirs: Array<IntArray>): FloatArray {
            val bestV = IntArray(4) { Int.MIN_VALUE }; val bestI = IntArray(4)
            for (i in label.indices) {
                if (label[i] != bestLabel) continue
                val x = i % w; val y = i / w
                for (k in 0..3) { val v = dirs[k][0] * x + dirs[k][1] * y; if (v > bestV[k]) { bestV[k] = v; bestI[k] = i } }
            }
            return FloatArray(8) { k -> val i = bestI[k / 2]; if (k % 2 == 0) (i % w).toFloat() else (i / w).toFloat() }
        }
        val diagQ = extremes(arrayOf(intArrayOf(-1, -1), intArrayOf(1, -1), intArrayOf(1, 1), intArrayOf(-1, 1)))
        val axisQ = extremes(arrayOf(intArrayOf(0, -1), intArrayOf(1, 0), intArrayOf(0, 1), intArrayOf(-1, 0)))
        return if (polyArea(axisQ) > polyArea(diagQ) * 1.08f) axisQ else diagQ
    }

    // ---------------------------------------------------------------- scoring

    private fun polyArea(c: FloatArray): Float {
        var s = 0f
        for (k in 0..3) { val j = (k + 1) % 4; s += c[2 * k] * c[2 * j + 1] - c[2 * j] * c[2 * k + 1] }
        return abs(s) / 2f
    }

    private fun borderSides(c: FloatArray, w: Int, h: Int): Int = (0..3).count { k ->
        val j = (k + 1) % 4
        val x0 = c[2 * k]; val y0 = c[2 * k + 1]; val x1 = c[2 * j]; val y1 = c[2 * j + 1]
        (abs(x0) < 2f && abs(x1) < 2f) || (abs(x0 - (w - 1)) < 2f && abs(x1 - (w - 1)) < 2f) ||
            (abs(y0) < 2f && abs(y1) < 2f) || (abs(y0 - (h - 1)) < 2f && abs(y1 - (h - 1)) < 2f)
    }

    private fun encloses(outer: FloatArray, inner: FloatArray, w: Int, h: Int): Boolean {
        val tol = 0.02f * hypot(w.toFloat(), h.toFloat())
        val cx = (outer[0] + outer[2] + outer[4] + outer[6]) / 4f; val cy = (outer[1] + outer[3] + outer[5] + outer[7]) / 4f
        for (p in 0..3) {
            val x = inner[2 * p]; val y = inner[2 * p + 1]
            for (k in 0..3) {
                val j = (k + 1) % 4
                val ex = outer[2 * j] - outer[2 * k]; val ey = outer[2 * j + 1] - outer[2 * k + 1]
                val len = hypot(ex, ey).coerceAtLeast(1e-3f)
                // Signed distance to the side, positive towards the centre.
                val sc = (ex * (cy - outer[2 * k + 1]) - ey * (cx - outer[2 * k])) / len
                val sp = (ex * (y - outer[2 * k + 1]) - ey * (x - outer[2 * k])) / len
                if (sp * kotlin.math.sign(sc) < -tol) return false
            }
        }
        return true
    }

    private fun isConvex(c: FloatArray): Boolean {
        var sign = 0
        for (k in 0..3) {
            val a = k; val b = (k + 1) % 4; val d = (k + 2) % 4
            val cross = (c[2 * b] - c[2 * a]) * (c[2 * d + 1] - c[2 * b + 1]) - (c[2 * b + 1] - c[2 * a + 1]) * (c[2 * d] - c[2 * b])
            val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (s == 0) return false
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    private fun sample(a: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val xi = x.toInt().coerceIn(0, w - 1); val yi = y.toInt().coerceIn(0, h - 1)
        return a[yi * w + xi]
    }

    /** Within reach of the photo, convex, a sensible size, no extreme angles. */
    private fun shapeOk(wk: Work, c: FloatArray): Boolean {
        val w = wk.w; val h = wk.h
        for (k in 0..3) {
            val x = c[2 * k]; val y = c[2 * k + 1]
            if (!x.isFinite() || !y.isFinite()) return false
            if (x < -0.35f * w || x > 1.35f * w || y < -0.35f * h || y > 1.35f * h) return false
        }
        if (!isConvex(c)) return false
        val area = polyArea(c) / (w.toFloat() * h)
        if (area < 0.06f || area > 1.05f) return false
        // Interior angles between 35° and 145°.
        for (k in 0..3) {
            val p = (k + 3) % 4; val n = (k + 1) % 4
            val ax = c[2 * p] - c[2 * k]; val ay = c[2 * p + 1] - c[2 * k + 1]
            val bx = c[2 * n] - c[2 * k]; val by = c[2 * n + 1] - c[2 * k + 1]
            val cosA = (ax * bx + ay * by) / (hypot(ax, ay) * hypot(bx, by)).coerceAtLeast(1e-3f)
            if (abs(cosA) > 0.82f) return false
        }
        return true
    }

    /** 0..1: edge support along the sides, contrast across them, shape and size. 0 = rejected. */
    private fun scoreQuad(wk: Work, c: FloatArray): Float {
        val w = wk.w; val h = wk.h
        if (!shapeOk(wk, c)) return 0f
        val area = polyArea(c) / (w.toFloat() * h)
        val cx = (c[0] + c[2] + c[4] + c[6]) / 4f; val cy = (c[1] + c[3] + c[5] + c[7]) / 4f
        var covSum = 0f; var lenSum = 0f; var conSum = 0f; var conN = 0; var worstReal = 1f
        var realSides = 0
        val cosTol = cos(Math.toRadians(28.0)).toFloat()
        for (k in 0..3) {
            val j = (k + 1) % 4
            val x0 = c[2 * k]; val y0 = c[2 * k + 1]; val x1 = c[2 * j]; val y1 = c[2 * j + 1]
            val len = hypot(x1 - x0, y1 - y0)
            if (len < 8f) return 0f
            val tx = (x1 - x0) / len; val ty = (y1 - y0) / len
            var nx = -ty; var ny = tx
            // Normal pointing into the shape.
            if ((cx - x0) * nx + (cy - y0) * ny < 0) { nx = -nx; ny = -ny }
            val onBorder = (abs(x0) < 2f && abs(x1) < 2f) || (abs(x0 - (w - 1)) < 2f && abs(x1 - (w - 1)) < 2f) ||
                (abs(y0) < 2f && abs(y1) < 2f) || (abs(y0 - (h - 1)) < 2f && abs(y1 - (h - 1)) < 2f)
            if (onBorder) { covSum += 0.45f * len; lenSum += len; continue }
            val n = (len / 3f).toInt().coerceIn(8, 90)
            var inside = 0; var sup = 0
            for (s in 0 until n) {
                val t = 0.06f + 0.88f * s / (n - 1)
                val px = x0 + (x1 - x0) * t; val py = y0 + (y1 - y0) * t
                if (px < 2 || py < 2 || px > w - 3 || py > h - 3) continue
                inside++
                var ok = false
                for (o in -1..1) {
                    val qx = px + nx * o; val qy = py + ny * o
                    val i = qy.toInt() * w + qx.toInt()
                    val m = wk.mag[i]
                    if (m < wk.edgeT * 0.8f) continue
                    if (abs((wk.gx[i] * nx + wk.gy[i] * ny) / m) >= cosTol) { ok = true; break }
                }
                if (ok) sup++
                val ix = px + nx * 3; val iy = py + ny * 3; val ox = px - nx * 3; val oy = py - ny * 3
                if (ox >= 0 && oy >= 0 && ox < w && oy < h && ix >= 0 && iy >= 0 && ix < w && iy < h) {
                    val dy = sample(wk.y, w, h, ix, iy) - sample(wk.y, w, h, ox, oy)
                    val db = (sample(wk.cb, w, h, ix, iy) - sample(wk.cb, w, h, ox, oy)) * 1.6f
                    val dr = (sample(wk.cr, w, h, ix, iy) - sample(wk.cr, w, h, ox, oy)) * 1.6f
                    conSum += sqrt(dy * dy + db * db + dr * dr); conN++
                }
            }
            val cov = if (inside < n * 0.35f) 0.35f else sup.toFloat() / inside
            if (inside >= n * 0.35f) { realSides++; worstReal = min(worstReal, cov) }
            covSum += cov * len; lenSum += len
        }
        if (realSides < 2 || worstReal < 0.3f) return 0f
        val cov = covSum / lenSum
        val con = if (conN == 0) 0f else min(1f, conSum / conN / 25f)
        val region = regionContrast(wk, c)
        return (0.5f * cov + 0.15f * con + 0.15f * sqrt(min(1f, area)) + 0.2f * region).coerceIn(0f, 1f)
    }

    /**
     * 0..1: how different the inside is from a band just outside (typical colours, so text on
     * a page does not count). A rectangle of text lines inside a page has page on both sides.
     */
    private fun regionContrast(wk: Work, c: FloatArray): Float {
        val w = wk.w; val h = wk.h
        val inY = ArrayList<Float>(); val inB = ArrayList<Float>(); val inR = ArrayList<Float>()
        if (inY.size < 20) return 0.5f
        fun med(l: ArrayList<Float>): Float { l.sort(); return l[l.size / 2] }
        val my = med(inY); val mb = med(inB); val mr = med(inR)
        val cx = (c[0] + c[2] + c[4] + c[6]) / 4f; val cy = (c[1] + c[3] + c[5] + c[7]) / 4f
        val band = 0.04f * min(w, h) + 3f
        // Each side separately: a side with the same colour on both sides is not an outline.
        val perSide = ArrayList<Float>()
        for (k in 0..3) {
            val j = (k + 1) % 4
            val x0 = c[2 * k]; val y0 = c[2 * k + 1]; val x1 = c[2 * j]; val y1 = c[2 * j + 1]
            val len = hypot(x1 - x0, y1 - y0).coerceAtLeast(1f)
            var nx = -(y1 - y0) / len; var ny = (x1 - x0) / len
            if ((cx - x0) * nx + (cy - y0) * ny > 0) { nx = -nx; ny = -ny } // outward
            val oy = ArrayList<Float>(); val ob = ArrayList<Float>(); val or = ArrayList<Float>()
            for (s in 1 until 24) {
                val t = s / 24f
                for (d in floatArrayOf(band * 0.4f, band)) {
                    val x = x0 + (x1 - x0) * t + nx * d; val y = y0 + (y1 - y0) * t + ny * d
                    if (x < 0 || y < 0 || x >= w || y >= h) continue
                    oy.add(sample(wk.y, w, h, x, y)); ob.add(sample(wk.cb, w, h, x, y)); or.add(sample(wk.cr, w, h, x, y))
                }
            }
            if (oy.size < 12) continue // outside the frame
            val dy = my - med(oy); val db = (mb - med(ob)) * 1.6f; val dr = (mr - med(or)) * 1.6f
            perSide.add(min(1f, sqrt(dy * dy + db * db + dr * dr) / 25f))
        }
        if (perSide.isEmpty()) return 0.5f
        return 0.5f * perSide.min() + 0.5f * perSide.average().toFloat()
    }

    // ---------------------------------------------------------------- refinement

    /** Re-fits each side on the full image: strongest colour step along its normal, then a robust line fit. */
    private fun refine(px: IntArray, w: Int, h: Int, c: FloatArray, f: Int): FloatArray {
        val radius = 1.5f * f + 2f
        val cx = (c[0] + c[2] + c[4] + c[6]) / 4f; val cy = (c[1] + c[3] + c[5] + c[7]) / 4f
        fun colour(x: Float, y: Float, out: FloatArray) {
            val xf = x.coerceIn(0f, w - 1f); val yf = y.coerceIn(0f, h - 1f)
            val x0 = xf.toInt(); val y0 = yf.toInt(); val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
            val ax = xf - x0; val ay = yf - y0
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            for ((p, wt) in arrayOf(px[y0 * w + x0] to (1 - ax) * (1 - ay), px[y0 * w + x1] to ax * (1 - ay), px[y1 * w + x0] to (1 - ax) * ay, px[y1 * w + x1] to ax * ay)) {
                out[0] += ((p shr 16) and 0xFF) * wt; out[1] += ((p shr 8) and 0xFF) * wt; out[2] += (p and 0xFF) * wt
            }
        }
        val lines = arrayOfNulls<DoubleArray>(4) // nx, ny, rho per side, or null = keep
        val a = FloatArray(3); val b = FloatArray(3)
        for (k in 0..3) {
            val j = (k + 1) % 4
            val x0 = c[2 * k]; val y0 = c[2 * k + 1]; val x1 = c[2 * j]; val y1 = c[2 * j + 1]
            val len = hypot(x1 - x0, y1 - y0)
            if (len < 10f) continue
            val tx = (x1 - x0) / len; val ty = (y1 - y0) / len
            var nx = -ty; var ny = tx
            if ((cx - x0) * nx + (cy - y0) * ny < 0) { nx = -nx; ny = -ny }
            val ptsX = ArrayList<Double>(); val ptsY = ArrayList<Double>()
            val samples = 48
            for (s in 0 until samples) {
                val t = 0.08f + 0.84f * s / (samples - 1)
                val bx = x0 + (x1 - x0) * t; val by = y0 + (y1 - y0) * t
                if (bx < 1 || by < 1 || bx > w - 2 || by > h - 2) continue
                val steps = (2 * radius / 0.5f).toInt()
                val prof = FloatArray(steps + 1)
                for (q in 0..steps) {
                    val off = -radius + q * 0.5f
                    var g = 0f
                    for (tt in -1..1) {
                        val sx = bx + nx * off + tx * tt; val sy = by + ny * off + ty * tt
                        colour(sx + nx * 0.75f, sy + ny * 0.75f, a)
                        colour(sx - nx * 0.75f, sy - ny * 0.75f, b)
                        val dr = a[0] - b[0]; val dg = a[1] - b[1]; val db = a[2] - b[2]
                        g += sqrt(dr * dr + dg * dg + db * db)
                    }
                    prof[q] = g / 3f
                }
                var bi = 0
                for (q in 1..steps) if (prof[q] > prof[bi]) bi = q
                if (prof[bi] < 12f) continue
                var off = -radius + bi * 0.5f
                if (bi in 1 until steps) {
                    val l = prof[bi - 1]; val m = prof[bi]; val r = prof[bi + 1]
                    val den = l - 2 * m + r
                    if (den < 0) off += (0.5f * (l - r) / den) * 0.5f
                }
                ptsX.add((bx + nx * off).toDouble()); ptsY.add((by + ny * off).toDouble())
            }
            lines[k] = fitLine(ptsX, ptsY)
        }
        val out = c.copyOf()
        for (k in 0..3) {
            val prev = (k + 3) % 4
            val la = lines[prev]; val lb = lines[k]
            if (la == null || lb == null) continue
            val det = la[0] * lb[1] - la[1] * lb[0]
            if (abs(det) < 1e-6) continue
            val x = ((la[2] * lb[1] - la[1] * lb[2]) / det).toFloat()
            val y = ((la[0] * lb[2] - la[2] * lb[0]) / det).toFloat()
            if (hypot(x - c[2 * k], y - c[2 * k + 1]) <= 2 * radius + f) { out[2 * k] = x; out[2 * k + 1] = y }
        }
        return out
    }

    /** Total-least-squares line through the points, twice dropping outliers: (nx, ny, rho). */
    private fun fitLine(xs: List<Double>, ys: List<Double>): DoubleArray? {
        var keep = xs.indices.toList()
        var res: DoubleArray? = null
        repeat(3) {
            if (keep.size < 10) return res
            val mx = keep.sumOf { xs[it] } / keep.size; val my = keep.sumOf { ys[it] } / keep.size
            var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            for (i in keep) { val dx = xs[i] - mx; val dy = ys[i] - my; sxx += dx * dx; syy += dy * dy; sxy += dx * dy }
            // Normal = eigenvector of the smaller eigenvalue.
            val ang = 0.5 * atan2(2 * sxy, sxx - syy) // direction of the line
            val nx = -sin(ang); val ny = cos(ang)
            val rho = nx * mx + ny * my
            res = doubleArrayOf(nx, ny, rho)
            val resid = keep.map { abs(nx * xs[it] + ny * ys[it] - rho) }
            val sorted = resid.sorted()
            val lim = max(1.0, sorted[sorted.size / 2] * 2.5)
            keep = keep.filterIndexed { idx, _ -> resid[idx] <= lim }
        }
        return res
    }

    // ---------------------------------------------------------------- helpers

    private fun maxCornerDistance(a: FloatArray, b: FloatArray): Float {
        // Compare as sets of corners (orders may differ).
        var worst = 0f
        for (k in 0..3) {
            var best = Float.MAX_VALUE
            for (j in 0..3) best = min(best, hypot(a[2 * k] - b[2 * j], a[2 * k + 1] - b[2 * j + 1]))
            worst = max(worst, best)
        }
        return worst
    }

    /**
     * Corners may lie outside the photo (a page whose corner is cut off), up to half its size;
     * corners within [snap] of an edge go onto it.
     */
    private fun clampToImage(c: FloatArray, w: Int, h: Int, snap: Float) = FloatArray(8) { k ->
        val lim = if (k % 2 == 0) w.toFloat() else h.toFloat()
        val v = c[k].coerceIn(-0.5f * lim, 1.5f * lim)
        if (abs(v) < snap) 0f else if (abs(v - lim) < snap) lim else v
    }

    /** TL, TR, BR, BL: clockwise on screen, starting at the corner nearest the top-left. */
    internal fun order(c: FloatArray): FloatArray {
        val cx = (c[0] + c[2] + c[4] + c[6]) / 4f; val cy = (c[1] + c[3] + c[5] + c[7]) / 4f
        val idx = (0..3).sortedBy { atan2((c[2 * it + 1] - cy).toDouble(), (c[2 * it] - cx).toDouble()) }
        // atan2 with y down sorts clockwise on screen; start at the smallest x + y.
        val start = idx.indices.minByOrNull { c[2 * idx[it]] + c[2 * idx[it] + 1] } ?: 0
        return FloatArray(8) { k -> val i = idx[(start + k / 2) % 4]; c[2 * i + k % 2] }
    }
}
