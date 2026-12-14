package com.example.engine

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.sin

enum class RetouchTool { BRUSH, ERASER, HEAL, BLUR, SHARPEN, SMUDGE, DODGE, BURN, CLONE, PATCH, FILL, RED_EYE }

/** Brush tip shapes of the paint brush and eraser. */
enum class BrushTip { ROUND, CALLIGRAPHY, SPRAY, CHALK }

/** What the Fill tool puts in: a colour, a gradient (drag) or a pattern. */
enum class FillMode { COLOR, GRADIENT, PATTERN }

enum class GradientType { LINEAR, RADIAL, REFLECTED }

enum class FillPattern { CHECKER, STRIPES, DOTS, GRID, BRICKS, WAVES, NOISE, MARBLE }

enum class ToneRange { SHADOWS, MIDTONES, HIGHLIGHTS }

/** Brush options of the retouch tools (strength / hardness 0..1). */
data class RetouchBrush(
    val hardness: Float = 0.5f,
    val strength: Float = 0.5f,
    val range: ToneRange = ToneRange.MIDTONES,
    /** Dodge / burn: change lightness only, keeping hue and colourfulness (Photoshop "Protect Tones"). */
    val protectTones: Boolean = true,
    /** Fill (paint bucket): colour, opacity 0..1, tolerance 0..255, contiguous, smooth edges. */
    val fillColor: Int = 0xFFE53935.toInt(),
    val fillOpacity: Float = 1f,
    val fillTolerance: Int = 32,
    val fillContiguous: Boolean = true,
    val fillAntiAlias: Boolean = true,
    /** Second colour of gradients and patterns. */
    val fillColor2: Int = 0xFFFFFFFF.toInt(),
    val fillMode: FillMode = FillMode.COLOR,
    val gradientType: GradientType = GradientType.LINEAR,
    /** Gradient from the colour to transparent instead of to the second colour. */
    val gradientToTransparent: Boolean = false,
    val pattern: FillPattern = FillPattern.CHECKER,
    /** Pattern size, 10..400 %. */
    val patternScale: Float = 100f,
    /** Paint brush / eraser (Photoshop): opacity caps a stroke, flow builds up per dab. */
    val brushOpacity: Float = 1f,
    val brushFlow: Float = 1f,
    /** Distance between dabs, fraction of the brush diameter (0.02..1). */
    val brushSpacing: Float = 0.12f,
    /** Stroke smoothing 0..1 (steadier lines). */
    val brushSmoothing: Float = 0.3f,
    val brushTip: BrushTip = BrushTip.ROUND,
    /** Patch tool options. */
    val patch: PatchOptions = PatchOptions(),
    /** Spot Healing options. */
    val heal: HealOptions = HealOptions(),
    /** Clone Stamp options. */
    val clone: CloneOptions = CloneOptions()
)

enum class CloneSample { CURRENT, CURRENT_AND_BELOW, ALL }

/** Clone Stamp options (Photoshop's options bar and Clone Source panel). */
data class CloneOptions(
    /** Keep the source-to-brush distance between strokes; off: every stroke starts at the source. */
    val aligned: Boolean = true,
    val sample: CloneSample = CloneSample.CURRENT,
    /** Build-up per pass, 0..1 (Opacity is the brush strength). */
    val flow: Float = 1f,
    val mode: HealBlend = HealBlend.NORMAL,
    /** Source transform: scale in %, rotation in degrees, flips. */
    val scaleX: Float = 100f, val scaleY: Float = 100f, val rotation: Float = 0f,
    val flipH: Boolean = false, val flipV: Boolean = false,
    /** Show the source over the image; [overlayClipped]: only inside the brush. */
    val overlay: Boolean = true, val overlayClipped: Boolean = false, val overlayOpacity: Float = 0.45f
)

enum class HealType { CONTENT_AWARE, PROXIMITY, CREATE_TEXTURE }
enum class HealBlend { NORMAL, REPLACE, MULTIPLY, SCREEN, DARKEN, LIGHTEN, COLOR, LUMINOSITY }

/** Spot Healing options (Photoshop's options bar). */
data class HealOptions(
    val type: HealType = HealType.CONTENT_AWARE,
    val mode: HealBlend = HealBlend.NORMAL,
    /** Brush edge, 0 (soft) .. 1 (hard). */
    val hardness: Float = 0.6f,
    val sampleAllLayers: Boolean = false
)

/** Patch tool options (Photoshop): Normal (Source / Destination, Transparent, Diffusion) or Content-Aware. */
data class PatchOptions(
    val destination: Boolean = false,
    val transparent: Boolean = false,
    /** 1..7: how far the colour blend reaches into the surroundings. */
    val diffusion: Int = 5,
    val contentAware: Boolean = false,
    /** 1..7: Content-Aware, how closely the source's structure is kept. */
    val structure: Int = 4,
    /** 0..10: Content-Aware, how much the colours adapt. */
    val color: Int = 5,
    val sampleAllLayers: Boolean = false
)

/**
 * Photoshop-style retouch brushes on a layer's own full-resolution pixels ([pix], ARGB, w x h).
 *
 * - Blur / Sharpen / Smudge build up with every dab, as in Photoshop.
 * - Dodge / Burn / Clone Stamp do not build up inside one stroke: each pixel gets at most the
 *   brush's strength per stroke (coverage), computed from the pixels as they were when the stroke
 *   started, so going over the same spot does not darken / duplicate it more and more.
 * - Patch replaces a selected area with texture from elsewhere and blends its colour seamlessly
 *   into the surroundings (membrane interpolation of the edge differences).
 *
 * Not thread-safe: use from one thread.
 */
class RetouchCanvas(val width: Int, val height: Int, val pix: IntArray) {

    // Pixels as they were at the start of the stroke, copied per 64 px tile on first change.
    private val tile = 64
    private val tilesX = (width + tile - 1) / tile
    // Per-tile stores as plain arrays (no hashing or boxing in the per-pixel loops); the tiles
    // touched by a stroke are listed so clearing them is cheap.
    private val tilesY = (height + tile - 1) / tile
    private val baseTiles = arrayOfNulls<IntArray>(tilesX * tilesY)
    private val coverage = arrayOfNulls<ByteArray>(tilesX * tilesY)
    private val usedTiles = IntArray(tilesX * tilesY)
    private var usedCount = 0
    /** Spare buffers from earlier strokes, reused instead of allocating new ones. */
    private val spareBase = ArrayDeque<IntArray>()
    private val spareCov = ArrayDeque<ByteArray>()

    private fun clearTiles() {
        for (k in 0 until usedCount) {
            val key = usedTiles[k]
            baseTiles[key]?.let { if (spareBase.size < 256) spareBase.addLast(it) }
            coverage[key]?.let { it.fill(0); if (spareCov.size < 256) spareCov.addLast(it) }
            baseTiles[key] = null; coverage[key] = null
        }
        usedCount = 0
    }

    private fun markUsed(key: Int) {
        if (baseTiles[key] == null && coverage[key] == null) usedTiles[usedCount++] = key
    }
    private var tool = RetouchTool.BLUR
    private var brush = RetouchBrush()
    private var cloneDx = 0f
    private var cloneDy = 0f
    /** Clone: local source position = (a·x + b·y + c, d·x + e·y + f) of the brush position. */
    private var cloneA = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
    /** Clone: pixels read instead of the layer (Sample: current & below / all layers). */
    private var cloneRef: IntArray? = null
    private var smudgeBuf: IntArray? = null
    private var smudgeR = 0
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var smX = Float.NaN
    private var smY = Float.NaN
    private var dabIndex = 0

    /** Selection (alpha bytes, row stride [selStride]) the current stroke stays inside; null = everywhere. */
    private var sel: ByteArray? = null
    private var selStride = width

    /** Selection weight at (x, y): 1 without a selection, the soft-edged mask value inside one. */
    private fun selAt(x: Int, y: Int): Float {
        val m = sel ?: return 1f
        return (m[y * selStride + x].toInt() and 255) / 255f
    }

    /**
     * Starts a stroke. With a [selection] (alpha bytes, row stride [selectionStride]) every tool
     * only changes pixels inside it, softly at its feathered edge, as in Photoshop.
     */
    fun beginStroke(
        tool: RetouchTool, brush: RetouchBrush, cloneOffsetX: Float = 0f, cloneOffsetY: Float = 0f,
        selection: ByteArray? = null, selectionStride: Int = width,
        /** Clone source mapping (6 values, see [cloneA]); null = the plain offset. */
        cloneTransform: FloatArray? = null, cloneSource: IntArray? = null
    ) {
        sel = selection; selStride = selectionStride
        this.tool = tool; this.brush = brush
        cloneDx = cloneOffsetX; cloneDy = cloneOffsetY
        cloneA = cloneTransform?.copyOf() ?: floatArrayOf(1f, 0f, cloneOffsetX, 0f, 1f, cloneOffsetY)
        cloneRef = cloneSource
        clearTiles()
        smudgeBuf = null
        lastX = Float.NaN; lastY = Float.NaN
        smX = Float.NaN; smY = Float.NaN
        dabIndex = 0
    }

    fun endStroke() {
        clearTiles(); smudgeBuf = null; sel = null
    }

    private fun tileKey(x: Int, y: Int) = (y / tile) * tilesX + (x / tile)

    private fun ensureBase(l: Int, t: Int, r: Int, b: Int) {
        var ty = t / tile
        while (ty * tile <= b) {
            var tx = l / tile
            while (tx * tile <= r) {
                val key = ty * tilesX + tx
                if (baseTiles[key] == null) {
                    val x0 = tx * tile; val y0 = ty * tile
                    val tw = min(tile, width - x0); val th = min(tile, height - y0)
                    val copy = spareBase.removeLastOrNull() ?: IntArray(tile * tile)
                    for (yy in 0 until th) System.arraycopy(pix, (y0 + yy) * width + x0, copy, yy * tile, tw)
                    markUsed(key)
                    baseTiles[key] = copy
                }
                tx++
            }
            ty++
        }
    }

