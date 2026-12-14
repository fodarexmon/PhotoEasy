package com.example.engine

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Built-in replacement skies (drawn procedurally at any size, so they never look soft). */
enum class SkyPreset { CLEAR, CLOUDS, SUNSET, GOLDEN, DUSK, NIGHT, OVERCAST, DRAMATIC }

/**
 * Sky replacement: finds the sky of a photo and draws new skies.
 *
 * The sky is found without a network: it is grown from the top of the photo through smooth
 * (untextured) pixels whose colour follows the sky's own gradient line by line, clouds and
 * birds enclosed by it are added, and the edge is refined with a guided filter on the photo's
 * lightness so tree tops and roof lines get soft, fitting edges.
 */
object SkyEngine {

    // ------------------------------------------------------------------ sky mask

    /**
     * Sky coverage 0..1 of [px] ([w]×[h] ARGB; best at ≤ 800 px), or null when the photo has
     * no sky to speak of.
     */
    fun skyMask(px: IntArray, w: Int, h: Int): FloatArray? {
        if (w < 8 || h < 8) return null
        val n = w * h
        val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n); val l = FloatArray(n)
        for (i in 0 until n) {
            val p = px[i]
            r[i] = ((p shr 16) and 255) / 255f; g[i] = ((p shr 8) and 255) / 255f; b[i] = (p and 255) / 255f
            l[i] = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
        }
        // Texture: local mean of the lightness gradient.
        val tex = FloatArray(n)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            tex[i] = abs(l[i + 1] - l[i - 1]) + abs(l[i + w] - l[i - w])
        }
        BackgroundOps.boxBlur(tex, w, h, 2)
        val texT = 0.03f
        fun smooth(i: Int) = tex[i] < texT
        fun dist(i: Int, mr: Float, mg: Float, mb: Float): Float {
            val dr = r[i] - mr; val dg = g[i] - mg; val db = b[i] - mb
            return sqrt(dr * dr + dg * dg + db * db)
        }
        // Seeds: smooth pixels of the top rows.
        val sky = BooleanArray(n)
        var seeds = 0
        val seedRows = max(1, h / 40)
        for (y in 0 until seedRows) for (x in 0 until w) {
            val i = y * w + x
            if (smooth(i) && l[i] > 0.12f) { sky[i] = true; seeds++ }
        }
        if (seeds < w * seedRows * 0.25f) return null
        // Grow line by line: colour close to the sky of the lines just above (the sky's own
        // gradient), and connected to sky above or beside.
        val band = max(3, h / 30)
        val rowR = FloatArray(h); val rowG = FloatArray(h); val rowB = FloatArray(h); val rowN = IntArray(h)
        fun rowStats(y: Int) {
            var sr = 0f; var sg = 0f; var sb = 0f; var c = 0
            for (x in 0 until w) { val i = y * w + x; if (sky[i]) { sr += r[i]; sg += g[i]; sb += b[i]; c++ } }
            rowN[y] = c
            if (c > 0) { rowR[y] = sr / c; rowG[y] = sg / c; rowB[y] = sb / c }
        }
        for (y in 0 until seedRows) rowStats(y)
        for (y in seedRows until h) {
            var mr = 0f; var mg = 0f; var mb = 0f; var wsum = 0f
            for (yy in max(0, y - band) until y) if (rowN[yy] > 0) {
                val wt = rowN[yy].toFloat()
                mr += rowR[yy] * wt; mg += rowG[yy] * wt; mb += rowB[yy] * wt; wsum += wt
            }
            if (wsum <= 0f) break
            mr /= wsum; mg /= wsum; mb /= wsum
            val cand = BooleanArray(w) { x -> val i = y * w + x; smooth(i) && dist(i, mr, mg, mb) < 0.16f }
            // Connected to sky above, then spread sideways along the row.
            for (x in 0 until w) {
                val i = y * w + x
                if (cand[x] && (sky[i - w] || (x > 0 && sky[i - w - 1]) || (x < w - 1 && sky[i - w + 1]))) sky[i] = true
            }
            for (x in 1 until w) if (!sky[y * w + x] && cand[x] && sky[y * w + x - 1]) sky[y * w + x] = true
            for (x in w - 2 downTo 0) if (!sky[y * w + x] && cand[x] && sky[y * w + x + 1]) sky[y * w + x] = true
            rowStats(y)
        }
        // The texture measure is blurred, so it also stops the sky a few pixels short of every
        // edge: let it reach the edge through pixels of the sky's colour.
        repeat(4) {
            val add = ArrayList<Int>()
            for (y in 1 until h - 1) {
                if (rowN[y] == 0 && rowN[y - 1] == 0) continue
                val ry = if (rowN[y] > 0) y else y - 1
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    if (sky[i]) continue
                    if (!(sky[i - 1] || sky[i + 1] || sky[i - w] || sky[i + w])) continue
                    if (dist(i, rowR[ry], rowG[ry], rowB[ry]) < 0.12f) add.add(i)
                }
            }
            for (i in add) sky[i] = true
        }
        val total = sky.count { it }
        if (total < n * 0.04f) return null
        fillEnclosed(sky, w, h, l, r, g, b)
        // Soft, fitting edge: guided filter of the hard mask with the photo's lightness as guide.
        val m = FloatArray(n) { if (sky[it]) 1f else 0f }
        val out = guided(l, m, w, h, max(2, min(w, h) / 120), 1e-3f)
        // Choke towards the land: edge pixels that are mostly old sky get fully covered, so no
        // light rim of the old sky is left around trees and roofs.
        for (i in 0 until n) {
            val t = ((out[i] - 0.1f) / 0.45f).coerceIn(0f, 1f)
            out[i] = t * t * (3f - 2f * t)
        }
        return out
    }

    /** Areas the sky surrounds (clouds, birds, a kite) become sky; ones touching the bottom stay. */
    private fun fillEnclosed(sky: BooleanArray, w: Int, h: Int, l: FloatArray, r: FloatArray, g: FloatArray, b: FloatArray) {
        val n = w * h
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        val comp = IntArray(n)
        for (s in 0 until n) {
            if (sky[s] || seen[s]) continue
            var sp = 0; var cn = 0
            var touchesBottom = false; var touchesSide = false
            var sumL = 0f; var sumS = 0f
            seen[s] = true; stack[sp++] = s
            while (sp > 0) {
                val i = stack[--sp]
                comp[cn++] = i
                val x = i % w; val y = i / w
                if (y == h - 1) touchesBottom = true
                if (x == 0 || x == w - 1) touchesSide = true
                sumL += l[i]
                sumS += max(r[i], max(g[i], b[i])) - min(r[i], min(g[i], b[i]))
                if (x > 0 && !sky[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1 }
                if (x < w - 1 && !sky[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1 }
                if (y > 0 && !sky[i - w] && !seen[i - w]) { seen[i - w] = true; stack[sp++] = i - w }
                if (y < h - 1 && !sky[i + w] && !seen[i + w]) { seen[i + w] = true; stack[sp++] = i + w }
            }
            if (touchesBottom) continue
            val meanL = sumL / cn; val meanS = sumS / cn
            // Enclosed by sky, or a bright, greyish cloud reaching the side of the frame.
            val cloudLike = meanL > 0.55f && meanS < 0.2f && cn < n * 0.25f
            if (!touchesSide || cloudLike) for (k in 0 until cn) sky[comp[k]] = true
        }
    }

    /** Guided filter (He et al.) of [p] with grey guide [i]. */
    internal fun guided(i: FloatArray, p: FloatArray, w: Int, h: Int, rad: Int, eps: Float): FloatArray {
        val n = w * h
        fun box(a: FloatArray): FloatArray { val c = a.copyOf(); BackgroundOps.boxBlur(c, w, h, rad); return c }
        val mI = box(i); val mP = box(p)
        val ii = box(FloatArray(n) { i[it] * i[it] }); val ip = box(FloatArray(n) { i[it] * p[it] })
        val a = FloatArray(n); val bb = FloatArray(n)
        for (k in 0 until n) {
            val varI = ii[k] - mI[k] * mI[k]
            val cov = ip[k] - mI[k] * mP[k]
            a[k] = cov / (varI + eps); bb[k] = mP[k] - a[k] * mI[k]
        }
        val ma = box(a); val mb = box(bb)
        return FloatArray(n) { ma[it] * i[it] + mb[it] }
    }

    /** Lowest row (fraction of the height) that is mostly sky in some column: where the horizon is. */
    fun horizon(mask: FloatArray, w: Int, h: Int): Float {
        val col = IntArray(w)
        for (x in 0 until w) {
            var y = 0
            while (y < h && mask[y * w + x] > 0.5f) y++
            col[x] = y
        }
        col.sort()
        return (col[(w * 0.75f).toInt().coerceIn(0, w - 1)] / h.toFloat()).coerceIn(0.1f, 1f)
    }

    // ------------------------------------------------------------------ skies

    private class Stop(val at: Float, val c: Int)

    private fun gradient(p: SkyPreset): List<Stop> = when (p) {
        SkyPreset.CLEAR -> listOf(Stop(0f, 0x1F5FBF), Stop(0.55f, 0x4A90E2), Stop(1f, 0xBFDDF5))
        SkyPreset.CLOUDS -> listOf(Stop(0f, 0x2D6CC4), Stop(0.6f, 0x5C9EE6), Stop(1f, 0xC9E2F5))
        SkyPreset.SUNSET -> listOf(Stop(0f, 0x2B2F77), Stop(0.4f, 0x8A3B8F), Stop(0.72f, 0xF2685A), Stop(1f, 0xFFC15E))
        SkyPreset.GOLDEN -> listOf(Stop(0f, 0x4F7BB8), Stop(0.55f, 0xE7B67A), Stop(1f, 0xFFD98A))
        SkyPreset.DUSK -> listOf(Stop(0f, 0x0E1A3F), Stop(0.5f, 0x3B3F86), Stop(0.85f, 0xB26A9A), Stop(1f, 0xF0A27A))
        SkyPreset.NIGHT -> listOf(Stop(0f, 0x02040C), Stop(0.7f, 0x0B1638), Stop(1f, 0x1E2F5C))
        SkyPreset.OVERCAST -> listOf(Stop(0f, 0x7D838C), Stop(1f, 0xC6CACF))
        SkyPreset.DRAMATIC -> listOf(Stop(0f, 0x1B2433), Stop(0.6f, 0x4A5A72), Stop(1f, 0xD9B48A))
    }

    private fun lerpColor(stops: List<Stop>, t: Float): FloatArray {
        val tt = t.coerceIn(0f, 1f)
        var k = 0
        while (k < stops.size - 2 && tt > stops[k + 1].at) k++
        val a = stops[k]; val b = stops[k + 1]
        val f = ((tt - a.at) / (b.at - a.at)).coerceIn(0f, 1f)
        fun ch(c: Int, s: Int) = ((c shr s) and 255) / 255f
        return floatArrayOf(
            ch(a.c, 16) + (ch(b.c, 16) - ch(a.c, 16)) * f,
            ch(a.c, 8) + (ch(b.c, 8) - ch(a.c, 8)) * f,
            ch(a.c, 0) + (ch(b.c, 0) - ch(a.c, 0)) * f
        )
    }

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var v = x * 374761393 + y * 668265263 + seed * 144269504
        v = (v xor (v ushr 13)) * 1274126177
        return ((v xor (v ushr 16)) and 0xFFFFFF) / 16777215f
    }

    private fun valueNoise(x: Float, y: Float, seed: Int): Float {
        val xi = floor(x).toInt(); val yi = floor(y).toInt()
        val fx = x - xi; val fy = y - yi
        val sx = fx * fx * (3 - 2 * fx); val sy = fy * fy * (3 - 2 * fy)
        val a = hash(xi, yi, seed); val b = hash(xi + 1, yi, seed)
        val c = hash(xi, yi + 1, seed); val d = hash(xi + 1, yi + 1, seed)
        return (a + (b - a) * sx) + ((c + (d - c) * sx) - (a + (b - a) * sx)) * sy
    }

    private fun fbm(x: Float, y: Float, seed: Int, octaves: Int): Float {
        var s = 0f; var amp = 0.5f; var f = 1f; var norm = 0f
        for (o in 0 until octaves) { s += valueNoise(x * f, y * f, seed + o * 31) * amp; norm += amp; amp *= 0.5f; f *= 2.03f }
        return s / norm
    }

    /**
     * [preset] drawn at [w]×[h]; [horizon] (fraction of the height) is where the sky meets the
     * land: the gradient reaches its lightest colour there and clouds get flatter towards it.
     */
    fun render(preset: SkyPreset, w: Int, h: Int, horizon: Float = 0.6f, seed: Int = 7): IntArray {
        val stops = gradient(preset)
        val hz = horizon.coerceIn(0.15f, 1f) * h
        val scale = 4f / max(w, h)
        val clouds = when (preset) {
            SkyPreset.CLOUDS -> 0.6f; SkyPreset.SUNSET -> 0.35f; SkyPreset.GOLDEN -> 0.3f
            SkyPreset.OVERCAST -> 0.95f; SkyPreset.DRAMATIC -> 0.8f; SkyPreset.DUSK -> 0.2f
            else -> 0f
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val t = (y / hz).coerceIn(0f, 1f)
            val base = lerpColor(stops, t)
            for (x in 0 until w) {
                var r = base[0]; var g = base[1]; var b = base[2]
                if (clouds > 0f) {
                    // Perspective: clouds flatten and shrink towards the horizon.
                    val persp = 1f + 2.5f * t * t
                    val nx = x * scale * 1.0f; val ny = y * scale * 2.2f * persp
                    val v = fbm(nx, ny, seed, 6)
                    val cover = ((v - (1f - clouds * 0.75f)) / 0.18f).coerceIn(0f, 1f)
                    if (cover > 0f) {
                        // Lit from the horizon: undersides darker, edges catching light.
                        val shade = 0.55f + 0.45f * fbm(nx + 3.7f, ny + 1.3f, seed + 9, 4)
                        val lit = when (preset) {
                            SkyPreset.SUNSET -> floatArrayOf(1f, 0.72f, 0.55f)
                            SkyPreset.GOLDEN -> floatArrayOf(1f, 0.9f, 0.72f)
                            SkyPreset.DUSK -> floatArrayOf(0.85f, 0.6f, 0.75f)
                            SkyPreset.DRAMATIC -> floatArrayOf(0.75f, 0.76f, 0.8f)
                            SkyPreset.OVERCAST -> floatArrayOf(0.88f, 0.89f, 0.9f)
                            else -> floatArrayOf(1f, 1f, 1f)
                        }
                        val dark = if (preset == SkyPreset.DRAMATIC) 0.35f else 0.75f
                        val k = shade * (dark + (1f - dark) * (1f - cover * 0.5f))
                        val a = cover.pow(0.8f)
                        r += (lit[0] * k - r) * a; g += (lit[1] * k - g) * a; b += (lit[2] * k - b) * a
                    }
                }
                if (preset == SkyPreset.NIGHT && y < hz) {
                    val sv = hash(x, y, seed + 101)
                    if (sv > 0.9985f) { val s = (sv - 0.9985f) / 0.0015f; r += s; g += s; b += s * 0.95f }
                }
                // Dithered: smooth sky gradients without banding.
                val d = (hash(x, y, seed + 55) - hash(x + 7, y + 3, seed + 56)) * 0.5f
                out[y * w + x] = (0xFF shl 24) or ((r * 255f + 0.5f + d).toInt().coerceIn(0, 255) shl 16) or
                    ((g * 255f + 0.5f + d).toInt().coerceIn(0, 255) shl 8) or (b * 255f + 0.5f + d).toInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /** Average colour of the lowest part of the sky (what lights the land), opaque ARGB. */
    fun horizonColor(sky: IntArray, w: Int, h: Int, horizon: Float): Int {
        val y1 = (horizon.coerceIn(0.1f, 1f) * h).toInt().coerceIn(1, h)
        val y0 = max(0, (y1 * 0.6f).toInt())
        var sr = 0L; var sg = 0L; var sb = 0L; var c = 0L
        for (y in y0 until y1) for (x in 0 until w step 2) {
            val p = sky[y * w + x]; sr += (p shr 16) and 255; sg += (p shr 8) and 255; sb += p and 255; c++
        }
        if (c == 0L) return 0xFF808080.toInt()
        return (0xFF shl 24) or ((sr / c).toInt() shl 16) or ((sg / c).toInt() shl 8) or (sb / c).toInt()
    }

    /** Hard 0..255 bytes of a 0..1 mask, for selections and masks. */
    fun toBytes(m: FloatArray): ByteArray = ByteArray(m.size) { (m[it] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte() }

    /** Soft-edge contraction: lowers the mask near edges by [amount] (0..1) — pulls the sky in. */
    fun shiftEdge(m: FloatArray, amount: Float) {
        if (amount == 0f) return
        val k = 1f + abs(amount) * 2f
        for (i in m.indices) {
            val v = m[i]
            m[i] = if (amount > 0) v.pow(k) else 1f - (1f - v).pow(k)
        }
    }
}
