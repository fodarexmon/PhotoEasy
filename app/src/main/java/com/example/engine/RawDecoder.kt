package com.example.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Development settings of a RAW (DNG) photo.
 *
 * @param exposure EV added to the camera's baseline exposure (-4..4).
 * @param temperature, tint -100..100: white balance relative to the camera's "as shot".
 * @param highlights 0..100: recovers blown highlights (softer roll-off, colour kept).
 * @param shadows 0..100: lifts the shadows.
 * @param contrast, saturation -100..100.
 * @param halfSize develop at half resolution (each 2×2 sensor block → one pixel; fast, no
 *   demosaic artefacts).
 */
data class RawDevelopOptions(
    val exposure: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val highlights: Float = 40f,
    val shadows: Float = 10f,
    val contrast: Float = 25f,
    val saturation: Float = 10f,
    val halfSize: Boolean = false
)

/**
 * A decoded DNG: linear sensor data (0..65535 = black..white level, 16 bits to keep memory at
 * 2 bytes per sample) and its colour info. [width]×[height] is the cropped image, starting at
 * ([x0], [y0]) of the stored [stride]-wide data.
 */
class RawImage(
    val width: Int,
    val height: Int,
    /** CFA: one value per pixel; linear raw: [spp] values per pixel (camera RGB). */
    val data: CharArray,
    val stride: Int,
    val x0: Int,
    val y0: Int,
    val spp: Int,
    val cfa: IntArray?,          // 2×2 pattern, 0 = R, 1 = G, 2 = B (null for linear raw)
    val cfaW: Int,
    val cfaH: Int,
    val neutral: FloatArray,     // camera-space neutral (as shot)
    val colorMatrix: FloatArray?, // XYZ → camera, 3×3 row major
    val baselineExposure: Float,
    val orientation: Int
)

/**
 * Reads DNG files as phones write them (Pixel, Samsung, Xiaomi, OnePlus, iPhone ProRAW is
 * linear DNG): TIFF structure, uncompressed or lossless-JPEG data in strips or tiles, Bayer or
 * linear raw, linearisation table, black / white levels, active area and crop, gain maps (lens
 * shading) and the colour matrices. Development: white balance, camera → sRGB colour, exposure,
 * highlight recovery, a filmic tone curve, and dithering to 8 bits (no banding in skies).
 */
object RawDecoder {

    // ------------------------------------------------------------------ TIFF

    private class Entry(val tag: Int, val type: Int, val count: Int, val valueOffset: Int)

    private class Tiff(val b: ByteArray) {
        val le = b[0] == 'I'.code.toByte()
        fun u8(o: Int) = b[o].toInt() and 255
        fun u16(o: Int) = if (le) u8(o) or (u8(o + 1) shl 8) else (u8(o) shl 8) or u8(o + 1)
        fun u32(o: Int): Long = if (le) (u16(o).toLong() or (u16(o + 2).toLong() shl 16)) else ((u16(o).toLong() shl 16) or u16(o + 2).toLong())
        fun s32(o: Int): Int = u32(o).toInt()

        fun typeSize(t: Int) = when (t) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 4, 9, 11 -> 4; 5, 10, 12 -> 8; else -> 1 }

        fun ifd(off: Int): Pair<Map<Int, Entry>, Int> {
            val n = u16(off)
            val m = HashMap<Int, Entry>()
            for (i in 0 until n) {
                val e = off + 2 + i * 12
                val tag = u16(e); val type = u16(e + 2); val count = s32(e + 4)
                val size = typeSize(type) * count
                val vo = if (size <= 4) e + 8 else s32(e + 8)
                m[tag] = Entry(tag, type, count, vo)
            }
            return m to s32(off + 2 + n * 12)
        }

