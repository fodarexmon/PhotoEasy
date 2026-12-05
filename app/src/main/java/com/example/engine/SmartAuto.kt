package com.example.engine

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.example.data.model.ColorAdjustments
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One-button Smart Auto. Reads the image as it currently looks and finds the corrections it
 * still needs:
 *  - the kind of picture (night, low key, high key / snow, sunset, backlit) so an intended mood
 *    is kept instead of every image being pushed to mid grey;
 *  - exposure metered on faces when there are any (backlit faces get their shadows lifted);
 *  - white balance from several estimates (neutral pixels, neutral edges, brightest areas, skin)
 *    weighted by how much they agree, held back for sunsets and one-colour scenes;
 *  - black / white points, highlights / shadows, haze, colour;
 *  - a gentle automatic tone curve for flat mid-tones;
 *  - sharpening only when the image is clean, measured at full detail;
 * and checks its own result: the corrections are applied, the result measured and adjusted.
 */
object SmartAuto {

    enum class Scene { NORMAL, NIGHT, LOW_KEY, HIGH_KEY, SUNSET, BACKLIT }

    class Result(
        /** Corrections to add to the current adjustments (see [ImageProcessor.combineSmartAuto]). */
        val delta: ColorAdjustments,
        val scene: Scene,
        /** Visible noise: sharpening was skipped and noise reduction is worth trying. */
        val noisy: Boolean,
        val faces: Int
    )

    /** Tone and colour measurements of opaque pixels. */
    class Stats(
        val count: Int,
        val hist: IntArray,
        val mean: Float,
        val std: Float,
        val p005: Int, val p01: Int, val median: Int, val p99: Int, val p995: Int,
        val darkFrac: Float, val brightFrac: Float,
        val clipLow: Float, val clipHigh: Float,
        val meanChroma: Float,
        /** Share of strongly warm (orange / red / yellow) pixels. */
        val warmFrac: Float,
        /** Mean colour of near-neutral mid-tones and their share. */
        val neutral: FloatArray?, val neutralFrac: Float,
        /** Mean colour of the brightest unclipped pixels. */
        val brightest: FloatArray?,
        /** Mean absolute gradient per channel (grey-edge). */
        val edges: FloatArray?
    ) {
        fun percentile(q: Double): Int {
            val target = (count * q).toLong()
            var acc = 0L
            for (v in 0 until 256) { acc += hist[v]; if (acc > target) return v }
            return 255
        }
    }

    fun luma(r: Int, g: Int, b: Int): Int = (r * 54 + g * 183 + b * 19) shr 8