    /** Pixel at the start of the stroke. */
    private fun base(x: Int, y: Int): Int {
        val t = baseTiles[tileKey(x, y)] ?: return pix[y * width + x]
        return t[(y % tile) * tile + (x % tile)]
    }

    private fun cover(x: Int, y: Int, value: Float): Float {
        val key = tileKey(x, y)
        val arr = coverage[key] ?: (spareCov.removeLastOrNull() ?: ByteArray(tile * tile)).also { markUsed(key); coverage[key] = it }
        val i = (y % tile) * tile + (x % tile)
        val old = (arr[i].toInt() and 255) / 255f
        if (value > old) { arr[i] = (value * 255f).roundToInt().coerceIn(0, 255).toByte(); return value }
        return old
    }

    private fun weight(d: Float, r: Float): Float {
        if (d >= r) return 0f
        val core = r * brush.hardness.coerceIn(0f, 0.98f)
        if (d <= core) return 1f
        val t = ((d - core) / (r - core)).coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }

    /**
     * Dabs along the polyline [pts] (x0, y0, x1, y1, ... in local pixels) with radius [r].
     * Returns the changed area, or null.
     */
    fun stroke(pts: FloatArray, r: Float): Rect? {
        if (pts.size < 2) return null
        val radius = r.coerceAtLeast(1f)
        val painting = tool == RetouchTool.BRUSH || tool == RetouchTool.ERASER
        val spacing = (radius * when {
            painting -> 2f * brush.brushSpacing.coerceIn(0.02f, 1f)
            tool == RetouchTool.SMUDGE || tool == RetouchTool.BLUR -> 0.15f
            else -> 0.25f
        }).coerceAtLeast(1f)
        var dirty: Rect? = null
        fun add(rr: Rect?) { if (rr != null) { if (dirty == null) dirty = Rect(rr) else dirty!!.union(rr) } }
        var i = 0
        while (i + 1 < pts.size) {
            var x = pts[i]; var y = pts[i + 1]
            if (painting && brush.brushSmoothing > 0f) {
                // Lazy-follow smoothing: the brush trails the finger a little for steady lines.
                if (smX.isNaN()) { smX = x; smY = y } else {
                    val k = 1f - brush.brushSmoothing.coerceIn(0f, 0.95f) * 0.9f
                    smX += (x - smX) * k; smY += (y - smY) * k
                }
                x = smX; y = smY
            }
            if (lastX.isNaN()) {
                add(dab(x, y, radius)); lastX = x; lastY = y
            } else {
                val dx = x - lastX; val dy = y - lastY
                val dist = sqrt(dx * dx + dy * dy)
                if (dist >= spacing) {
                    val n = (dist / spacing).toInt()
                    for (k in 1..n) {
                        val t = k * spacing / dist
                        add(dab(lastX + dx * t, lastY + dy * t, radius))
                    }
                    lastX += dx * (n * spacing / dist); lastY += dy * (n * spacing / dist)
                }
            }
            i += 2
        }
        return dirty
    }

    // Brush falloff by squared distance (no square root per pixel), rebuilt when size / hardness change.
    private val lut = FloatArray(1025)
    private var lutR = -1f
    private var lutHard = -1f
    private var invR2 = 0f

    private fun prepLut(r: Float) {
        if (r == lutR && brush.hardness == lutHard) return
        lutR = r; lutHard = brush.hardness
        invR2 = 1f / (r * r)
        for (i in 0..1024) lut[i] = weight(sqrt(i / 1024f) * r, r)
    }

    private fun wAt(x: Int, y: Int, cx: Float, cy: Float): Float {
        val dx = x + 0.5f - cx; val dy = y + 0.5f - cy
        val d2 = (dx * dx + dy * dy) * invR2
        if (d2 >= 1f) return 0f
        val w = lut[(d2 * 1024f).toInt()]
        return if (sel == null) w else w * selAt(x, y)
    }

    private fun dab(cx: Float, cy: Float, r: Float): Rect? {
        prepLut(r)
        val l = max(0, (cx - r).toInt()); val t = max(0, (cy - r).toInt())
        val rr = min(width - 1, (cx + r).toInt() + 1); val b = min(height - 1, (cy + r).toInt() + 1)
        if (l > rr || t > b) return null
        when (tool) {
            RetouchTool.DODGE, RetouchTool.BURN -> { ensureBase(l, t, rr, b); toneDab(cx, cy, r, l, t, rr, b) }
            RetouchTool.RED_EYE -> { ensureBase(l, t, rr, b); redEyeDab(cx, cy, r, l, t, rr, b) }
            RetouchTool.CLONE -> { ensureBase(l, t, rr, b); cloneDab(cx, cy, r, l, t, rr, b) }
            RetouchTool.BLUR, RetouchTool.SHARPEN -> filterDab(cx, cy, r, l, t, rr, b)
            RetouchTool.SMUDGE -> smudgeDab(cx, cy, r, l, t, rr, b)
            RetouchTool.BRUSH, RetouchTool.ERASER -> paintDab(cx, cy, r, l, t, rr, b)
            RetouchTool.PATCH, RetouchTool.FILL, RetouchTool.HEAL -> return null
        }
        return Rect(l, t, rr + 1, b + 1)
    }

    // --- Paint brush / eraser ----------------------------------------------------------------

    /** Stroke coverage that builds up by [add] per dab (flow) but never above [cap] (opacity). */
    private fun accumulate(x: Int, y: Int, add: Float, cap: Float): Float {
        val key = tileKey(x, y)
        val arr = coverage[key] ?: (spareCov.removeLastOrNull() ?: ByteArray(tile * tile)).also { markUsed(key); coverage[key] = it }
        val i = (y % tile) * tile + (x % tile)
        val old = (arr[i].toInt() and 255) / 255f
        if (old >= cap) return old
        val nv = min(cap, old + (1f - old) * add)
        arr[i] = (nv * 255f).roundToInt().coerceIn(0, 255).toByte()
        return nv
    }