        fun values(e: Entry): DoubleArray {
            val ts = typeSize(e.type)
            return DoubleArray(e.count) { i ->
                val o = e.valueOffset + i * ts
                when (e.type) {
                    1, 7 -> u8(o).toDouble()
                    6 -> b[o].toDouble()
                    3 -> u16(o).toDouble()
                    8 -> u16(o).toShort().toDouble()
                    4 -> u32(o).toDouble()
                    9 -> s32(o).toDouble()
                    5 -> { val d = u32(o + 4); if (d == 0L) 0.0 else u32(o).toDouble() / d }
                    10 -> { val d = s32(o + 4); if (d == 0) 0.0 else s32(o).toDouble() / d }
                    11 -> java.lang.Float.intBitsToFloat(s32(o)).toDouble()
                    12 -> java.lang.Double.longBitsToDouble((u32(if (le) o + 4 else o) shl 32) or u32(if (le) o else o + 4))
                    else -> u8(o).toDouble()
                }
            }
        }
    }

    /** True for a DNG (a TIFF with a DNGVersion tag). */
    fun isDng(head: ByteArray): Boolean {
        if (head.size < 16) return false
        val ii = head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte()
        val mm = head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte()
        if (!ii && !mm) return false
        return try {
            val t = Tiff(head)
            if (t.u16(2) != 42) return false
            val off = t.s32(4)
            if (off <= 0 || off + 2 > head.size) return false
            val n = t.u16(off)
            (0 until n).any { i -> val e = off + 2 + i * 12; e + 2 <= head.size && t.u16(e) == 50706 }
        } catch (_: Throwable) { false }
    }

    /** Decodes a DNG file's raw data; throws on anything unsupported (lossy DNG, broken file). */
    fun decode(bytes: ByteArray): RawImage {
        val t = Tiff(bytes)
        require(t.u16(2) == 42) { "Not a TIFF" }
        val ifds = ArrayList<Map<Int, Entry>>()
        val seen = HashSet<Int>()
        fun walk(off: Int, depth: Int) {
            var o = off
            while (o > 0 && o < bytes.size - 2 && seen.add(o) && depth < 4) {
                val (m, next) = t.ifd(o)
                ifds.add(m)
                m[330]?.let { sub -> t.values(sub).forEach { walk(it.toInt(), depth + 1) } }
                o = next
            }
        }
        walk(t.s32(4), 0)
        val ifd0 = ifds.first()
        fun num(m: Map<Int, Entry>, tag: Int, def: Double): Double = m[tag]?.let { t.values(it).firstOrNull() } ?: def
        val raw = ifds.filter { num(it, 254, 1.0) == 0.0 && (num(it, 262, 0.0) == 32803.0 || num(it, 262, 0.0) == 34892.0) }
            .maxByOrNull { num(it, 256, 0.0) * num(it, 257, 0.0) } ?: throw IllegalArgumentException("No raw image")
        val linear = num(raw, 262, 0.0) == 34892.0
        val w = num(raw, 256, 0.0).toInt(); val h = num(raw, 257, 0.0).toInt()
        val spp = num(raw, 277, 1.0).toInt()
        val bps = num(raw, 258, 16.0).toInt()
        val comp = num(raw, 259, 1.0).toInt()
        require(comp == 1 || comp == 7) { "Unsupported DNG compression $comp" }
        require(w in 1..20000 && h in 1..20000 && spp in 1..4) { "Bad size" }
        // Linearisation, black and white levels: applied while the tiles are copied in.
        val lin = raw[50712]?.let { e -> t.values(e).map { it.toFloat() }.toFloatArray() }
        val bRep = raw[50713]?.let { t.values(it).map { v -> v.toInt() } } ?: listOf(1, 1)
        val black = raw[50714]?.let { t.values(it) } ?: doubleArrayOf(0.0)
        val white = raw[50717]?.let { t.values(it) } ?: doubleArrayOf(((1 shl bps) - 1).toDouble())
        val rH = bRep.getOrElse(0) { 1 }.coerceAtLeast(1); val rW = bRep.getOrElse(1) { 1 }.coerceAtLeast(1)
        val blackF = FloatArray(rH * rW * spp) { bi -> black.getOrElse(bi) { black.getOrElse(bi % spp) { black[0] } }.toFloat() }
        val whiteF = FloatArray(spp) { c -> white.getOrElse(c) { white[0] }.toFloat() }
        val data = CharArray(w * h * spp)
        val tileW: Int; val tileH: Int; val offsets: DoubleArray; val counts: DoubleArray
        if (raw[324] != null) {
            tileW = num(raw, 322, w.toDouble()).toInt(); tileH = num(raw, 323, h.toDouble()).toInt()
            offsets = t.values(raw[324]!!); counts = t.values(raw[325]!!)
        } else {
            tileW = w; tileH = num(raw, 278, h.toDouble()).toInt().coerceIn(1, h)
            offsets = t.values(raw[273] ?: throw IllegalArgumentException("No data")); counts = t.values(raw[279]!!)
        }
        val across = (w + tileW - 1) / tileW
        for (k in offsets.indices) {
            val tx = (k % across) * tileW; val ty = (k / across) * tileH
            val off = offsets[k].toInt(); val len = counts.getOrElse(k) { 0.0 }.toInt()
            // A lossless-JPEG frame's samples, row by row, fill the tile in order.
            val tile: IntArray = if (comp == 7) Ljpeg92.decode(bytes, off, len).values
                else unpack(bytes, off, tileW * spp, tileH, bps, t.le)
            val rowLen = tileW * spp
            for (y in 0 until tileH) {
                val yy = ty + y
                if (yy >= h) break
                for (x in 0 until tileW) {
                    val xx = tx + x
                    if (xx >= w) break
                    for (c in 0 until spp) {
                        val si = y * rowLen + x * spp + c
                        if (si >= tile.size) continue
                        var v = tile[si].toFloat()
                        if (lin != null && lin.isNotEmpty()) v = lin[tile[si].coerceIn(0, lin.size - 1)]
                        val bl = blackF[((yy % rH) * rW + (xx % rW)) * spp + c]
                        val n = ((v - bl) / (whiteF[c] - bl).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        data[(yy * w + xx) * spp + c] = (n * 65535f + 0.5f).toInt().toChar()
                    }
                }
            }
        }
        // Lens shading gain maps (OpcodeList2), applied before cropping, on the whole image.
        raw[51009]?.let { e -> applyGainMaps(bytes, e.valueOffset, e.count, data, w, h, spp) }
        // Active area, then the default crop.
        val aa = raw[50829]?.let { t.values(it).map { v -> v.toInt() } } // top, left, bottom, right
        var cx = 0; var cy = 0; var cw = w; var ch = h
        if (aa != null && aa.size == 4) { cy = aa[0]; cx = aa[1]; ch = aa[2] - aa[0]; cw = aa[3] - aa[1] }
        raw[50719]?.let { o -> val v = t.values(o); cx += v[0].toInt(); cy += v.getOrElse(1) { 0.0 }.toInt() }
        raw[50720]?.let { s -> val v = t.values(s); cw = min(cw, v[0].toInt()); ch = min(ch, v.getOrElse(1) { ch.toDouble() }.toInt()) }
        // Keep the Bayer phase: crop on even pixels.
        if (!linear) { cx = cx and 1.inv(); cy = cy and 1.inv(); cw = cw and 1.inv(); ch = ch and 1.inv() }
        cx = cx.coerceIn(0, w - 1); cy = cy.coerceIn(0, h - 1); cw = cw.coerceIn(1, w - cx); ch = ch.coerceIn(1, h - cy)
        var cfa: IntArray? = null
        if (!linear) {
            val dim = raw[33421]?.let { t.values(it).map { v -> v.toInt() } } ?: listOf(2, 2)
            require(dim.size == 2 && dim[0] == 2 && dim[1] == 2) { "Unsupported CFA layout" }
            val pat = raw[33422]?.let { t.values(it).map { v -> v.toInt() } } ?: listOf(0, 1, 1, 2)
            // Shift the pattern by the crop offset.
            cfa = IntArray(4) { k -> val yy = (k / 2 + cy) % 2; val xx = (k % 2 + cx) % 2; pat[yy * 2 + xx] }
        }
        val neutral = ifd0[50728]?.let { t.values(it).map { v -> v.toFloat() }.toFloatArray() }
            ?: raw[50728]?.let { t.values(it).map { v -> v.toFloat() }.toFloatArray() } ?: floatArrayOf(1f, 1f, 1f)
        fun mat(tag: Int) = (ifd0[tag] ?: raw[tag])?.let { t.values(it).map { v -> v.toFloat() }.toFloatArray() }?.takeIf { it.size >= 9 }
        // Prefer the matrix calibrated under D65 daylight (illuminant 21), the usual second one.
        val ill2 = num(ifd0, 50779, num(raw, 50779, 0.0))
        val cm = (if (ill2 == 21.0) mat(50722) else null) ?: mat(50721) ?: mat(50722)
        return RawImage(
            cw, ch, data, w, cx, cy, spp, cfa, 2, 2, neutral, cm,
            num(ifd0, 50730, num(raw, 50730, 0.0)).toFloat(),
            num(ifd0, 274, 1.0).toInt()
        )
    }

    /** Packed big-/little-endian bit samples (8..16 bits) of [rows] rows of [rowSamples]. */
    private fun unpack(b: ByteArray, off: Int, rowSamples: Int, rows: Int, bps: Int, le: Boolean): IntArray {
        val out = IntArray(rowSamples * rows)
        if (bps == 16) {
            for (i in out.indices) {
                val o = off + i * 2
                if (o + 1 >= b.size) break
                val lo = b[o].toInt() and 255; val hi = b[o + 1].toInt() and 255
                out[i] = if (le) lo or (hi shl 8) else (lo shl 8) or hi
            }
            return out
        }
        if (bps == 8) { for (i in out.indices) if (off + i < b.size) out[i] = b[off + i].toInt() and 255; return out }
        // Packed rows (10 / 12 / 14 bits): MSB-first bit stream, rows padded to whole bytes.
        val rowBytes = (rowSamples * bps + 7) / 8
        for (y in 0 until rows) {
            var bitPos = 0L
            val base = off + y * rowBytes
            for (x in 0 until rowSamples) {
                var v = 0
                for (k in 0 until bps) {
                    val byteI = base + ((bitPos + k) ushr 3).toInt()
                    if (byteI >= b.size) break
                    val bit = (b[byteI].toInt() shr (7 - ((bitPos + k) and 7).toInt())) and 1
                    v = (v shl 1) or bit
                }
                bitPos += bps
                out[y * rowSamples + x] = v
            }
        }
        return out
    }

    /** OpcodeList2 GainMap (opcode 9): multiplies areas of the raw image by a smooth gain grid. */
    private fun applyGainMaps(b: ByteArray, off: Int, len: Int, data: CharArray, w: Int, h: Int, spp: Int) {
        // Opcode lists are always big-endian.
        fun u32(o: Int): Long = ((b[o].toLong() and 255) shl 24) or ((b[o + 1].toLong() and 255) shl 16) or ((b[o + 2].toLong() and 255) shl 8) or (b[o + 3].toLong() and 255)
        fun f64(o: Int): Double = java.lang.Double.longBitsToDouble((u32(o) shl 32) or u32(o + 4))
        fun f32(o: Int): Float = java.lang.Float.intBitsToFloat(u32(o).toInt())
        if (len < 4 || off + len > b.size) return
        val n = u32(off).toInt()
        var p = off + 4
        repeat(n) {
            if (p + 16 > off + len) return
            val id = u32(p).toInt(); val size = u32(p + 12).toInt()
            val body = p + 16
            if (id == 9 && size >= 76) {
                val top = u32(body).toInt(); val left = u32(body + 4).toInt(); val bottom = u32(body + 8).toInt(); val right = u32(body + 12).toInt()
                val plane = u32(body + 16).toInt(); val planes = u32(body + 20).toInt()
                val rowPitch = u32(body + 24).toInt().coerceAtLeast(1); val colPitch = u32(body + 28).toInt().coerceAtLeast(1)
                val mapV = u32(body + 32).toInt(); val mapH = u32(body + 36).toInt()
                val spV = f64(body + 40); val spH = f64(body + 48); val orV = f64(body + 56); val orH = f64(body + 64)
                val mapPlanes = u32(body + 72).toInt().coerceAtLeast(1)
                val gains = body + 76
                if (mapV >= 1 && mapH >= 1 && gains + mapV * mapH * mapPlanes * 4 <= b.size) {
                    for (y in max(0, top) until min(h, bottom) step rowPitch) {
                        // Map coordinates are relative to the image (0..1).
                        val vy = ((y.toDouble() / h - orV) / spV).coerceIn(0.0, (mapV - 1).toDouble())
                        val y0 = vy.toInt().coerceAtMost(mapV - 1); val y1 = min(mapV - 1, y0 + 1); val fy = (vy - y0).toFloat()
                        for (x in max(0, left) until min(w, right) step colPitch) {
                            val vx = ((x.toDouble() / w - orH) / spH).coerceIn(0.0, (mapH - 1).toDouble())
                            val x0 = vx.toInt().coerceAtMost(mapH - 1); val x1 = min(mapH - 1, x0 + 1); val fx = (vx - x0).toFloat()
                            for (pl in 0 until max(1, planes)) {
                                val c = plane + pl
                                if (c >= spp) break
                                val mp = min(pl, mapPlanes - 1)
                                fun g(yy: Int, xx: Int) = f32(gains + ((yy * mapH + xx) * mapPlanes + mp) * 4)
                                val gain = (g(y0, x0) * (1 - fx) + g(y0, x1) * fx) * (1 - fy) + (g(y1, x0) * (1 - fx) + g(y1, x1) * fx) * fy
                                val i = (y * w + x) * spp + c
                                data[i] = (data[i].code * gain + 0.5f).toInt().coerceIn(0, 65535).toChar()
                            }
                        }
                    }
                }
            }
            p = body + size
        }
    }

    // ------------------------------------------------------------------ develop

    /** Camera RGB (white balanced) → linear sRGB, rows normalised so white stays white (dcraw). */
    internal fun camToSrgb(cm: FloatArray?): FloatArray {
        if (cm == null) return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        // sRGB (D65) → XYZ.
        val xyzRgb = floatArrayOf(0.412453f, 0.357580f, 0.180423f, 0.212671f, 0.715160f, 0.072169f, 0.019334f, 0.119193f, 0.950227f)
        val camRgb = mul(cm, xyzRgb)
        for (r in 0..2) {
            val s = camRgb[r * 3] + camRgb[r * 3 + 1] + camRgb[r * 3 + 2]
            if (abs(s) > 1e-6f) for (c in 0..2) camRgb[r * 3 + c] /= s
        }
        return inv(camRgb) ?: floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }

    private fun mul(a: FloatArray, b: FloatArray) = FloatArray(9) { i -> val r = i / 3; val c = i % 3; a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c] }

    private fun inv(m: FloatArray): FloatArray? {
        val a = m[0]; val b = m[1]; val c = m[2]; val d = m[3]; val e = m[4]; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(det) < 1e-9f) return null
        val k = 1f / det
        return floatArrayOf(
            (e * i - f * h) * k, (c * h - b * i) * k, (b * f - c * e) * k,
            (f * g - d * i) * k, (a * i - c * g) * k, (c * d - a * f) * k,
            (d * h - e * g) * k, (b * g - a * h) * k, (a * e - b * d) * k
        )
    }

    /** Output size for [img] and [o]. */
    fun outputSize(img: RawImage, o: RawDevelopOptions): Pair<Int, Int> =
        if (img.cfa != null && o.halfSize) (img.width / 2) to (img.height / 2) else img.width to img.height

    /**
     * Develops [img] into opaque ARGB pixels (already rotated by the DNG orientation), at most
     * [maxDim] px on the long side (box-reduced from the developed image when larger).
     */
    fun develop(img: RawImage, o: RawDevelopOptions, maxDim: Int = Int.MAX_VALUE, checkCancel: () -> Unit = {}): Triple<IntArray, Int, Int> {
        // Small outputs come from the half-size path (and avoid a full-size intermediate).
        val half = img.cfa != null && (o.halfSize || max(img.width, img.height) / 2 >= maxDim)
        val w = if (half) img.width / 2 else img.width
        val h = if (half) img.height / 2 else img.height
        // Very large reductions: develop only every step-th pixel, then box-reduce the rest.
        val step = max(1, max(w, h) / max(1, maxDim) / 2)
        val ow = (w + step - 1) / step; val oh = (h + step - 1) / step
        // White balance (camera neutral, then the user's temperature / tint), colour, exposure.
        val n = img.neutral
        val wb = floatArrayOf(1f / n.getOrElse(0) { 1f }.coerceAtLeast(1e-3f), 1f / n.getOrElse(1) { 1f }.coerceAtLeast(1e-3f), 1f / n.getOrElse(2) { 1f }.coerceAtLeast(1e-3f))
        val gn = wb[1]; for (c in 0..2) wb[c] /= gn
        val temp = o.temperature / 100f; val tint = o.tint / 100f
        wb[0] *= exp(0.5f * temp); wb[2] *= exp(-0.5f * temp); wb[1] *= exp(-0.35f * tint)
        val m = camToSrgb(img.colorMatrix)
        val ev = 2f.pow(o.exposure + img.baselineExposure)
        val sat = 1f + o.saturation / 100f
        val hl = o.highlights / 100f; val sh = o.shadows / 100f; val con = o.contrast / 100f
        val out = IntArray(ow * oh)
        val rnd = java.util.Random(1234)
        val px = FloatArray(3)
        for (yo in 0 until oh) {
            if (yo % 32 == 0) checkCancel()
            val y = yo * step
            for (xo in 0 until ow) {
                val x = xo * step
                when {
                    img.cfa == null -> linearAt(img, x, y, px)
                    half -> halfAt(img, x, y, px)
                    else -> bayerAt(img, x, y, px)
                }
                var r = px[0] * wb[0]; var g = px[1] * wb[1]; var b = px[2] * wb[2]
                // Blown channels: towards their average, so clipped highlights turn white, not magenta.
                val mx = max(r, max(g, b))
                if (mx > 1f) { val k = min(1f, (mx - 1f) * 2f); val avg = (r + g + b) / 3f; r += (avg - r) * k; g += (avg - g) * k; b += (avg - b) * k }
                var lr = (m[0] * r + m[1] * g + m[2] * b) * ev
                var lg = (m[3] * r + m[4] * g + m[5] * b) * ev
                var lb = (m[6] * r + m[7] * g + m[8] * b) * ev
                val yl = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
                lr = yl + (lr - yl) * sat; lg = yl + (lg - yl) * sat; lb = yl + (lb - yl) * sat
                out[yo * ow + xo] = (0xFF shl 24) or (encode(tone(lr, hl, sh, con), rnd) shl 16) or
                    (encode(tone(lg, hl, sh, con), rnd) shl 8) or encode(tone(lb, hl, sh, con), rnd)
            }
        }
        var res = Triple(out, ow, oh)
        if (max(ow, oh) > maxDim) res = reduce(res, maxDim)
        return orient(res, img.orientation)
    }

    private const val INV = 1f / 65535f

    /** Sample (cropped coordinates, clamped) of channel [c]. */
    private fun s(img: RawImage, x: Int, y: Int, c: Int = 0): Float {
        val xx = img.x0 + x.coerceIn(0, img.width - 1); val yy = img.y0 + y.coerceIn(0, img.height - 1)
        return img.data[(yy * img.stride + xx) * img.spp + c].code * INV
    }

    private fun linearAt(img: RawImage, x: Int, y: Int, out: FloatArray) {
        for (c in 0..2) out[c] = s(img, x, y, min(c, img.spp - 1))
    }

    private fun halfAt(img: RawImage, x: Int, y: Int, out: FloatArray) {
        val cfa = img.cfa!!
        var r = 0f; var g = 0f; var b = 0f; var gn = 0
        for (dy in 0..1) for (dx in 0..1) {
            val sx = x * 2 + dx; val sy = y * 2 + dy
            val v = s(img, sx, sy)
            when (color(cfa, sx, sy)) { 0 -> r += v; 1 -> { g += v; gn++ }; else -> b += v }
        }
        out[0] = r; out[1] = g / max(1, gn); out[2] = b
    }

    /** Gradient-corrected bilinear demosaic (Malvar, He & Cutler 2004) of one pixel. */
    private fun bayerAt(img: RawImage, x: Int, y: Int, out: FloatArray) {
        val cfa = img.cfa!!
        fun p(xx: Int, yy: Int) = s(img, xx, yy)
        val c = color(cfa, x, y)
        val v = p(x, y)
        out[c] = v
        if (c == 1) {
            val rowC = color(cfa, x + 1, y)
            val diag = p(x - 1, y - 1) + p(x + 1, y - 1) + p(x - 1, y + 1) + p(x + 1, y + 1)
            val hor = (5f * v - p(x - 2, y) - p(x + 2, y) - diag + 0.5f * (p(x, y - 2) + p(x, y + 2)) + 4f * (p(x - 1, y) + p(x + 1, y))) / 8f
            val ver = (5f * v - p(x, y - 2) - p(x, y + 2) - diag + 0.5f * (p(x - 2, y) + p(x + 2, y)) + 4f * (p(x, y - 1) + p(x, y + 1))) / 8f
            if (rowC == 0) { out[0] = hor; out[2] = ver } else { out[2] = hor; out[0] = ver }
        } else {
            val cross = p(x - 1, y) + p(x + 1, y) + p(x, y - 1) + p(x, y + 1)
            val diag = p(x - 1, y - 1) + p(x + 1, y - 1) + p(x - 1, y + 1) + p(x + 1, y + 1)
            val axial2 = p(x - 2, y) + p(x + 2, y) + p(x, y - 2) + p(x, y + 2)
            out[1] = (4f * v + 2f * cross - axial2) / 8f
            out[2 - c] = (6f * v + 2f * diag - 1.5f * axial2) / 8f
        }
        for (k in 0..2) if (out[k] < 0f) out[k] = 0f
    }

    /**
     * Linear value → display (0..1): shadows lifted, a soft highlight shoulder (more with
     * [hl]) so bright skies keep detail, a gentle S-curve for [con], then sRGB gamma.
     */
    internal fun tone(v0: Float, hl: Float, sh: Float, con: Float): Float {
        var v = max(0f, v0)
        if (sh > 0f) v += sh * 0.12f * v / (v + 0.05f) * (1f - min(1f, v * 4f))
        // Highlight shoulder: linear up to the knee, then compressed towards 1 (Reinhard tail).
        val knee = 0.85f - 0.45f * hl
        if (v > knee) { val x = v - knee; val room = 1.2f - knee; v = knee + room * x / (x + room) }
        var s = srgb(min(1f, v))
        if (con != 0f) {
            val k = con * 0.6f
            s = (s + k * s * (1f - s) * (2f * s - 1f) * -2f).coerceIn(0f, 1f)
        }
        return s
    }

    private fun srgb(v: Float): Float = if (v <= 0.0031308f) 12.92f * v else 1.055f * v.pow(1f / 2.4f) - 0.055f

    /** 0..1 → 0..255 with triangular dither (no banding in smooth gradients). */
    internal fun encode(v: Float, rnd: java.util.Random): Int {
        val d = (rnd.nextFloat() - rnd.nextFloat()) * 0.5f
        return (v * 255f + 0.5f + d).toInt().coerceIn(0, 255)
    }

    private fun color(cfa: IntArray, x: Int, y: Int) = cfa[(y and 1) * 2 + (x and 1)]

    private fun reduce(src: Triple<IntArray, Int, Int>, maxDim: Int): Triple<IntArray, Int, Int> {
        val (px, w, h) = src
        val s = maxDim.toFloat() / max(w, h)
        val nw = max(1, (w * s).roundToInt()); val nh = max(1, (h * s).roundToInt())
        val out = IntArray(nw * nh)
        for (y in 0 until nh) {
            val y0 = (y * h / nh); val y1 = max(y0 + 1, ((y + 1) * h / nh))
            for (x in 0 until nw) {
                val x0 = (x * w / nw); val x1 = max(x0 + 1, ((x + 1) * w / nw))
                var r = 0; var g = 0; var b = 0; var c = 0
                for (yy in y0 until min(h, y1)) for (xx in x0 until min(w, x1)) {
                    val p = px[yy * w + xx]; r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255; c++
                }
                c = max(1, c)
                out[y * nw + x] = (0xFF shl 24) or ((r / c) shl 16) or ((g / c) shl 8) or (b / c)
            }
        }
        return Triple(out, nw, nh)
    }

    /** Applies the EXIF / TIFF orientation (1..8). */
    internal fun orient(src: Triple<IntArray, Int, Int>, o: Int): Triple<IntArray, Int, Int> {
        val (px, w, h) = src
        if (o !in 2..8) return src
        val swap = o >= 5
        val nw = if (swap) h else w; val nh = if (swap) w else h
        val out = IntArray(px.size)
        for (y in 0 until h) for (x in 0 until w) {
            val (nx, ny) = when (o) {
                2 -> (w - 1 - x) to y
                3 -> (w - 1 - x) to (h - 1 - y)
                4 -> x to (h - 1 - y)
                5 -> y to x
                6 -> (h - 1 - y) to x
                7 -> (h - 1 - y) to (w - 1 - x)
                else -> y to (w - 1 - x)
            }
            out[ny * nw + nx] = px[y * w + x]
        }
        return Triple(out, nw, nh)
    }
}