    fun measure(px: IntArray, w: Int, h: Int): Stats {
        val hist = IntArray(256)
        var count = 0
        var sum = 0.0; var sum2 = 0.0; var chroma = 0.0
        var nR = 0.0; var nG = 0.0; var nB = 0.0; var nN = 0
        var warm = 0
        for (p in px) {
            if ((p ushr 24) < 128) continue
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            val l = luma(r, g, b)
            hist[l]++; count++
            sum += l; sum2 += l.toDouble() * l
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            chroma += (mx - mn) / 255.0
            if (l in 40..225 && mx - mn < 60) { nR += r; nG += g; nB += b; nN++ }
            // Warm: red the largest, blue clearly the smallest, and colourful.
            if (mx == r && mn == b && mx - mn > 70 && g > b) warm++
        }
        if (count == 0) return Stats(0, hist, 0f, 0f, 0, 0, 0, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f, null, 0f, null, null)
        fun pct(q: Double): Int {
            val target = (count * q).toLong(); var acc = 0L
            for (v in 0 until 256) { acc += hist[v]; if (acc > target) return v }
            return 255
        }
        val mean = sum / count
        val std = sqrt((sum2 / count - mean * mean).coerceAtLeast(0.0)).toFloat()
        val p99 = pct(0.99)
        // Brightest unclipped pixels (white patch).
        var bR = 0.0; var bG = 0.0; var bB = 0.0; var bN = 0
        val brightCut = max(pct(0.97), 60)
        // Grey edge: mean absolute horizontal / vertical differences per channel.
        var eR = 0.0; var eG = 0.0; var eB = 0.0; var eN = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val p = px[i]
            if ((p ushr 24) < 128) continue
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            val l = luma(r, g, b)
            if (l >= brightCut && r < 250 && g < 250 && b < 250) { bR += r; bG += g; bB += b; bN++ }
            if (x + 1 < w && y + 1 < h) {
                val q1 = px[i + 1]; val q2 = px[i + w]
                if ((q1 ushr 24) >= 128 && (q2 ushr 24) >= 128) {
                    val dr = abs(r - ((q1 shr 16) and 255)) + abs(r - ((q2 shr 16) and 255))
                    val dg = abs(g - ((q1 shr 8) and 255)) + abs(g - ((q2 shr 8) and 255))
                    val db = abs(b - (q1 and 255)) + abs(b - (q2 and 255))
                    // Real edges only, not noise or flat colour.
                    if (dr + dg + db > 24) { eR += dr; eG += dg; eB += db; eN++ }
                }
            }
        }
        return Stats(
            count = count, hist = hist, mean = mean.toFloat(), std = std,
            p005 = pct(0.005), p01 = pct(0.01), median = pct(0.5).coerceAtLeast(1), p99 = p99, p995 = pct(0.995),
            darkFrac = (0..35).sumOf { hist[it] }.toFloat() / count,
            brightFrac = (230..255).sumOf { hist[it] }.toFloat() / count,
            clipLow = (hist[0] + hist[1]).toFloat() / count,
            clipHigh = (hist[254] + hist[255]).toFloat() / count,
            meanChroma = (chroma / count).toFloat(),
            warmFrac = warm.toFloat() / count,
            neutral = if (nN > 0) floatArrayOf((nR / nN).toFloat(), (nG / nN).toFloat(), (nB / nN).toFloat()) else null,
            neutralFrac = nN.toFloat() / count,
            brightest = if (bN > count * 0.003) floatArrayOf((bR / bN).toFloat(), (bG / bN).toFloat(), (bB / bN).toFloat()) else null,
            edges = if (eN > count * 0.01) floatArrayOf((eR / eN).toFloat(), (eG / eN).toFloat(), (eB / eN).toFloat()) else null
        )
    }

    /** (temperature, tint) that would make a colour with these channel means neutral. */
    fun wbFor(r: Float, g: Float, b: Float, expectBoverR: Float = 1f, expectGG: Float = 1f): Pair<Float, Float> {
        val ar = r.coerceAtLeast(1f); val ag = g.coerceAtLeast(1f); val ab = b.coerceAtLeast(1f)
        val q = (ab / ar) / expectBoverR
        val x = (q - 1f) / (q + 1f)
        val temp = x / 0.18f * 100f
        val gg = (((ar + ab) / 2f) / ag) / expectGG
        val tint = (gg - 1f) / 0.12f * 100f
        return temp to tint
    }

    /** Mean colour and luma of skin-like pixels in the middle of each face (normalised boxes). */
    private fun skin(px: IntArray, w: Int, h: Int, faces: List<RectF>): Pair<FloatArray?, Int>? {
        var r = 0.0; var g = 0.0; var b = 0.0; var n = 0; var total = 0
        val lumas = ArrayList<Int>()
        for (f in faces) {
            // The central part of the face box: cheeks, nose, forehead.
            val x0 = ((f.left + f.width() * 0.25f) * w).toInt().coerceIn(0, w - 1)
            val x1 = ((f.right - f.width() * 0.25f) * w).toInt().coerceIn(0, w - 1)
            val y0 = ((f.top + f.height() * 0.3f) * h).toInt().coerceIn(0, h - 1)
            val y1 = ((f.bottom - f.height() * 0.2f) * h).toInt().coerceIn(0, h - 1)
            for (y in y0..y1) for (x in x0..x1) {
                total++
                val p = px[y * w + x]
                if ((p ushr 24) < 128) continue
                val pr = (p shr 16) and 255; val pg = (p shr 8) and 255; val pb = p and 255
                val l = luma(pr, pg, pb)
                // Not eyes, brows, teeth or hair: skin is mid-light with red > green > blue (roughly).
                if (l < 25 || l > 245 || pr < pb) continue
                r += pr; g += pg; b += pb; n++; lumas.add(l)
            }
        }
        // Too little of the box looks like a face (paint, a negative): no face metering either.
        if (n < 20 || n < total * 0.2f) return null
        lumas.sort()
        // Its colour only counts as skin when most of the face looks like skin: painted, inverted
        // or strongly lit faces (blue make-up, a negative) would otherwise "correct" the picture.
        val color = if (n >= total * 0.35f && r / n > b / n + 8)
            floatArrayOf((r / n).toFloat(), (g / n).toFloat(), (b / n).toFloat()) else null
        return color to lumas[lumas.size / 2]
    }

    /**
     * Noise level (standard deviation in levels) from [detail] (a full-detail crop), robust to
     * texture: Immerkaer's mask on the flatter half of the pixels.
     */
    fun noiseSigma(detail: Bitmap?): Float {
        if (detail == null || detail.isRecycled || detail.width < 16 || detail.height < 16) return 0f
        val w = detail.width; val h = detail.height
        val px = IntArray(w * h); detail.getPixels(px, 0, w, 0, 0, w, h)
        val l = IntArray(w * h) { val p = px[it]; luma((p shr 16) and 255, (p shr 8) and 255, p and 255) }
        val vals = FloatArray((w - 2) * (h - 2))
        val grads = FloatArray(vals.size)
        var k = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val v = l[i - w - 1] - 2 * l[i - w] + l[i - w + 1] - 2 * l[i - 1] + 4 * l[i] - 2 * l[i + 1] + l[i + w - 1] - 2 * l[i + w] + l[i + w + 1]
            vals[k] = abs(v).toFloat()
            grads[k] = (abs(l[i + 1] - l[i - 1]) + abs(l[i + w] - l[i - w])).toFloat()
            k++
        }
        // Flat areas only: the half of the pixels with the smallest gradient.
        val cut = grads.copyOf().also { it.sort() }[grads.size / 2]
        var s = 0.0; var n = 0
        for (i in vals.indices) if (grads[i] <= cut) { s += vals[i]; n++ }
        if (n == 0) return 0f
        return (sqrt(Math.PI / 2.0) / 6.0 * s / n).toFloat()
    }

    fun classify(st: Stats, faceLuma: Int?): Scene = when {
        faceLuma != null && faceLuma < st.median - 30 && st.brightFrac > 0.12f -> Scene.BACKLIT
        st.median < 45 && st.darkFrac > 0.45f && st.p995 > 180 -> Scene.NIGHT
        st.median < 70 && st.darkFrac > 0.35f && st.p995 > 170 -> Scene.LOW_KEY
        st.median > 165 && st.meanChroma < 0.16f && st.p005 > 40 -> Scene.HIGH_KEY
        faceLuma == null && st.warmFrac > 0.25f && st.meanChroma > 0.22f -> Scene.SUNSET
        faceLuma == null && st.darkFrac > 0.25f && st.brightFrac > 0.2f -> Scene.BACKLIT
        else -> Scene.NORMAL
    }

    /**
     * White balance from several estimates, weighted by how trustworthy and how consistent they
     * are. Cautious: warm or colourful subjects (fur, wood, skin, sunsets) are not a cast, so
     * without many truly neutral pixels (or a face) only a small correction is made.
     */
    fun whiteBalance(st: Stats, scene: Scene, skinColor: FloatArray?): Pair<Float, Float> {
        val est = ArrayList<Triple<Float, Float, Float>>() // temp, tint, weight
        st.neutral?.let { n ->
            if (st.neutralFrac >= 0.03f) {
                val (t, ti) = wbFor(n[0], n[1], n[2])
                est.add(Triple(t, ti, (st.neutralFrac / 0.15f).coerceIn(0f, 1f)))
            }
        }
        st.brightest?.let { b -> if (st.p99 > 150) { val (t, ti) = wbFor(b[0], b[1], b[2]); est.add(Triple(t, ti, 0.5f)) } }
        st.edges?.let { e -> val (t, ti) = wbFor(e[0], e[1], e[2]); est.add(Triple(t, ti, 0.25f)) }
        // Typical skin: blue about 0.72 of red, (red + blue) / 2 about 1.05 x green.
        skinColor?.let { s -> val (t, ti) = wbFor(s[0], s[1], s[2], 0.72f, 1.05f); est.add(Triple(t, ti, 3f)) }
        val wsum = est.sumOf { it.third.toDouble() }.toFloat()
        if (wsum < 0.3f) return 0f to 0f
        val mt = est.sumOf { (it.first * it.third).toDouble() }.toFloat() / wsum
        val mi = est.sumOf { (it.second * it.third).toDouble() }.toFloat() / wsum
        // Estimates that disagree mean the cast is not certain. They are compared with the size
        // of the cast: all pointing the same way with different strengths is still a clear cast.
        val spread = sqrt(est.sumOf { (((it.first - mt) * (it.first - mt)) * it.third).toDouble() }.toFloat() / wsum)
        var conf = 1f / (1f + spread / max(10f, abs(mt) * 0.5f))
        // One-colour scenes (forest, coloured wall, a pet): few neutrals to trust.
        if (st.neutralFrac < 0.08f && skinColor == null) conf *= 0.4f
        var temp = mt * 0.85f * conf
        var tint = mi * 0.5f * conf
        if (scene == Scene.SUNSET || scene == Scene.NIGHT) temp = temp.coerceAtLeast(-5f)
        // A warm subject is not a cast, unless a face says the light itself is off.
        if (st.warmFrac > 0.15f && skinColor == null) temp = temp.coerceAtLeast(-8f)
        val lim = when {
            st.neutralFrac >= 0.2f -> 60f
            skinColor != null -> 45f
            st.neutralFrac >= 0.1f -> 30f
            else -> 12f
        }
        // Green / magenta is rarely a real cast without neutrals or a face to prove it.
        val tintLim = if (st.neutralFrac >= 0.2f || skinColor != null) lim * 0.6f else 10f
        temp = temp.coerceIn(-lim, lim); tint = tint.coerceIn(-tintLim, tintLim)
        if (abs(temp) < 4f) temp = 0f
        if (abs(tint) < 4f) tint = 0f
        return temp to tint
    }

    /** A gentle tone curve (partial equalisation of the mid-tones) for flat images, or null. */
    fun toneCurve(st: Stats, scene: Scene): List<PointF>? {
        if (scene == Scene.NIGHT || scene == Scene.HIGH_KEY || st.std >= 52f || st.count < 100) return null
        val cdf = DoubleArray(256)
        var acc = 0.0
        for (v in 0 until 256) { acc += st.hist[v]; cdf[v] = acc / st.count }
        val xs = intArrayOf(64, 128, 192)
        val amount = ((52f - st.std) / 30f).coerceIn(0.15f, 0.4f)
        var prev = 0f
        val pts = ArrayList<PointF>()
        pts.add(PointF(0f, 0f))
        for (x in xs) {
            val eq = (255.0 * cdf[x]).toFloat()
            var y = x + (eq - x) * amount
            y = y.coerceIn(x - 16f, x + 16f).coerceAtLeast(prev + 8f)
            pts.add(PointF(x.toFloat(), y)); prev = y
        }
        pts.add(PointF(255f, 255f))
        return if (pts.all { abs(it.y - it.x) < 2f }) null else pts
    }

    private fun plus(a: ColorAdjustments, b: ColorAdjustments) = ImageProcessor.combineSmartAuto(a, b, 1f)

    /**
     * Smart Auto for [source] as it looks with [current]. [faces] are face boxes normalised to
     * 0..1; [detail] is a crop at full detail for the noise measurement.
     *
     * Brightness is solved, not guessed: exposure is searched on the real adjustment pipeline
     * until the picture (or the faces) reaches the target level, so a dark photo always comes out
     * brighter. Small light sources (lamps, the sun) may clip; large bright areas are recovered
     * with Highlights instead of holding the whole picture dark.
     */
    fun analyze(source: Bitmap, current: ColorAdjustments = ColorAdjustments(), faces: List<RectF> = emptyList(), detail: Bitmap? = null): Result {
        val thumb = ImageProcessor.scaleBitmapToMaxDimension(source, 400)
        try {
            val w = thumb.width; val h = thumb.height
            fun pixelsWith(adj: ColorAdjustments): IntArray {
                val look = ImageProcessor.applyAdjustments(thumb, adj)
                val px = IntArray(look.width * look.height)
                look.getPixels(px, 0, look.width, 0, 0, look.width, look.height)
                if (look !== thumb && !look.isRecycled) look.recycle()
                return px
            }
            fun statsWith(d: ColorAdjustments) = measure(pixelsWith(plus(current, d)), w, h)
            val px0 = pixelsWith(current)
            val st0 = measure(px0, w, h)
            if (st0.count < 16) return Result(ColorAdjustments(), Scene.NORMAL, false, 0)
            val sk0 = if (faces.isNotEmpty()) skin(px0, w, h, faces) else null
            val scene = classify(st0, sk0?.second)
            val m0 = st0.median

            // Target level: mid grey; night and low-key pictures a little darker (but still
            // brighter than they were); a bright picture is only brought part of the way down.
            var target = when (scene) {
                Scene.NIGHT -> 85
                Scene.LOW_KEY -> 105
                Scene.HIGH_KEY -> max(m0, 170)
                else -> 118
            }
            // A well-exposed picture keeps its brightness.
            if (m0 >= 100 && m0 <= (if (st0.clipHigh < 0.02f) 185 else 150) && scene != Scene.HIGH_KEY && scene != Scene.NIGHT && scene != Scene.LOW_KEY) target = m0
            if (scene != Scene.HIGH_KEY && m0 > target) target = if (m0 < 175) max(target, (m0 - (m0 - target) * 0.5f).toInt()) else 150
            // With faces, the faces are metered (pleasant skin level).
            val useFaces = sk0 != null
            fun level(d: ColorAdjustments): Int {
                val px = pixelsWith(plus(current, d))
                if (useFaces) skin(px, w, h, faces)?.let { return it.second }
                return measure(px, w, h).median
            }
            // Faces: a dark face is brought up, a bright one down, a good one is left alone.
            val levelTarget = if (useFaces) sk0!!.second.coerceIn(125, 170) else target
            fun solve(d: ColorAdjustments, pick: (ColorAdjustments, Float) -> ColorAdjustments, lo0: Float, hi0: Float): Float {
                var lo = lo0; var hi = hi0
                repeat(8) {
                    val mid = (lo + hi) / 2f
                    if (level(pick(d, mid)) < levelTarget) lo = mid else hi = mid
                }
                return (lo + hi) / 2f
            }
            fun withExposure(d: ColorAdjustments) = d.copy(exposure = solve(d, { a, v -> a.copy(exposure = v) }, -60f, 100f))

            val dark = m0 < 90
            var delta = ColorAdjustments(
                shadows = when {
                    scene == Scene.BACKLIT -> (25f + st0.darkFrac * 80f).coerceAtMost(55f)
                    dark -> (15f + (90 - m0) * 0.5f).coerceAtMost(45f)
                    st0.darkFrac > 0.15f -> (st0.darkFrac * 100f).coerceAtMost(30f)
                    else -> 0f
                },
                dehaze = if (st0.p005 > 35 && st0.meanChroma < 0.18f && scene != Scene.HIGH_KEY && scene != Scene.BACKLIT && !useFaces)
                    ((st0.p005 - 30) * 0.8f).coerceIn(0f, 30f) else 0f
            )
            delta = withExposure(delta)

            // White balance, judged on the brightened picture (dark pixels hide the colour).
            val px1 = pixelsWith(plus(current, delta))
            val st1 = measure(px1, w, h)
            val sk1 = if (useFaces) skin(px1, w, h, faces) else null
            var (t1, ti1) = whiteBalance(st1, scene, sk1?.first)
            // Fog, snow, bright minimal pictures: their cool or warm tone is the mood, not a cast.
            if (scene == Scene.HIGH_KEY) t1 = t1.coerceIn(-15f, 10f)
            // Black and white points of a washed-out picture (haze, fog, flat light), as Levels:
            // the darkest tones go down, the brightest up. The Blacks / Whites sliders move them
            // far too little for that. A high-key picture keeps it gentler (it stays light).
            val canCurve = !current.hasCurves()
            val washed = (st1.p005 > 12 || st1.p995 < 238) && st1.p995 - st1.p005 > 20 &&
                scene != Scene.NIGHT && !(scene == Scene.BACKLIT && useFaces)
            val levels: List<PointF>? = if (washed && canCurve) {
                val bIn = st1.p005.toFloat(); val wIn = st1.p995.toFloat()
                val bOut = if (bIn <= 12f) bIn else if (scene == Scene.HIGH_KEY) max(bIn * 0.45f, 30f) else max(bIn * 0.4f, 6f)
                val wOut = if (wIn >= 238f) wIn else (wIn + (250f - wIn) * 0.6f).coerceAtMost(250f)
                // The middle stays where it is: no exposure change is needed to make up for it
                // (which would push faces and bright parts to white).
                val mid = st1.median.toFloat()
                buildList {
                    add(PointF(0f, 0f))
                    if (bIn > 0f) add(PointF(bIn, bOut))
                    if (mid > bIn + 10f && mid < wIn - 10f) add(PointF(mid, mid))
                    if (wIn < 255f) add(PointF(wIn, wOut))
                    add(PointF(255f, 255f))
                }
            } else null
            // Large bright areas are recovered; tiny light sources may clip.
            val bigBright = (235..255).sumOf { st1.hist[it] }.toFloat() / st1.count
            delta = delta.copy(
                temperature = t1, tint = ti1,
                highlights = if (bigBright > 0.03f && scene != Scene.HIGH_KEY) -(bigBright * 300f).coerceAtMost(60f) else 0f,
                // Without room for a curve (the layer has its own), the sliders do what they can.
                blacks = if (levels == null && washed && st1.p005 > 12) -((st1.p005 - 5) * 2.5f).coerceAtMost(35f) else 0f,
                whites = if (levels == null && washed && st1.p995 < 238) ((248 - st1.p995) * 2.5f).coerceAtMost(35f) else 0f,
                curvesRgb = levels ?: delta.curvesRgb
            )
            delta = withExposure(delta)

            // What is left of a colour cast (half of it), and colour.
            val px2 = pixelsWith(plus(current, delta))
            val st2 = measure(px2, w, h)
            val sk2 = if (useFaces) skin(px2, w, h, faces) else null
            var (t2, ti2) = whiteBalance(st2, scene, sk2?.first)
            if (scene == Scene.HIGH_KEY) t2 = t2.coerceIn(-8f, 6f)
            var temp = delta.temperature + (t2 * 0.7f).coerceIn(-20f, 20f)
            var tint = delta.tint + (ti2 * 0.7f).coerceIn(-20f, 20f)
            if (scene == Scene.SUNSET || scene == Scene.NIGHT) { temp = temp.coerceAtLeast(-6f); tint = tint.coerceIn(-6f, 6f) }
            delta = delta.copy(
                temperature = temp, tint = tint,
                vibrance = if (scene == Scene.SUNSET || scene == Scene.HIGH_KEY) 0f
                    else ((0.22f - st2.meanChroma) * 100f).coerceIn(0f, if (useFaces) 12f else 20f)
            )

            // Tone curve from the corrected image; kept only if it does not clip more.
            if (canCurve && levels == null) {
                val st3 = statsWith(delta)
                var curve = toneCurve(st3, scene)
                if (curve != null) {
                    val st4 = statsWith(delta.copy(curvesRgb = curve))
                    if (st4.clipHigh > st3.clipHigh + 0.015f || st4.clipLow > st3.clipLow + 0.015f) {
                        curve = curve.map { PointF(it.x, it.x + (it.y - it.x) / 2f) }
                    }
                    delta = delta.copy(curvesRgb = curve)
                }
            }
            // Black and white pictures stay neutral.
            if (st0.meanChroma < 0.04f) delta = delta.copy(temperature = 0f, tint = 0f, vibrance = 0f)
            // The last steps moved the level a little: solve the exposure once more.
            delta = withExposure(delta)
            // A very dark photo the exposure cannot reach: the rest comes from Brightness (mid-tones).
            if (delta.exposure > 99f) {
                delta = delta.copy(brightness = solve(delta, { a, v -> a.copy(brightness = v) }, 0f, 60f))
            }

            // Detail: sharpen clean images only, softly on faces; not after a big brightening
            // (it would bring up the noise of the dark original).
            val sigma = if (detail != null) noiseSigma(detail) else noiseSigma(thumb) * 1.6f
            val noisy = sigma > 3.2f || (delta.exposure > 60f && sigma > 2.2f)
            val sharp = when {
                noisy || delta.exposure > 60f -> 0f
                sigma < 1.6f -> if (faces.isNotEmpty()) 10f else 20f
                else -> if (faces.isNotEmpty()) 5f else 10f
            }
            val clarity = if (!noisy && !dark && faces.isEmpty() && scene != Scene.HIGH_KEY) 8f else 0f
            delta = delta.copy(sharpness = sharp, clarity = clarity)
            return Result(delta, scene, noisy, faces.size)
        } finally {
            if (thumb !== source && !thumb.isRecycled) thumb.recycle()
        }
    }
}
