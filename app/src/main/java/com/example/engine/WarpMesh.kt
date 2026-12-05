package com.example.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Photoshop-style Warp: a bicubic Bézier patch with 4 × 4 control points over the layer. Points are
 * in units of the layer's width and height (0..1 is the layer; warped points may go outside).
 * [pts] holds x, y for row 0 (top) left to right, then row 1, … (32 floats).
 */
class WarpMesh(val pts: FloatArray = identity()) {

    enum class Style { ARC, ARC_LOWER, ARC_UPPER, ARCH, BULGE, SHELL_LOWER, SHELL_UPPER, FLAG, WAVE, RISE, FISHEYE, INFLATE, SQUEEZE, TWIST }

    fun copy() = WarpMesh(pts.copyOf())

    val isIdentity: Boolean get() = pts.indices.all { kotlin.math.abs(pts[it] - IDENTITY[it]) < 1e-4f }

    fun x(i: Int, j: Int) = pts[(j * 4 + i) * 2]
    fun y(i: Int, j: Int) = pts[(j * 4 + i) * 2 + 1]
    fun set(i: Int, j: Int, x: Float, y: Float) { pts[(j * 4 + i) * 2] = x; pts[(j * 4 + i) * 2 + 1] = y }

    /** The warped position of (u, v) ∈ [0,1]² in layer units, into [out]. */
    fun eval(u: Float, v: Float, out: FloatArray) {
        val bu = bern(u); val bv = bern(v)
        var x = 0f; var y = 0f
        for (j in 0..3) for (i in 0..3) {
            val w = bu[i] * bv[j]
            x += w * x(i, j); y += w * y(i, j)
        }
        out[0] = x; out[1] = y
    }

    /** Bounds of the warped layer, in layer units. */
    fun bounds(steps: Int = 32): RectF {
        val o = FloatArray(2)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (k in 0..steps) {
            val s = k / steps.toFloat()
            for ((u, v) in listOf(s to 0f, s to 1f, 0f to s, 1f to s)) {
                eval(u, v, o); l = min(l, o[0]); t = min(t, o[1]); r = max(r, o[0]); b = max(b, o[1])
            }
        }
        return RectF(l, t, r, b)
    }