/** Lossless JPEG (ITU T.81 process 14, "LJ92") as used inside DNG tiles. */
internal object Ljpeg92 {

    data class Frame(val values: IntArray, val width: Int, val height: Int, val comps: Int)

    fun decode(b: ByteArray, off: Int, len: Int): Frame {
        var p = off
        val end = min(b.size, off + len)
        fun u8(o: Int) = b[o].toInt() and 255
        fun u16(o: Int) = (u8(o) shl 8) or u8(o + 1)
        require(u8(p) == 0xFF && u8(p + 1) == 0xD8) { "No SOI" }
        p += 2
        var width = 0; var height = 0; var comps = 0; var precision = 16
        val compIds = IntArray(4)
        val maxCode = Array(4) { IntArray(18) { -1 } }
        val valPtr = Array(4) { IntArray(17) }
        val minCode = Array(4) { IntArray(17) }
        val huffVal = Array(4) { IntArray(256) }
        var predictor = 1; var pt = 0
        val compTable = IntArray(4)
        while (p < end) {
            require(u8(p) == 0xFF) { "Bad marker" }
            val marker = u8(p + 1); p += 2
            if (marker == 0xD9) break
            val segLen = u16(p)
            when (marker) {
                0xC3 -> {
                    precision = u8(p + 2); height = u16(p + 3); width = u16(p + 5); comps = u8(p + 7)
                    for (c in 0 until comps) compIds[c] = u8(p + 8 + c * 3)
                }
                0xC4 -> {
                    var q = p + 2
                    while (q < p + segLen) {
                        val id = u8(q) and 15; q++
                        val counts = IntArray(17)
                        var total = 0
                        for (l in 1..16) { counts[l] = u8(q + l - 1); total += counts[l] }
                        q += 16
                        for (k in 0 until total) huffVal[id][k] = u8(q + k)
                        q += total
                        // Canonical codes.
                        var code = 0; var k = 0
                        for (l in 1..16) {
                            valPtr[id][l] = k
                            minCode[id][l] = code
                            code += counts[l]; k += counts[l]
                            maxCode[id][l] = if (counts[l] > 0) code - 1 else -1
                            code = code shl 1
                        }
                    }
                }
                0xDA -> {
                    val ns = u8(p + 2)
                    for (c in 0 until ns) {
                        val cid = u8(p + 3 + c * 2); val td = u8(p + 4 + c * 2) shr 4
                        val idx = (0 until comps).firstOrNull { compIds[it] == cid } ?: c
                        compTable[idx] = td
                    }
                    predictor = u8(p + 3 + ns * 2); pt = u8(p + 5 + ns * 2) and 15
                    p += segLen
                    return scan(b, p, end, width, height, comps, precision, predictor, pt, compTable, maxCode, valPtr, minCode, huffVal)
                }
            }
            p += segLen
        }
        throw IllegalArgumentException("No scan")
    }