    private fun hash(x: Int, y: Int, s: Int): Float {
        var h = x * 374761393 + y * 668265263 + s * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFFFF) / 16777215f
    }

    /** Tip shape weight at pixel (x, y) for a dab at (cx, cy). */
    private fun tipWeight(x: Int, y: Int, cx: Float, cy: Float, r: Float): Float = when (brush.brushTip) {
        BrushTip.ROUND -> wAt(x, y, cx, cy)
        BrushTip.CALLIGRAPHY -> {
            // A flat nib at 45°: thin one way, wide the other.
            val dx = x + 0.5f - cx; val dy = y + 0.5f - cy
            val u = (dx + dy) * 0.7071f; val v = (dy - dx) * 0.7071f
            weight(sqrt(u * u + (v / 0.28f) * (v / 0.28f)), r) * selAt(x, y)
        }
        BrushTip.SPRAY -> {
            val w = wAt(x, y, cx, cy)
            if (w > 0f && hash(x, y, dabIndex) < 0.07f + 0.1f * brush.hardness) selAt(x, y) else 0f
        }
        BrushTip.CHALK -> {
            // Fixed grain on the image: repeated dabs leave the gaps, like chalk on paper.
            val w = wAt(x, y, cx, cy)
            if (w <= 0f) 0f else w * (if (hash(x shr 1, y shr 1, 7) > 0.42f) 1f else 0.12f)
        }
    }

    private fun paintDab(cx: Float, cy: Float, r: Float, l: Int, t: Int, rr: Int, b: Int) {
        ensureBase(l, t, rr, b)
        dabIndex++
        val flow = brush.brushFlow.coerceIn(0.01f, 1f)
        val cap = brush.brushOpacity.coerceIn(0.01f, 1f)
        val erase = tool == RetouchTool.ERASER
        val color = brush.fillColor or (0xFF shl 24)
        for (y in t..b) for (x in l..rr) {
            val w = tipWeight(x, y, cx, cy, r)
            if (w <= 0f) continue
            val cov = accumulate(x, y, w * flow, cap)
            val c = base(x, y)
            pix[y * width + x] = if (erase) {
                val a = ((c ushr 24) * (1f - cov)).roundToInt()
                if (a <= 0) 0 else (a shl 24) or (c and 0xFFFFFF)
            } else over(c, color, cov)
        }
    }

    private fun rangeWeight(lum: Float): Float = when (brush.range) {
        ToneRange.SHADOWS -> (1f - lum) * (1f - lum)
        ToneRange.MIDTONES -> 4f * lum * (1f - lum)
        ToneRange.HIGHLIGHTS -> lum * lum
    }

    private fun toneDab(cx: Float, cy: Float, r: Float, l: Int, t: Int, rr: Int, b: Int) {
        val dodge = tool == RetouchTool.DODGE
        for (y in t..b) for (x in l..rr) {
            val w = wAt(x, y, cx, cy)
            if (w <= 0f) continue
            val cov = cover(x, y, w * brush.strength)
            val c = base(x, y)
            val a = c ushr 24
            if (a == 0) continue
            val rf = ((c shr 16) and 255) / 255f; val gf = ((c shr 8) and 255) / 255f; val bf = (c and 255) / 255f
            val lum = 0.299f * rf + 0.587f * gf + 0.114f * bf
            val k = 1.6f * cov * rangeWeight(lum)
            val gamma = if (dodge) 1f / (1f + k) else 1f + k
            val out = if (brush.protectTones) {
                // Change lightness only: scale towards the new luminance, keep hue and colourfulness.
                val nl = lum.coerceIn(1e-4f, 1f).pow(gamma)
                if (lum < 1e-4f) { val v = nl; pack(a, v, v, v) }
                else {
                    val s = nl / lum
                    var nr = rf * s; var ng = gf * s; var nb = bf * s
                    val mx = max(nr, max(ng, nb))
                    if (mx > 1f) {
                        // Over the top: blend towards white while keeping the luminance.
                        val over = (mx - 1f) / mx
                        nr = nr + (1f - nr) * over; ng = ng + (1f - ng) * over; nb = nb + (1f - nb) * over
                    }
                    pack(a, nr, ng, nb)
                }
            } else {
                pack(a, rf.pow(gamma), gf.pow(gamma), bf.pow(gamma))
            }
            pix[y * width + x] = out
        }
    }

    /**
     * Red eye: under the brush, only clearly red pixels change — to a dark neutral pupil (the
     * catch-light, skin and iris are not red enough to be touched). Works from the stroke's
     * original pixels, so going over it again does not darken it further. [RetouchBrush.strength]
     * is how dark the pupil becomes.
     */
    private fun redEyeDab(cx: Float, cy: Float, r: Float, l: Int, t: Int, rr: Int, b: Int) {
        val darken = 0.15f + 0.6f * (1f - brush.strength.coerceIn(0f, 1f))
        for (y in t..b) for (x in l..rr) {
            val w = wAt(x, y, cx, cy)
            if (w <= 0f) continue
            val c = base(x, y)
            val a = c ushr 24
            if (a == 0) continue
            val rf = ((c shr 16) and 255) / 255f; val gf = ((c shr 8) and 255) / 255f; val bf = (c and 255) / 255f
            val other = max(gf, bf)
            if (rf < 0.15f) continue
            val redness = (rf - other) / rf
            // Red eyes are far redder than skin or lips (skin ≈ 0.25, red pupils > 0.5).
            if (redness < 0.4f) continue
            val k = cover(x, y, w) * min(1f, (redness - 0.4f) / 0.2f)
            // The pupil keeps the shading of the green / blue channels, without the red.
            val v = (gf + bf) * 0.5f * darken
            pix[y * width + x] = pack(a, rf + (v - rf) * k, gf + (v - gf) * k, bf + (v - bf) * k)
        }
    }

    private fun cloneDab(cx: Float, cy: Float, r: Float, l: Int, t: Int, rr: Int, b: Int) {
        val op = brush.strength.coerceIn(0.01f, 1f)
        val o = brush.clone
        val flow = o.flow.coerceIn(0.01f, 1f)
        val a = cloneA
        val plain = a[0] == 1f && a[1] == 0f && a[3] == 0f && a[4] == 1f
        val ref = cloneRef
        for (y in t..b) for (x in l..rr) {
            val w = wAt(x, y, cx, cy)
            if (w <= 0f) continue
            val fx = a[0] * (x + 0.5f) + a[1] * (y + 0.5f) + a[2] - 0.5f
            val fy = a[3] * (x + 0.5f) + a[4] * (y + 0.5f) + a[5] - 0.5f
            if (fx < -0.5f || fy < -0.5f || fx > width - 0.5f || fy > height - 0.5f) continue
            val srcC = if (plain) {
                val sx = fx.roundToInt().coerceIn(0, width - 1); val sy = fy.roundToInt().coerceIn(0, height - 1)
                if (ref != null) ref[sy * width + sx] else base(sx, sy)
            } else sampleBilinear(fx, fy, ref)
            // Opacity caps the stroke; Flow builds up towards it with each pass.
            val cov = if (flow >= 0.999f) cover(x, y, w * op) else coverFlow(x, y, op, w * flow)
            val d = base(x, y)
            val target = if (o.mode == HealBlend.NORMAL || o.mode == HealBlend.REPLACE || (d ushr 24) == 0) srcC
                else (blendModes(d, srcC, o.mode) and 0x00FFFFFF) or (srcC and 0xFF000000.toInt())
            pix[y * width + x] = mix(d, target, cov)
        }
    }

    /** Source colour at a fractional position (scaled / rotated source), from the stroke start. */
    private fun sampleBilinear(fx: Float, fy: Float, ref: IntArray?): Int {
        val x0 = kotlin.math.floor(fx).toInt().coerceIn(0, width - 1); val y0 = kotlin.math.floor(fy).toInt().coerceIn(0, height - 1)
        val x1 = min(x0 + 1, width - 1); val y1 = min(y0 + 1, height - 1)
        val ax = (fx - x0).coerceIn(0f, 1f); val ay = (fy - y0).coerceIn(0f, 1f)
        fun at(x: Int, y: Int) = if (ref != null) ref[y * width + x] else base(x, y)
        return mix(mix(at(x0, y0), at(x1, y0), ax), mix(at(x0, y1), at(x1, y1), ax), ay)
    }

    /** Flow: each pass moves the coverage [step] of the way to the [cap]. */
    private fun coverFlow(x: Int, y: Int, cap: Float, step: Float): Float {
        val key = tileKey(x, y)
        val arr = coverage[key] ?: (spareCov.removeLastOrNull() ?: ByteArray(tile * tile)).also { markUsed(key); coverage[key] = it }
        val i = (y % tile) * tile + (x % tile)
        val old = (arr[i].toInt() and 255) / 255f
        val v = (old + (cap - old) * step.coerceIn(0f, 1f)).coerceAtMost(cap)
        if (v > old) { arr[i] = (v * 255f).roundToInt().coerceIn(0, 255).toByte(); return v }
        return old
    }

    // Summed-area tables reused between dabs (premultiplied channels, alpha).
    private var satA = LongArray(0); private var satR = LongArray(0); private var satG = LongArray(0); private var satB = LongArray(0)

    private fun filterDab(cx: Float, cy: Float, r: Float, l: Int, t: Int, rr: Int, b: Int) {
        val k = (r / 10f).roundToInt().coerceIn(1, 6)
        val sharpen = tool == RetouchTool.SHARPEN
        val kk = if (sharpen) 1 else k
        // Box sums from a summed-area table of the area (+kk margin) as it was before this dab:
        // a constant cost per pixel whatever the blur size.
        val l2 = max(0, l - kk); val t2 = max(0, t - kk); val r2 = min(width - 1, rr + kk); val b2 = min(height - 1, b + kk)
        val w2 = r2 - l2 + 1; val h2 = b2 - t2 + 1
        val sw = w2 + 1
        val need = sw * (h2 + 1)
        if (satA.size < need) { satA = LongArray(need); satR = LongArray(need); satG = LongArray(need); satB = LongArray(need) }
        val A = satA; val R = satR; val G = satG; val B = satB
        for (i in 0 until sw) { A[i] = 0; R[i] = 0; G[i] = 0; B[i] = 0 }
        for (yy in 0 until h2) {
            var ra = 0L; var rr0 = 0L; var rg = 0L; var rb = 0L
            val row = (t2 + yy) * width + l2
            val o = (yy + 1) * sw; val up = yy * sw
            A[o] = 0; R[o] = 0; G[o] = 0; B[o] = 0
            for (xx in 0 until w2) {
                val c = pix[row + xx]
                val a = (c ushr 24).toLong()
                ra += a; rr0 += ((c shr 16) and 255) * a; rg += ((c shr 8) and 255) * a; rb += (c and 255) * a
                val j = o + xx + 1; val ju = up + xx + 1
                A[j] = A[ju] + ra; R[j] = R[ju] + rr0; G[j] = G[ju] + rg; B[j] = B[ju] + rb
            }
        }
        val s = brush.strength
        // The dab writes into pix while reading sums of the old pixels: keep the old centre row values.
        for (y in t..b) for (x in l..rr) {
            val wgt = wAt(x, y, cx, cy)
            if (wgt <= 0f) continue
            val x0 = max(l2, x - kk) - l2; val x1 = min(r2, x + kk) - l2 + 1
            val y0 = max(t2, y - kk) - t2; val y1 = min(b2, y + kk) - t2 + 1
            val i11 = y1 * sw + x1; val i01 = y0 * sw + x1; val i10 = y1 * sw + x0; val i00 = y0 * sw + x0
            val sa = A[i11] - A[i01] - A[i10] + A[i00]
            if (sa <= 0L) continue
            val n = (x1 - x0) * (y1 - y0)
            val br = ((R[i11] - R[i01] - R[i10] + R[i00]) / sa).toInt()
            val bg = ((G[i11] - G[i01] - G[i10] + G[i00]) / sa).toInt()
            val bb = ((B[i11] - B[i01] - B[i10] + B[i00]) / sa).toInt()
            val ba = (sa / n).toInt().coerceIn(0, 255)
            val i = y * width + x
            val cur = pix[i]
            if (sharpen) {
                val amt = 0.9f * s * wgt
                val cr = (cur shr 16) and 255; val cg = (cur shr 8) and 255; val cb = cur and 255
                val nr = (cr + (cr - br) * amt).roundToInt().coerceIn(0, 255)
                val ng = (cg + (cg - bg) * amt).roundToInt().coerceIn(0, 255)
                val nb = (cb + (cb - bb) * amt).roundToInt().coerceIn(0, 255)
                pix[i] = (cur and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
            } else {
                pix[i] = mix(cur, (ba shl 24) or (br.coerceIn(0, 255) shl 16) or (bg.coerceIn(0, 255) shl 8) or bb.coerceIn(0, 255), 0.65f * s * wgt)
            }
        }
    }

    private fun smudgeDab(cx: Float, cy: Float, r: Float, l: Int, t: Int, rr: Int, b: Int) {
        val ir = r.roundToInt().coerceAtLeast(1)
        val size = 2 * ir + 1
        val icx = cx.roundToInt(); val icy = cy.roundToInt()
        var buf = smudgeBuf
        if (buf == null || smudgeR != ir) {
            // Pick up the paint under the brush at the start of the stroke.
            buf = IntArray(size * size) { j ->
                val x = (icx - ir + j % size).coerceIn(0, width - 1); val y = (icy - ir + j / size).coerceIn(0, height - 1)
                pix[y * width + x]
            }
            smudgeBuf = buf; smudgeR = ir
            return
        }
        val s = brush.strength.coerceIn(0.01f, 0.98f)
        for (y in t..b) for (x in l..rr) {
            val w = wAt(x, y, cx, cy)
            if (w <= 0f) continue
            val bx = x - icx + ir; val by = y - icy + ir
            if (bx < 0 || by < 0 || bx >= size || by >= size) continue
            val j = by * size + bx
            val i = y * width + x
            val before = pix[i]
            pix[i] = mix(before, buf[j], s * w)
            // The brush slowly takes on the colour it passes over (less at high strength).
            buf[j] = mix(buf[j], before, (1f - s) * w)
        }
    }

    // --- Patch -------------------------------------------------------------------------------

    /** The last [patch] took part of its source from beyond the picture's edge. */
    var lastPatchClipped: Boolean = false
        private set

    /**
     * Patch (Photoshop): replaces the area selected in [mask] (alpha bytes, w x h, row stride
     * [maskStride]) with the pixels found [ox], [oy] away (Source), or copies the selected pixels
     * there (Destination), and blends their colour into the surroundings so no seam shows.
     * [ref] (same size as [pix]) is read instead of the layer's pixels: "Sample All Layers", the
     * result then going into the layer. Returns the changed area, or null when nothing is selected.
     */
    fun patch(
        mask: ByteArray, maskStride: Int, ox: Int, oy: Int, hint: Rect? = null,
        opts: PatchOptions = PatchOptions(), ref: IntArray? = null
    ): Rect? {
        var l0 = width; var t0 = height; var r0 = -1; var b0 = -1
        // [hint]: the mask is known to lie inside it (no full-image scan).
        val sy0 = hint?.top?.coerceIn(0, height) ?: 0; val sy1 = hint?.bottom?.coerceIn(0, height) ?: height
        val sx0 = hint?.left?.coerceIn(0, width) ?: 0; val sx1 = hint?.right?.coerceIn(0, width) ?: width
        for (y in sy0 until sy1) {
            val row = y * maskStride
            for (x in sx0 until sx1) if ((mask[row + x].toInt() and 255) > 8) {
                if (x < l0) l0 = x; if (x > r0) r0 = x; if (y < t0) t0 = y; if (y > b0) b0 = y
            }
        }
        if (r0 < 0) return null
        // Destination: the selection moves to where it is dragged and takes the pixels it left,
        // i.e. Source mode on the moved selection with the opposite offset.
        val mdx = if (opts.destination) ox else 0; val mdy = if (opts.destination) oy else 0
        val sox = if (opts.destination) -ox else ox; val soy = if (opts.destination) -oy else oy
        fun maskAt(x: Int, y: Int): Int {
            val mx = x - mdx; val my = y - mdy
            if (mx < 0 || my < 0 || mx >= width || my >= height) return 0
            return mask[my * maskStride + mx].toInt() and 255
        }
        val l = max(0, l0 + mdx); val t = max(0, t0 + mdy); val r = min(width - 1, r0 + mdx); val b = min(height - 1, b0 + mdy)
        if (l > r || t > b) return null
        fun base(i: Int) = ref?.get(i) ?: pix[i]
        val extent = max(r - l, b - t).coerceAtLeast(1)
        // Part of the source beyond the picture: its edge pixels repeat there.
        lastPatchClipped = l + sox < 0 || t + soy < 0 || r + sox >= width || b + soy >= height
        if (opts.contentAware) return contentAwarePatch(::maskAt, l, t, r, b, sox, soy, opts, ref)

        // Grid over the area plus a margin of known pixels, at most ~200 cells per side.
        val diffusion = opts.diffusion.coerceIn(1, 7)
        val margin = max(4, (extent * (0.06f + 0.01f * diffusion)).toInt())
        val gl = max(0, l - margin); val gt = max(0, t - margin); val gr = min(width - 1, r + margin); val gb = min(height - 1, b + margin)
        val bw = gr - gl + 1; val bh = gb - gt + 1
        val cell = max(1, (max(bw, bh) + 199) / 200)
        val gw = (bw + cell - 1) / cell; val gh = (bh + cell - 1) / cell
        fun srcAt(x: Int, y: Int): Int = base((y + soy).coerceIn(0, height - 1) * width + (x + sox).coerceIn(0, width - 1))
        // Edge differences (destination - source) on cells outside the selection; unknown inside.
        val known = BooleanArray(gw * gh)
        val dr = FloatArray(gw * gh); val dg = FloatArray(gw * gh); val db = FloatArray(gw * gh)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var inside = false
            var ar = 0f; var ag = 0f; var ab = 0f; var n = 0
            for (yy in gt + gy * cell until min(gb + 1, gt + (gy + 1) * cell)) for (xx in gl + gx * cell until min(gr + 1, gl + (gx + 1) * cell)) {
                if (maskAt(xx, yy) > 8) inside = true
                val d = base(yy * width + xx); val s = srcAt(xx, yy)
                ar += ((d shr 16) and 255) - ((s shr 16) and 255)
                ag += ((d shr 8) and 255) - ((s shr 8) and 255)
                ab += (d and 255) - (s and 255); n++
            }
            val g = gy * gw + gx
            if (!inside && n > 0) { known[g] = true; dr[g] = ar / n; dg[g] = ag / n; db[g] = ab / n }
        }
        // Smooth colour membrane over the unknown cells (coarse-to-fine, so large areas converge).
        solveMembrane(known, arrayOf(dr, dg, db), gw, gh)

        // Soft edge: Diffusion widens the blend into the surroundings.
        val m = FloatArray(bw * bh)
        for (y in gt..gb) for (x in gl..gr) m[(y - gt) * bw + (x - gl)] = maskAt(x, y) / 255f
        val sigma = (diffusion - 1) / 6f * extent * 0.015f
        val soft = if (sigma >= 0.6f) FloatArray(bw * bh).also { ArtFilters.blur(m, it, bw, bh, sigma) }.also { o ->
            // The selection itself stays fully replaced; only the outside gets the gradual blend.
            for (k in o.indices) o[k] = max(o[k], m[k]).let { v -> if (m[k] >= 0.99f) 1f else v }
        } else m

        // Source + interpolated difference.
        val pr = FloatArray(bw * bh); val pg = FloatArray(bw * bh); val pb = FloatArray(bw * bh)
        for (y in gt..gb) for (x in gl..gr) {
            val k = (y - gt) * bw + (x - gl)
            val fx = ((x - gl) / cell.toFloat() - 0.5f).coerceIn(0f, (gw - 1).toFloat())
            val fy = ((y - gt) / cell.toFloat() - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val x0 = fx.toInt(); val y0 = fy.toInt(); val x1 = min(x0 + 1, gw - 1); val y1 = min(y0 + 1, gh - 1)
            val ax = fx - x0; val ay = fy - y0
            fun bil(a: FloatArray) = (a[y0 * gw + x0] * (1 - ax) + a[y0 * gw + x1] * ax) * (1 - ay) + (a[y1 * gw + x0] * (1 - ax) + a[y1 * gw + x1] * ax) * ay
            val s = srcAt(x, y)
            pr[k] = ((s shr 16) and 255) + bil(dr); pg[k] = ((s shr 8) and 255) + bil(dg); pb[k] = (s and 255) + bil(db)
        }
        if (opts.transparent) {
            // Transparent: only the source's texture (detail) goes in, over the destination's own
            // tones and colours.
            val dR = FloatArray(bw * bh); val dG = FloatArray(bw * bh); val dB = FloatArray(bw * bh)
            for (y in gt..gb) for (x in gl..gr) {
                val c = base(y * width + x); val k = (y - gt) * bw + (x - gl)
                dR[k] = ((c shr 16) and 255).toFloat(); dG[k] = ((c shr 8) and 255).toFloat(); dB[k] = (c and 255).toFloat()
            }
            val sg = max(1.5f, extent * 0.03f)
            for ((pa, da) in listOf(pr to dR, pg to dG, pb to dB)) {
                val lp = FloatArray(bw * bh); val ld = FloatArray(bw * bh)
                ArtFilters.blur(pa, lp, bw, bh, sg); ArtFilters.blur(da, ld, bw, bh, sg)
                for (k in pa.indices) pa[k] = ld[k] + (pa[k] - lp[k])
            }
        }
        val out = IntArray(bw * bh)
        for (y in gt..gb) for (x in gl..gr) {
            val k = (y - gt) * bw + (x - gl)
            val i = y * width + x
            val w = soft[k]
            if (w <= 0f) { out[k] = pix[i]; continue }
            val patched = pack(base(i) ushr 24, pr[k] / 255f, pg[k] / 255f, pb[k] / 255f)
            out[k] = mix(pix[i], patched, w)
        }
        for (y in gt..gb) System.arraycopy(out, (y - gt) * bw, pix, y * width + gl, bw)
        return Rect(gl, gt, gr + 1, gb + 1)
    }

    /**
     * Content-Aware patch: the hole is synthesised from texture near the source (Structure: how
     * close to it), then blended in (Color: how much the colours adapt).
     */
    private fun contentAwarePatch(
        maskAt: (Int, Int) -> Int, l: Int, t: Int, r: Int, b: Int, sox: Int, soy: Int,
        opts: PatchOptions, ref: IntArray?
    ): Rect? {
        val ext = max(r - l, b - t).coerceAtLeast(1)
        // Source window: tight at Structure 7, wide at 1.
        val grow = (ext * (0.1f + 0.15f * (7 - opts.structure.coerceIn(1, 7)))).toInt()
        val sl = max(0, l + sox - grow); val st = max(0, t + soy - grow)
        val sr = min(width - 1, r + sox + grow); val sb = min(height - 1, b + soy + grow)
        val pad = max(8, (ext * 0.15f).toInt())
        val cl = max(0, min(l, sl) - pad); val ct = max(0, min(t, st) - pad)
        val cr = min(width - 1, max(r, sr) + pad); val cb = min(height - 1, max(b, sb) + pad)
        val cw = cr - cl + 1; val ch = cb - ct + 1
        val crop = IntArray(cw * ch)
        val maskPx = IntArray(cw * ch)
        val protect = IntArray(cw * ch)
        for (y in ct..cb) for (x in cl..cr) {
            val k = (y - ct) * cw + (x - cl)
            val i = y * width + x
            crop[k] = (ref?.get(i) ?: pix[i]) or 0xFF000000.toInt()
            val mv = maskAt(x, y)
            maskPx[k] = mv shl 24
            // Texture may only come from the source window.
            if (x < sl || x > sr || y < st || y > sb || mv > 8) protect[k] = 0xFF000000.toInt()
        }
        val src = android.graphics.Bitmap.createBitmap(crop, cw, ch, android.graphics.Bitmap.Config.ARGB_8888)
        val mk = android.graphics.Bitmap.createBitmap(maskPx, cw, ch, android.graphics.Bitmap.Config.ARGB_8888)
        val pr = android.graphics.Bitmap.createBitmap(protect, cw, ch, android.graphics.Bitmap.Config.ARGB_8888)
        val color = opts.color.coerceIn(0, 10)
        val filled = InpaintEngine.inpaint(
            src, mk, smartEdgeSnap = false, seamlessBlend = color > 0,
            featherPx = (1 + color * ext / 400).coerceIn(1, 24), protectMask = pr
        )
        val res = IntArray(cw * ch)
        filled.getPixels(res, 0, cw, 0, 0, cw, ch)
        listOf(src, mk, pr, filled).forEach { if (!it.isRecycled) it.recycle() }
        for (y in ct..cb) for (x in cl..cr) {
            val w = maskAt(x, y) / 255f
            if (w <= 0f) continue
            val i = y * width + x
            val c = res[(y - ct) * cw + (x - cl)]
            pix[i] = mix(pix[i], (c and 0x00FFFFFF) or ((ref?.get(i) ?: pix[i]).let { o -> if (ref != null) 0xFF000000.toInt() else o and 0xFF000000.toInt() }), w)
        }
        return Rect(l, t, r + 1, b + 1)
    }

    /**
     * Fills the cells that are not [known] with a smooth (harmonic) interpolation of the known
     * ones, for each array in [ch]. Solved coarse-to-fine: a coarse grid gives the large-scale
     * shape, which the finer grids only refine, so big areas converge instead of staying flat.
     */
    private fun solveMembrane(known: BooleanArray, ch: Array<FloatArray>, gw: Int, gh: Int) {
        var any = false
        for (k in known.indices) if (known[k]) { any = true; break }
        if (!any) return
        if (gw > 12 || gh > 12) {
            val cw = (gw + 1) / 2; val chh = (gh + 1) / 2
            val ck = BooleanArray(cw * chh)
            val cv = Array(ch.size) { FloatArray(cw * chh) }
            for (cy in 0 until chh) for (cx in 0 until cw) {
                var n = 0
                val acc = FloatArray(ch.size)
                for (dy in 0..1) for (dx in 0..1) {
                    val x = cx * 2 + dx; val y = cy * 2 + dy
                    if (x >= gw || y >= gh) continue
                    val g = y * gw + x
                    if (known[g]) { n++; for (c in ch.indices) acc[c] += ch[c][g] }
                }
                if (n > 0) { ck[cy * cw + cx] = true; for (c in ch.indices) cv[c][cy * cw + cx] = acc[c] / n }
            }
            solveMembrane(ck, cv, cw, chh)
            // Start the unknown fine cells from the coarse solution.
            for (y in 0 until gh) for (x in 0 until gw) {
                val g = y * gw + x
                if (known[g]) continue
                val c = (y / 2) * cw + (x / 2)
                for (k in ch.indices) ch[k][g] = cv[k][c]
            }
        } else {
            var n = 0; val acc = FloatArray(ch.size)
            for (g in known.indices) if (known[g]) { n++; for (c in ch.indices) acc[c] += ch[c][g] }
            for (g in known.indices) if (!known[g]) for (c in ch.indices) ch[c][g] = acc[c] / n
        }
        // Over-relaxed Gauss-Seidel on this level.
        val omega = 1.85f
        val iters = if (gw > 12 || gh > 12) 60 else 300
        repeat(iters) {
            for (y in 0 until gh) for (x in 0 until gw) {
                val g = y * gw + x
                if (known[g]) continue
                var nn = 0
                for (c in ch.indices) {
                    val a = ch[c]
                    var s = 0f; nn = 0
                    if (x > 0) { s += a[g - 1]; nn++ }
                    if (x < gw - 1) { s += a[g + 1]; nn++ }
                    if (y > 0) { s += a[g - gw]; nn++ }
                    if (y < gh - 1) { s += a[g + gw]; nn++ }
                    if (nn > 0) a[g] += omega * (s / nn - a[g])
                }
            }
        }
    }

    // --- Spot Healing ---------------------------------------------------------------------------

    /**
     * Photoshop's Spot Healing Brush: the area painted along [pts] (x0, y0, x1, y1, ... local
     * pixels) with radius [r] is healed by [opts]'s type:
     * - Content-Aware: synthesised from the surroundings (best for larger spots and lines);
     * - Proximity Match: texture from the best-matching clean area next to it, per part of a long
     *   stroke, colour blended seamlessly;
     * - Create Texture: the surroundings' colours with the area's own fine grain, blemish removed.
     * Then blended with the mode (Normal, Replace, Multiply, …). [ref] is read instead of the
     * layer (Sample All Layers). Returns the changed area, or null.
     */
    fun heal(
        pts: FloatArray, r: Float, selection: ByteArray? = null, selectionStride: Int = width,
        opts: HealOptions = HealOptions(type = HealType.PROXIMITY), ref: IntArray? = null
    ): Rect? {
        if (pts.size < 2) return null
        val rad = r.coerceAtLeast(1.5f)
        // Dabs every third of the radius along the path.
        val dabs = ArrayList<Float>()
        var i = 0
        while (i + 1 < pts.size) {
            val x = pts[i]; val y = pts[i + 1]
            if (dabs.isEmpty()) { dabs.add(x); dabs.add(y) } else {
                val px = dabs[dabs.size - 2]; val py = dabs[dabs.size - 1]
                val d = sqrt((x - px) * (x - px) + (y - py) * (y - py))
                val n = (d / (rad / 3f)).toInt()
                for (k in 1..n) { dabs.add(px + (x - px) * k / n); dabs.add(py + (y - py) * k / n) }
                if (n == 0 && d > 0.5f) { dabs.add(x); dabs.add(y) }
            }
            i += 2
        }
        // Brush edge: Replace keeps a hard edge (grain kept up to it), otherwise by hardness.
        val hard = opts.mode == HealBlend.REPLACE
        val h = opts.hardness.coerceIn(0f, 1f)
        val inner = if (hard) rad else rad * (0.55f + 0.4f * h)
        val outer = if (hard) rad + 1f else rad * (1.3f - 0.18f * h)
        var l = width; var t = height; var rr = -1; var b = -1
        var k = 0
        while (k < dabs.size) {
            l = min(l, (dabs[k] - outer).toInt()); rr = max(rr, (dabs[k] + outer).toInt() + 1)
            t = min(t, (dabs[k + 1] - outer).toInt()); b = max(b, (dabs[k + 1] + outer).toInt() + 1)
            k += 2
        }
        l = max(0, l); t = max(0, t); rr = min(width - 1, rr); b = min(height - 1, b)
        if (l > rr || t > b) return null
        val bw = rr - l + 1; val bh = b - t + 1
        fun dabMask(from: Int, to: Int): ByteArray {
            val m = ByteArray(bw * bh)
            var q = from
            while (q < to) {
                val cx = dabs[q]; val cy = dabs[q + 1]
                val x0 = max(l, (cx - outer).toInt()); val x1 = min(rr, (cx + outer).toInt() + 1)
                val y0 = max(t, (cy - outer).toInt()); val y1 = min(b, (cy + outer).toInt() + 1)
                for (y in y0..y1) for (x in x0..x1) {
                    val dx = x + 0.5f - cx; val dy = y + 0.5f - cy
                    val d = sqrt(dx * dx + dy * dy)
                    val v = when { d <= inner -> 255; d >= outer -> 0; else -> (255 * (outer - d) / (outer - inner)).toInt() }
                    val j = (y - t) * bw + (x - l)
                    if (v > (m[j].toInt() and 255)) m[j] = v.toByte()
                }
                q += 2
            }
            // Only inside the selection (softly at its edge).
            if (selection != null) for (y in 0 until bh) for (x in 0 until bw) {
                val j = y * bw + x
                val v = m[j].toInt() and 255
                if (v == 0) continue
                m[j] = (v * (selection[(y + t) * selectionStride + x + l].toInt() and 255) / 255).toByte()
            }
            return m
        }
        val m = dabMask(0, dabs.size)
        if (m.none { (it.toInt() and 255) > 8 }) return null
        // Original pixels, for the blend modes.
        val orig = IntArray(bw * bh)
        for (y in 0 until bh) System.arraycopy(pix, (y + t) * width + l, orig, y * bw, bw)
        val src = ref ?: pix

        val changed: Rect? = when (opts.type) {
            HealType.CONTENT_AWARE -> contentAwareHeal(m, l, t, bw, bh, rad, ref)
            HealType.CREATE_TEXTURE -> createTexture(m, l, t, bw, bh, rad, ref)
            HealType.PROXIMITY -> {
                // Long strokes heal part by part, each from its own best source (a line crosses
                // different surroundings along its length).
                val chunkLen = rad * 5f
                val parts = ArrayList<Pair<Int, Int>>()
                var start = 0; var len = 0f; var q = 2
                while (q < dabs.size) {
                    len += sqrt((dabs[q] - dabs[q - 2]).let { it * it } + (dabs[q + 1] - dabs[q - 1]).let { it * it })
                    if (len >= chunkLen) { parts.add(start to q + 2); start = max(0, q - 2); len = 0f }
                    q += 2
                }
                if (start < dabs.size) parts.add(start to dabs.size)
                val full = ByteArray(width * height)
                var any: Rect? = null
                for ((from, to) in parts) {
                    val pm = if (parts.size == 1) m else dabMask(from, to)
                    // The part's own bounds: the source is searched at distances of its own size.
                    var px0 = bw; var py0 = bh; var px1 = -1; var py1 = -1
                    for (y in 0 until bh) for (x in 0 until bw) if ((pm[y * bw + x].toInt() and 255) > 8) {
                        if (x < px0) px0 = x; if (x > px1) px1 = x; if (y < py0) py0 = y; if (y > py1) py1 = y
                    }
                    if (px1 < 0) continue
                    val sw = px1 - px0 + 1; val sh = py1 - py0 + 1
                    val sub = ByteArray(sw * sh)
                    for (y in 0 until sh) System.arraycopy(pm, (y + py0) * bw + px0, sub, y * sw, sw)
                    val off = bestSource(sub, l + px0, t + py0, sw, sh, rad, src) ?: continue
                    for (y in 0 until bh) System.arraycopy(pm, y * bw, full, (y + t) * width + l, bw)
                    patch(full, width, off.first, off.second, Rect(l, t, rr + 1, b + 1), PatchOptions(diffusion = 1), ref)
                        ?.let { any = any?.apply { union(it) } ?: Rect(it) }
                    for (y in 0 until bh) java.util.Arrays.fill(full, (y + t) * width + l, (y + t) * width + l + bw, 0)
                }
                any
            }
        }
        if (changed == null) return null
        if (opts.mode != HealBlend.NORMAL && opts.mode != HealBlend.REPLACE) {
            for (y in 0 until bh) for (x in 0 until bw) {
                val j = y * bw + x
                if ((m[j].toInt() and 255) == 0) continue
                val ii = (y + t) * width + x + l
                pix[ii] = blendModes(orig[j], pix[ii], opts.mode)
            }
        }
        return Rect(l, t, rr + 1, b + 1).apply { union(changed) }
    }

    /** Content-Aware heal: the painted area is synthesised from texture around it. */
    private fun contentAwareHeal(m: ByteArray, l: Int, t: Int, bw: Int, bh: Int, rad: Float, ref: IntArray?): Rect? {
        val pad = max(24, (max(bw, bh) * 0.8f + rad * 3f).toInt())
        val cl = max(0, l - pad); val ct = max(0, t - pad)
        val cr = min(width - 1, l + bw - 1 + pad); val cb = min(height - 1, t + bh - 1 + pad)
        val cw = cr - cl + 1; val ch = cb - ct + 1
        val crop = IntArray(cw * ch); val mk = IntArray(cw * ch)
        for (y in ct..cb) for (x in cl..cr) {
            val i = y * width + x
            crop[(y - ct) * cw + (x - cl)] = (ref?.get(i) ?: pix[i]) or 0xFF000000.toInt()
        }
        for (y in 0 until bh) for (x in 0 until bw) {
            val v = m[y * bw + x].toInt() and 255
            if (v > 0) mk[(y + t - ct) * cw + (x + l - cl)] = v shl 24
        }
        val sb = Bitmap.createBitmap(crop, cw, ch, Bitmap.Config.ARGB_8888)
        val mb = Bitmap.createBitmap(mk, cw, ch, Bitmap.Config.ARGB_8888)
        val filled = InpaintEngine.inpaint(sb, mb, smartEdgeSnap = false, seamlessBlend = true, featherPx = max(2, (rad * 0.2f).toInt()))
        val res = IntArray(cw * ch)
        filled.getPixels(res, 0, cw, 0, 0, cw, ch)
        listOf(sb, mb, filled).forEach { if (!it.isRecycled) it.recycle() }
        for (y in 0 until bh) for (x in 0 until bw) {
            val w = (m[y * bw + x].toInt() and 255) / 255f
            if (w <= 0f) continue
            val i = (y + t) * width + x + l
            val c = res[(y + t - ct) * cw + (x + l - cl)]
            val a = if (ref != null) 0xFF000000.toInt() else pix[i] and 0xFF000000.toInt()
            pix[i] = mix(pix[i], (c and 0x00FFFFFF) or a, w)
        }
        return Rect(l, t, l + bw, t + bh)
    }

    /**
     * Create Texture: the colours come smoothly from the surroundings, and the area keeps its own
     * fine grain (with the blemish's larger features taken out), so skin or film grain continues.
     */
    private fun createTexture(m: ByteArray, l: Int, t: Int, bw: Int, bh: Int, rad: Float, ref: IntArray?): Rect? {
        val margin = max(3, (rad * 0.6f).toInt())
        val gl = max(0, l - margin); val gt = max(0, t - margin)
        val gr = min(width - 1, l + bw - 1 + margin); val gb = min(height - 1, t + bh - 1 + margin)
        val w = gr - gl + 1; val h = gb - gt + 1
        fun mv(x: Int, y: Int): Int { val mx = x - l; val my = y - t; return if (mx in 0 until bw && my in 0 until bh) m[my * bw + mx].toInt() and 255 else 0 }
        fun base(i: Int) = ref?.get(i) ?: pix[i]
        val cell = max(1, (max(w, h) + 159) / 160)
        val gw = (w + cell - 1) / cell; val gh = (h + cell - 1) / cell
        val known = BooleanArray(gw * gh)
        val cr = FloatArray(gw * gh); val cg = FloatArray(gw * gh); val cb = FloatArray(gw * gh)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var inside = false; var ar = 0f; var ag = 0f; var ab = 0f; var n = 0
            for (yy in gt + gy * cell until min(gb + 1, gt + (gy + 1) * cell)) for (xx in gl + gx * cell until min(gr + 1, gl + (gx + 1) * cell)) {
                if (mv(xx, yy) > 4) inside = true
                val c = base(yy * width + xx)
                ar += (c shr 16) and 255; ag += (c shr 8) and 255; ab += c and 255; n++
            }
            val g = gy * gw + gx
            if (!inside && n > 0) { known[g] = true; cr[g] = ar / n; cg[g] = ag / n; cb[g] = ab / n }
        }
        if (known.none { it }) return null
        solveMembrane(known, arrayOf(cr, cg, cb), gw, gh)
        // Fine grain of the area itself: high-pass, limited to the surroundings' own grain strength.
        val chans = Array(3) { FloatArray(w * h) }
        for (y in gt..gb) for (x in gl..gr) {
            val c = base(y * width + x); val k = (y - gt) * w + (x - gl)
            chans[0][k] = ((c shr 16) and 255).toFloat(); chans[1][k] = ((c shr 8) and 255).toFloat(); chans[2][k] = (c and 255).toFloat()
        }
        val sigma = max(1f, rad * 0.12f)
        val hp = Array(3) { ci -> FloatArray(w * h).also { lp -> ArtFilters.blur(chans[ci], lp, w, h, sigma); for (q in lp.indices) lp[q] = chans[ci][q] - lp[q] } }
        var ringVar = 0f; var ringN = 0
        for (y in gt..gb) for (x in gl..gr) if (mv(x, y) == 0) { val k = (y - gt) * w + (x - gl); ringVar += hp[0][k] * hp[0][k] + hp[1][k] * hp[1][k] + hp[2][k] * hp[2][k]; ringN += 3 }
        val lim = 1.5f * sqrt(if (ringN > 0) ringVar / ringN else 25f).coerceAtLeast(2f)
        for (y in gt..gb) for (x in gl..gr) {
            val wv = mv(x, y) / 255f
            if (wv <= 0f) continue
            val k = (y - gt) * w + (x - gl)
            val fx = ((x - gl) / cell.toFloat() - 0.5f).coerceIn(0f, (gw - 1).toFloat())
            val fy = ((y - gt) / cell.toFloat() - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val x0 = fx.toInt(); val y0 = fy.toInt(); val x1 = min(x0 + 1, gw - 1); val y1 = min(y0 + 1, gh - 1)
            val ax = fx - x0; val ay = fy - y0
            fun bil(a: FloatArray) = (a[y0 * gw + x0] * (1 - ax) + a[y0 * gw + x1] * ax) * (1 - ay) + (a[y1 * gw + x0] * (1 - ax) + a[y1 * gw + x1] * ax) * ay
            val i = y * width + x
            val a = if (ref != null) 255 else pix[i] ushr 24
            val c = pack(a,
                (bil(cr) + hp[0][k].coerceIn(-lim, lim)) / 255f,
                (bil(cg) + hp[1][k].coerceIn(-lim, lim)) / 255f,
                (bil(cb) + hp[2][k].coerceIn(-lim, lim)) / 255f)
            pix[i] = mix(pix[i], c, wv)
        }
        return Rect(gl, gt, gr + 1, gb + 1)
    }

    /** The healed pixel [hv] over the original [o] with a Photoshop blend mode. */
    internal fun blendModes(o: Int, hv: Int, mode: HealBlend): Int {
        val or_ = (o shr 16) and 255; val og = (o shr 8) and 255; val ob = o and 255
        val hr = (hv shr 16) and 255; val hg = (hv shr 8) and 255; val hb = hv and 255
        fun lum(r: Int, g: Int, b: Int) = 0.3f * r + 0.59f * g + 0.11f * b
        val (r, g, b) = when (mode) {
            HealBlend.MULTIPLY -> Triple(or_ * hr / 255, og * hg / 255, ob * hb / 255)
            HealBlend.SCREEN -> Triple(255 - (255 - or_) * (255 - hr) / 255, 255 - (255 - og) * (255 - hg) / 255, 255 - (255 - ob) * (255 - hb) / 255)
            HealBlend.DARKEN -> Triple(min(or_, hr), min(og, hg), min(ob, hb))
            HealBlend.LIGHTEN -> Triple(max(or_, hr), max(og, hg), max(ob, hb))
            HealBlend.COLOR -> { val d = lum(or_, og, ob) - lum(hr, hg, hb); Triple((hr + d).roundToInt(), (hg + d).roundToInt(), (hb + d).roundToInt()) }
            HealBlend.LUMINOSITY -> { val d = lum(hr, hg, hb) - lum(or_, og, ob); Triple((or_ + d).roundToInt(), (og + d).roundToInt(), (ob + d).roundToInt()) }
            else -> Triple(hr, hg, hb)
        }
        return (hv and 0xFF000000.toInt()) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    /**
     * Offset of the clean area to copy for the painted area [m] (bw x bh at l, t): among
     * candidates around it, the one whose surroundings match the painted area's surroundings best
     * and whose own pixels are even (no other blemish copied in).
     */
    internal fun bestSource(m: ByteArray, l: Int, t: Int, bw: Int, bh: Int, rad: Float, src: IntArray = pix): Pair<Int, Int>? {
        val ring = max(2, (rad * 0.6f).toInt())
        // Ring pixels (just outside the painted area) and inner pixels, sampled.
        val ringPts = ArrayList<Int>(); val innerPts = ArrayList<Int>()
        val step = max(1, (max(bw, bh) / 48))
        for (y in -ring until bh + ring step step) for (x in -ring until bw + ring step step) {
            val gx = l + x; val gy = t + y
            if (gx !in 0 until width || gy !in 0 until height) continue
            val inside = x in 0 until bw && y in 0 until bh && (m[y * bw + x].toInt() and 255) > 8
            if (inside) { innerPts.add(gy * width + gx); continue }
            // Within `ring` px of the painted area?
            var near = false
            var yy = max(0, y - ring)
            while (!near && yy <= min(bh - 1, y + ring)) {
                var xx = max(0, x - ring)
                while (xx <= min(bw - 1, x + ring)) { if ((m[yy * bw + xx].toInt() and 255) > 8) { near = true; break }; xx += max(1, ring / 2) }
                yy += max(1, ring / 2)
            }
            if (near) ringPts.add(gy * width + gx)
        }
        if (ringPts.isEmpty() || innerPts.isEmpty()) return null
        var ringLum = 0f
        for (q in ringPts) ringLum += lumOf(src[q])
        ringLum /= ringPts.size
        val extent = max(bw, bh).toFloat()
        var best: Pair<Int, Int>? = null
        var bestScore = Float.MAX_VALUE
        for (f in floatArrayOf(1.1f, 1.6f, 2.4f)) for (a in 0 until 16) {
            val ang = a * (Math.PI / 8).toFloat()
            val ox = (kotlin.math.cos(ang) * extent * f).roundToInt(); val oy = (kotlin.math.sin(ang) * extent * f).roundToInt()
            if (l - ring + ox < 0 || t - ring + oy < 0 || l + bw + ring + ox > width || t + bh + ring + oy > height) continue
            // Surroundings alike: colour difference of the two rings.
            var ssd = 0f
            for (q in ringPts) {
                val c1 = src[q]; val c2 = src[q + oy * width + ox]
                val dr = ((c1 shr 16) and 255) - ((c2 shr 16) and 255); val dg = ((c1 shr 8) and 255) - ((c2 shr 8) and 255); val db = (c1 and 255) - (c2 and 255)
                ssd += (dr * dr + dg * dg + db * db).toFloat()
            }
            ssd /= ringPts.size
            // The source itself should look like clean surroundings (no spot, no edge).
            var dev = 0f; var srcA = 0
            for (q in innerPts) {
                val c = src[q + oy * width + ox]
                if ((c ushr 24) < 200) srcA++
                val d = lumOf(c) - ringLum
                dev += d * d
            }
            dev /= innerPts.size
            val score = ssd + 1.5f * dev + if (srcA > innerPts.size / 10) 1e9f else 0f
            if (score < bestScore) { bestScore = score; best = ox to oy }
        }
        return best
    }

    private fun lumOf(c: Int): Float = 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)

    // --- Fill (paint bucket) ------------------------------------------------------------------

    /**
     * Photoshop's Paint Bucket at ([x], [y]): pixels whose colour (and alpha) differ from the
     * clicked pixel by at most [tolerance] per channel get [color] at [opacity]; only those
     * connected to it when [contiguous]. [antiAlias] softens the edge by one pixel. Limited to the
     * selection [mask] (alpha bytes, row stride [maskStride]) when given; a click outside it fills
     * nothing. Returns the changed area, or null.
     */
    fun fill(
        x: Int, y: Int, color: Int, opacity: Float, tolerance: Int, contiguous: Boolean, antiAlias: Boolean,
        mask: ByteArray? = null, maskStride: Int = width
    ): Rect? = fill(x, y, { _, _ -> color }, opacity, tolerance, contiguous, antiAlias, mask, maskStride)

    /** As [fill] with a colour per pixel ([paint], e.g. a gradient or a pattern). */
    fun fill(
        x: Int, y: Int, paint: (Int, Int) -> Int, opacity: Float, tolerance: Int, contiguous: Boolean, antiAlias: Boolean,
        mask: ByteArray? = null, maskStride: Int = width
    ): Rect? {
        if (x !in 0 until width || y !in 0 until height || opacity <= 0f) return null
        if (mask != null && (mask[y * maskStride + x].toInt() and 255) <= 8) return null
        // A click inside the previous fill (left untouched since) replaces it, like Photoshop:
        // the old colour or pattern comes off and the new one goes on the same area.
        lastFill?.let { lf ->
            if (x in lf.l until lf.l + lf.w && y in lf.t until lf.t + lf.h &&
                (lf.cov[(y - lf.t) * lf.w + (x - lf.l)].toInt() and 255) > 0 && rectHash(lf.l, lf.t, lf.w, lf.h) == lf.afterHash) {
                for (ry in 0 until lf.h) System.arraycopy(lf.before, ry * lf.w, pix, (lf.t + ry) * width + lf.l, lf.w)
                val changed = applyCoverage(lf.cov, lf.l, lf.t, lf.w, lf.h, paint, opacity.coerceIn(0f, 1f))
                lf.afterHash = rectHash(lf.l, lf.t, lf.w, lf.h)
                return Rect(lf.l, lf.t, lf.l + lf.w, lf.t + lf.h).takeIf { changed }
            }
        }
        lastFill = null
        val seed = pix[y * width + x]
        val tol = tolerance.coerceIn(0, 255)
        val sa = seed ushr 24; val sr = (seed shr 16) and 255; val sg = (seed shr 8) and 255; val sb = seed and 255
        fun matches(c: Int): Boolean {
            val a = c ushr 24
            // Fully transparent pixels match each other whatever their (meaningless) colour.
            if (a == 0 && sa == 0) return true
            return abs(a - sa) <= tol && abs(((c shr 16) and 255) - sr) <= tol &&
                abs(((c shr 8) and 255) - sg) <= tol && abs((c and 255) - sb) <= tol
        }
        val region = ByteArray(width * height)
        var l = width; var t = height; var r = -1; var b = -1
        fun mark(i: Int, px: Int, py: Int) {
            region[i] = 1
            if (px < l) l = px; if (px > r) r = px; if (py < t) t = py; if (py > b) b = py
        }
        if (contiguous) {
            // Scanline flood fill.
            var stack = IntArray(256); var sp = 0
            fun push(v: Int) { if (sp == stack.size) stack = stack.copyOf(stack.size * 2); stack[sp++] = v }
            push(y * width + x)
            while (sp > 0) {
                val i = stack[--sp]
                if (region[i].toInt() != 0) continue
                val py = i / width
                var lx = i % width
                while (lx > 0 && region[py * width + lx - 1].toInt() == 0 && matches(pix[py * width + lx - 1])) lx--
                var px = lx
                var upOpen = false; var downOpen = false
                while (px < width) {
                    val j = py * width + px
                    if (region[j].toInt() != 0 || !matches(pix[j])) break
                    mark(j, px, py)
                    if (py > 0) {
                        val u = j - width
                        val ok = region[u].toInt() == 0 && matches(pix[u])
                        if (ok && !upOpen) push(u)
                        upOpen = ok
                    }
                    if (py < height - 1) {
                        val d = j + width
                        val ok = region[d].toInt() == 0 && matches(pix[d])
                        if (ok && !downOpen) push(d)
                        downOpen = ok
                    }
                    px++
                }
            }
        } else {
            for (py in 0 until height) for (px in 0 until width) {
                val i = py * width + px
                if (matches(pix[i])) mark(i, px, py)
            }
        }
        if (r < 0) return null
        // One pixel of soft edge (anti-aliasing) around the region.
        val gl = if (antiAlias) max(0, l - 1) else l; val gt = if (antiAlias) max(0, t - 1) else t
        val gr = if (antiAlias) min(width - 1, r + 1) else r; val gb = if (antiAlias) min(height - 1, b + 1) else b
        val gw = gr - gl + 1; val gh = gb - gt + 1
        val covBytes = ByteArray(gw * gh)
        for (py in gt..gb) for (px in gl..gr) {
            val i = py * width + px
            var cov = if (region[i].toInt() != 0) 1f else 0f
            if (cov == 0f && antiAlias) {
                var n = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val qx = px + dx; val qy = py + dy
                    if (qx in 0 until width && qy in 0 until height && region[qy * width + qx].toInt() != 0) n++
                }
                cov = n / 9f
            }
            if (mask != null) cov *= (mask[py * maskStride + px].toInt() and 255) / 255f
            covBytes[(py - gt) * gw + (px - gl)] = (cov * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        // Keep what was under the fill so a later fill on it can replace it.
        val before = try {
            IntArray(gw * gh).also { bf -> for (ry in 0 until gh) System.arraycopy(pix, (gt + ry) * width + gl, bf, ry * gw, gw) }
        } catch (e: OutOfMemoryError) { null }
        val any = applyCoverage(covBytes, gl, gt, gw, gh, paint, opacity.coerceIn(0f, 1f))
        if (!any) return null
        if (before != null) lastFill = LastFill(gl, gt, gw, gh, covBytes, before, rectHash(gl, gt, gw, gh))
        return Rect(gl, gt, gr + 1, gb + 1)
    }

    /** The last fill: its area, coverage, the pixels it covered and a hash of the result. */
    private class LastFill(val l: Int, val t: Int, val w: Int, val h: Int, val cov: ByteArray, val before: IntArray, var afterHash: Long)

    private var lastFill: LastFill? = null

    /** Forgets the last fill (it can no longer be replaced). */
    fun forgetLastFill() { lastFill = null }

    private fun applyCoverage(cov: ByteArray, l: Int, t: Int, w: Int, h: Int, paint: (Int, Int) -> Int, op: Float): Boolean {
        var any = false
        for (ry in 0 until h) for (rx in 0 until w) {
            val c = (cov[ry * w + rx].toInt() and 255) / 255f
            if (c <= 0f) continue
            val i = (t + ry) * width + l + rx
            pix[i] = over(pix[i], paint(l + rx, t + ry), c * op)
            any = true
        }
        return any
    }

    private fun rectHash(l: Int, t: Int, w: Int, h: Int): Long {
        var hsh = 1125899906842597L
        for (ry in 0 until h) {
            val row = (t + ry) * width + l
            for (rx in 0 until w) hsh = 31 * hsh + pix[row + rx]
        }
        return hsh
    }

    // --- Preview -----------------------------------------------------------------------------

    /**
     * Updates [preview] (the layer's smaller preview of these same pixels) inside the full-res
     * area [area] with a box-filtered (premultiplied) downscale.
     */
    fun downsampleInto(preview: Bitmap, area: Rect) {
        val pw = preview.width; val ph = preview.height
        val sx = pw.toFloat() / width; val sy = ph.toFloat() / height
        val pl = max(0, (area.left * sx).toInt()); val pt = max(0, (area.top * sy).toInt())
        val pr = min(pw, kotlin.math.ceil(area.right * sx).toInt()); val pb = min(ph, kotlin.math.ceil(area.bottom * sy).toInt())
        if (pl >= pr || pt >= pb) return
        val rowOut = IntArray(pr - pl)
        for (py in pt until pb) {
            val fy0 = (py / sy).toInt(); val fy1 = min(height, max(fy0 + 1, ((py + 1) / sy).toInt()))
            for (px in pl until pr) {
                val fx0 = (px / sx).toInt(); val fx1 = min(width, max(fx0 + 1, ((px + 1) / sx).toInt()))
                var sa = 0L; var sr = 0L; var sg = 0L; var sb = 0L; var n = 0
                for (y in fy0 until fy1) for (x in fx0 until fx1) {
                    val c = pix[y * width + x]; val a = (c ushr 24).toLong()
                    sa += a; sr += ((c shr 16) and 255) * a; sg += ((c shr 8) and 255) * a; sb += (c and 255) * a; n++
                }
                rowOut[px - pl] = if (sa == 0L || n == 0) 0 else
                    (((sa / n).toInt().coerceIn(0, 255)) shl 24) or ((sr / sa).toInt() shl 16) or ((sg / sa).toInt() shl 8) or (sb / sa).toInt()
            }
            preview.setPixels(rowOut, 0, pr - pl, pl, py, pr - pl, 1)
        }
    }

    // --- Helpers -----------------------------------------------------------------------------

    private fun dist(x: Int, y: Int, cx: Float, cy: Float): Float {
        val dx = x + 0.5f - cx; val dy = y + 0.5f - cy
        return sqrt(dx * dx + dy * dy)
    }

    private fun pack(a: Int, r: Float, g: Float, b: Float): Int =
        (a shl 24) or ((r * 255f).roundToInt().coerceIn(0, 255) shl 16) or
            ((g * 255f).roundToInt().coerceIn(0, 255) shl 8) or (b * 255f).roundToInt().coerceIn(0, 255)

    companion object {
        /** [src] painted over [dst] at strength [k] (src alpha times k), "normal" blending. */
        fun over(dst: Int, src: Int, k: Float): Int {
            val sa = (src ushr 24) / 255f * (if (k < 0f) 0f else if (k > 1f) 1f else k)
            if (sa <= 0f) return dst
            val da = (dst ushr 24) / 255f
            val dw = da * (1f - sa)
            val oa = sa + dw
            if (oa <= 0f) return 0
            val inv = 1f / oa
            val r = ((((src shr 16) and 255) * sa + ((dst shr 16) and 255) * dw) * inv + 0.5f).toInt()
            val g = ((((src shr 8) and 255) * sa + ((dst shr 8) and 255) * dw) * inv + 0.5f).toInt()
            val b = (((src and 255) * sa + (dst and 255) * dw) * inv + 0.5f).toInt()
            val a = (oa * 255f + 0.5f).toInt()
            return (min(255, a) shl 24) or (min(255, r) shl 16) or (min(255, g) shl 8) or min(255, b)
        }

        /** Colour of a gradient from ([sx], [sy]) to ([ex], [ey]) at pixel (x, y). */
        fun gradientAt(b: RetouchBrush, sx: Float, sy: Float, ex: Float, ey: Float, x: Int, y: Int): Int {
            val vx = ex - sx; val vy = ey - sy
            val len2 = max(1e-3f, vx * vx + vy * vy)
            val px = x + 0.5f - sx; val py = y + 0.5f - sy
            val t = when (b.gradientType) {
                GradientType.LINEAR -> (px * vx + py * vy) / len2
                GradientType.RADIAL -> sqrt((px * px + py * py) / len2)
                GradientType.REFLECTED -> abs((px * vx + py * vy) / len2)
            }.coerceIn(0f, 1f)
            val c1 = b.fillColor or (0xFF shl 24)
            val c2 = if (b.gradientToTransparent) c1 and 0xFFFFFF else b.fillColor2 or (0xFF shl 24)
            return mix(c1, c2, t).let { if (b.gradientToTransparent && t >= 1f) c1 and 0xFFFFFF else it }
        }

        private fun h2(x: Int, y: Int): Float {
            var h = x * 374761393 + y * 668265263
            h = (h xor (h ushr 13)) * 1274126177
            return ((h xor (h ushr 16)) and 0xFFFFFF) / 16777215f
        }

        private fun valueNoise(x: Float, y: Float): Float {
            val xi = kotlin.math.floor(x).toInt(); val yi = kotlin.math.floor(y).toInt()
            val tx = x - xi; val ty = y - yi
            val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
            val a = h2(xi, yi); val b = h2(xi + 1, yi); val c = h2(xi, yi + 1); val d = h2(xi + 1, yi + 1)
            return (a + (b - a) * sx) * (1 - sy) + (c + (d - c) * sx) * sy
        }

        /**
         * Colour of pattern [b].pattern at pixel (x, y) of an image whose shorter side is
         * [size] (the pattern scales with the image, so the preview matches the result).
         */
        fun patternAt(b: RetouchBrush, size: Int, x: Int, y: Int): Int {
            val c1 = b.fillColor or (0xFF shl 24); val c2 = b.fillColor2 or (0xFF shl 24)
            val cell = max(2f, size / 16f * (b.patternScale / 100f).coerceIn(0.1f, 4f))
            val u = x / cell; val v = y / cell
            fun frac(f: Float) = f - kotlin.math.floor(f)
            val t: Float = when (b.pattern) {
                FillPattern.CHECKER -> if (((kotlin.math.floor(u).toInt() + kotlin.math.floor(v).toInt()) and 1) == 0) 0f else 1f
                FillPattern.STRIPES -> if (frac((u + v) * 0.5f) < 0.5f) 0f else 1f
                FillPattern.DOTS -> {
                    val dx = frac(u) - 0.5f; val dy = frac(v) - 0.5f
                    val d = sqrt(dx * dx + dy * dy)
                    ((d - 0.28f) / 0.04f).coerceIn(0f, 1f)
                }
                FillPattern.GRID -> {
                    val lw = 0.08f
                    if (frac(u) < lw || frac(v) < lw) 0f else 1f
                }
                FillPattern.BRICKS -> {
                    val bv = v * 2f
                    val row = kotlin.math.floor(bv).toInt()
                    val bu = u + if (row and 1 == 1) 0.5f else 0f
                    if (frac(bv) < 0.1f || frac(bu) < 0.05f) 0f else 1f
                }
                FillPattern.WAVES -> {
                    val w = sin((u * 1.5f + sin(v * 0.9f) * 0.8f) * 3.14159f)
                    (w * 0.5f + 0.5f)
                }
                FillPattern.NOISE -> {
                    val n = valueNoise(u * 4f, v * 4f) * 0.6f + valueNoise(u * 9f, v * 9f) * 0.4f
                    ((n - 0.2f) / 0.6f).coerceIn(0f, 1f)
                }
                FillPattern.MARBLE -> {
                    var n = 0f; var amp = 0.5f; var fq = 1f
                    repeat(4) { n += valueNoise(u * fq, v * fq) * amp; amp *= 0.5f; fq *= 2f }
                    val w = sin((u + v + n * 5f) * 3.14159f * 0.6f)
                    (w * 0.5f + 0.5f).let { it * it }
                }
            }
            return mix(c1, c2, t)
        }

        /** Premultiplied mix of two ARGB colours: [t] = 0 gives [a], 1 gives [b]. */
        fun mix(a: Int, b: Int, t: Float): Int {
            if (t <= 0f) return a
            if (t >= 1f) return b
            val aa = (a ushr 24).toFloat(); val ba = (b ushr 24).toFloat()
            val oa = aa + (ba - aa) * t
            if (oa < 0.5f) return 0
            val wa = aa * (1f - t); val wb = ba * t
            val inv = 1f / oa
            val r = ((((a shr 16) and 255) * wa + ((b shr 16) and 255) * wb) * inv + 0.5f).toInt()
            val g = ((((a shr 8) and 255) * wa + ((b shr 8) and 255) * wb) * inv + 0.5f).toInt()
            val bl = (((a and 255) * wa + (b and 255) * wb) * inv + 0.5f).toInt()
            val o = (oa + 0.5f).toInt()
            return (min(255, o) shl 24) or (min(255, r) shl 16) or (min(255, g) shl 8) or min(255, bl)
        }
    }
}

/** Clone Stamp geometry in document coordinates. */
object CloneMath {
    /**
     * Matrix taking a brush position (document) to the source position it copies from: the
     * source transform ([o]'s scale, rotation, flips) around the [source] point, the brush
     * position [anchor] matching it.
     */
    fun destToSource(source: android.graphics.PointF, anchor: android.graphics.PointF, o: CloneOptions): android.graphics.Matrix =
        android.graphics.Matrix().apply {
            setTranslate(-anchor.x, -anchor.y)
            postScale(o.scaleX / 100f * (if (o.flipH) -1f else 1f), o.scaleY / 100f * (if (o.flipV) -1f else 1f))
            postRotate(o.rotation)
            postTranslate(source.x, source.y)
        }
}