    companion object {
        private val IDENTITY = identity()

        fun identity(): FloatArray = FloatArray(32).also { a ->
            for (j in 0..3) for (i in 0..3) { a[(j * 4 + i) * 2] = i / 3f; a[(j * 4 + i) * 2 + 1] = j / 3f }
        }

        private fun bern(t: Float): FloatArray {
            val s = 1f - t
            return floatArrayOf(s * s * s, 3f * t * s * s, 3f * t * t * s, t * t * t)
        }

        /**
         * A preset as a patch: the shape [f] (u, v -> warped x, y) is sampled at u, v = 0, 1/3, 2/3, 1
         * and the control points solved so the patch passes exactly through those 16 points.
         * [aspect] is height / width of the layer, so round shapes stay round.
         */
        fun preset(style: Style, bend: Float, aspect: Float = 1f): WarpMesh {
            val b = bend.coerceIn(-1f, 1f)
            val f: (Float, Float) -> Pair<Float, Float> = { u, v ->
                val cx = 2f * u - 1f
                val arc = 1f - cx * cx
                when (style) {
                    Style.ARC -> u to v - b * 0.45f * arc
                    Style.ARC_LOWER -> u to v - b * 0.45f * arc * v
                    Style.ARC_UPPER -> u to v - b * 0.45f * arc * (1f - v)
                    Style.ARCH -> (u + b * 0.15f * cx * v) to v - b * 0.45f * arc
                    Style.BULGE -> u to v - b * 0.35f * arc * (1f - 2f * v)
                    Style.SHELL_LOWER -> u to v + b * 0.4f * arc * v
                    Style.SHELL_UPPER -> u to v - b * 0.4f * arc * (1f - v)
                    Style.FLAG -> u to v + b * 0.22f * sin(2f * PI.toFloat() * u)
                    Style.WAVE -> u to v + b * 0.2f * sin(2f * PI.toFloat() * u) * (1f - 2f * v)
                    Style.RISE -> u to v - b * 0.3f * sin(PI.toFloat() * (u - 0.5f))
                    Style.SQUEEZE -> (u - b * 0.25f * cx * (1f - (2f * v - 1f) * (2f * v - 1f))) to v
                    Style.FISHEYE, Style.INFLATE -> {
                        val dx = cx; val dy = (2f * v - 1f)
                        val r2 = (dx * dx + dy * dy) / 2f
                        val k = if (style == Style.FISHEYE) b * 0.35f * (1f - r2) else b * 0.25f * (1f - r2 * r2)
                        (u + dx * 0.5f * k) to (v + dy * 0.5f * k)
                    }
                    Style.TWIST -> {
                        val dx = u - 0.5f; val dy = (v - 0.5f) * aspect
                        val r = sqrt(dx * dx + dy * dy) / 0.7071f
                        val a = b * (PI.toFloat() / 2f) * (1f - r).coerceAtLeast(0f)
                        val ca = cos(a); val sa = sin(a)
                        (0.5f + dx * ca - dy * sa) to (0.5f + (dx * sa + dy * ca) / aspect)
                    }
                }
            }
            // Samples at the thirds and the Bézier basis there: P = B⁻¹ S B⁻ᵀ.
            val s = Array(4) { j -> Array(4) { i -> f(i / 3f, j / 3f) } }
            val m = WarpMesh()
            for (j in 0..3) for (i in 0..3) {
                var x = 0f; var y = 0f
                for (q in 0..3) for (p in 0..3) {
                    val w = BINV[i][p] * BINV[j][q]
                    x += w * s[q][p].first; y += w * s[q][p].second
                }
                m.set(i, j, x, y)
            }
            return m
        }

        /** Inverse of the cubic Bernstein basis sampled at t = 0, 1/3, 2/3, 1 (rows: control point, cols: sample). */
        private val BINV: Array<FloatArray> = run {
            val a = Array(4) { r -> bern(r / 3f).map { it.toDouble() }.toDoubleArray() } // a[sample][control]
            val inv = invert4(a) // inv[control][sample]
            Array(4) { c -> FloatArray(4) { sIdx -> inv[c][sIdx].toFloat() } }
        }

        private fun invert4(m: Array<DoubleArray>): Array<DoubleArray> {
            val n = 4
            val a = Array(n) { r -> DoubleArray(2 * n) { c -> if (c < n) m[r][c] else if (c - n == r) 1.0 else 0.0 } }
            for (col in 0 until n) {
                var piv = col
                for (r in col + 1 until n) if (kotlin.math.abs(a[r][col]) > kotlin.math.abs(a[piv][col])) piv = r
                val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
                val d = a[col][col]
                for (c in 0 until 2 * n) a[col][c] /= d
                for (r in 0 until n) if (r != col) {
                    val k = a[r][col]
                    for (c in 0 until 2 * n) a[r][c] -= k * a[col][c]
                }
            }
            return Array(n) { r -> DoubleArray(n) { c -> a[r][c + n] } }
        }

        /**
         * Renders [src] warped by [mesh]. The result covers the warped bounds (so a warp can grow
         * past the layer); [Result.left]/[Result.top] give where its top-left sits in [src] pixels.
         */
        fun render(src: Bitmap, mesh: WarpMesh, grid: Int = 48): Result {
            val w = src.width.toFloat(); val h = src.height.toFloat()
            val bb = mesh.bounds()
            val left = floor(bb.left * w); val top = floor(bb.top * h)
            val outW = max(1, ceil(bb.right * w - left).toInt())
            val outH = max(1, ceil(bb.bottom * h - top).toInt())
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val verts = FloatArray((grid + 1) * (grid + 1) * 2)
            val o = FloatArray(2)
            var k = 0
            for (j in 0..grid) for (i in 0..grid) {
                mesh.eval(i / grid.toFloat(), j / grid.toFloat(), o)
                verts[k++] = o[0] * w - left
                verts[k++] = o[1] * h - top
            }
            Canvas(out).drawBitmapMesh(src, grid, grid, verts, 0, null, 0, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            return Result(out, left, top)
        }
    }

    class Result(val bitmap: Bitmap, val left: Float, val top: Float)
}