    private fun scan(
        b: ByteArray, start: Int, end: Int, w: Int, h: Int, comps: Int, precision: Int, pred: Int, pt: Int,
        compTable: IntArray, maxCode: Array<IntArray>, valPtr: Array<IntArray>, minCode: Array<IntArray>, huffVal: Array<IntArray>
    ): Frame {
        var p = start
        var bitBuf = 0L; var bits = 0
        fun fill() {
            while (bits <= 56) {
                var byte = 0
                if (p < end) {
                    byte = b[p].toInt() and 255
                    if (byte == 0xFF) {
                        val next = if (p + 1 < end) b[p + 1].toInt() and 255 else 0
                        if (next == 0x00) p += 2 else { byte = 0; /* marker: feed zeros */ }
                    } else p++
                }
                bitBuf = bitBuf or (byte.toLong() shl (56 - bits))
                bits += 8
            }
        }
        fun getBits(n: Int): Int {
            if (n == 0) return 0
            if (bits < n) fill()
            val v = (bitBuf ushr (64 - n)).toInt()
            bitBuf = bitBuf shl n; bits -= n
            return v
        }
        fun decodeSym(t: Int): Int {
            var code = getBits(1); var l = 1
            while (l <= 16 && (maxCode[t][l] < 0 || code > maxCode[t][l])) { code = (code shl 1) or getBits(1); l++ }
            require(l <= 16) { "Bad Huffman code" }
            return huffVal[t][valPtr[t][l] + code - minCode[t][l]]
        }
        val out = IntArray(w * h * comps)
        val init = 1 shl (precision - pt - 1)
        for (y in 0 until h) for (x in 0 until w) for (c in 0 until comps) {
            val s = decodeSym(compTable[c])
            val diff = when (s) {
                0 -> 0
                16 -> 32768
                else -> { val v = getBits(s); if (v < (1 shl (s - 1))) v - (1 shl s) + 1 else v }
            }
            val i = (y * w + x) * comps + c
            val ra = if (x > 0) out[i - comps] else 0
            val rb = if (y > 0) out[i - w * comps] else 0
            val rc = if (x > 0 && y > 0) out[i - w * comps - comps] else 0
            val predV = when {
                x == 0 && y == 0 -> init
                y == 0 -> ra
                x == 0 -> rb
                else -> when (pred) {
                    1 -> ra; 2 -> rb; 3 -> rc; 4 -> ra + rb - rc
                    5 -> ra + ((rb - rc) shr 1); 6 -> rb + ((ra - rc) shr 1); 7 -> (ra + rb) shr 1
                    else -> ra
                }
            }
            out[i] = (predV + diff) and 0xFFFF
        }
        return Frame(out, w, h, comps)
    }
}
