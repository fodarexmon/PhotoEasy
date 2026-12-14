package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.data.model.AvailableFonts
import com.example.data.model.BlendModeType
import com.example.data.model.Layer
import com.example.data.model.LayerType
import com.example.data.model.TextAlignment
import com.example.data.model.TextLayerConfig
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * A Pro effect (blur, sharpen, ...) shown live on the canvas before it is applied destructively.
 * [sourceBitmap] is the layer bitmap the preview was made for: once the layer's pixels are replaced
 * (the effect was applied, undo, ...) the preview no longer matches and is ignored, so the effect is
 * never shown twice. [fullResMaxDimension] is the longest side of the image the effect will really
 * be applied to, used to scale pixel radii down for the smaller preview.
 */
data class ProEffectPreview(
    val layerId: String,
    val sourceBitmap: Bitmap?,
    val effect: com.example.data.model.ProFilterType,
    val params: ProEffectParams,
    val fullResMaxDimension: Int
)

object LayerRenderer {

    // Last Pro effect preview result: panning, zooming or moving another slider re-renders the
    // canvas, and effects like oil paint are too slow to recompute for every frame.
    private val proCacheLock = Any()
    // --- Preview look cache -----------------------------------------------------------------
    // A layer's pixels with its adjustments / filter / LUT applied (and decoded full-resolution
    // sources), kept between preview renders: moving a layer, painting another one or zooming
    // no longer recomputes every layer's look. Evicted entries are left to the GC (another
    // render may still be drawing them).
    private const val LOOK_CACHE_BYTES = 64L * 1024 * 1024
    private val lookCache = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {}
    private var lookCacheBytes = 0L

    private fun lookGet(key: String): Bitmap? = synchronized(lookCache) {
        lookCache[key]?.takeIf { !it.isRecycled }
    }

    private fun lookPut(key: String, bmp: Bitmap) = synchronized(lookCache) {
        val size = bmp.allocationByteCount.toLong()
        if (size > LOOK_CACHE_BYTES / 2) return@synchronized
        lookCache.put(key, bmp)?.let { lookCacheBytes -= it.allocationByteCount }
        lookCacheBytes += size
        val it = lookCache.entries.iterator()
        while (lookCacheBytes > LOOK_CACHE_BYTES && it.hasNext()) {
            val e = it.next()
            if (e.value === bmp) continue
            lookCacheBytes -= e.value.allocationByteCount
            it.remove()
        }
    }

    /** Drops every cached look (e.g. when a project is closed). */
    fun clearLookCache() {
        synchronized(lookCache) { lookCache.clear(); lookCacheBytes = 0L }
        synchronized(scratchPool) { scratchPool.clear() }
    }

    // Canvas-sized scratch bitmaps of preview renders (one per layer per frame), reused instead of
    // allocated every frame. A bitmap is either in the pool or used by exactly one render.
    private val scratchPool = ArrayList<Bitmap>()

    private fun obtainScratch(w: Int, h: Int): Bitmap {
        val reused = synchronized(scratchPool) {
            val i = scratchPool.indexOfFirst { !it.isRecycled && it.width == w && it.height == h }
            if (i >= 0) scratchPool.removeAt(i) else null
        }
        return reused?.apply { eraseColor(Color.TRANSPARENT) } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    }

    private fun releaseScratch(b: Bitmap) {
        if (b.isRecycled) return
        val kept = synchronized(scratchPool) {
            if (scratchPool.size < 3 && b.isMutable) { scratchPool.add(b); true } else false
        }
        if (!kept) b.recycle()
    }

    /** Two entries: the quick low-resolution preview pass and the sharp one. */
    private val proCache = LinkedHashMap<String, Bitmap>()

    /** Frees the cached Pro effect preview (call when the preview is closed). */
    fun clearProEffectCache() {
        synchronized(proCacheLock) {
            proCache.values.forEach { if (!it.isRecycled) it.recycle() }
            proCache.clear()
        }
    }

    private suspend fun proEffectFor(input: Bitmap, preview: ProEffectPreview, isCancelled: () -> Boolean): Bitmap {
        val inputMax = max(input.width, input.height)
        val ratio = if (preview.fullResMaxDimension > 0) {
            (inputMax.toFloat() / preview.fullResMaxDimension.toFloat()).coerceAtMost(1f)
        } else 1f
        val key = "${System.identityHashCode(preview.sourceBitmap)}:${preview.sourceBitmap?.generationId}:" +
                "${input.width}x${input.height}:${preview.effect}:${preview.params}:${preview.fullResMaxDimension}"
        synchronized(proCacheLock) {
            val cached = proCache[key]
            if (cached != null && !cached.isRecycled) {
                return cached.copy(Bitmap.Config.ARGB_8888, true)
            }
        }
        val scaled = ProEffects.scaleForPreview(preview.effect, preview.params, ratio)
        var result = ProEffects.apply(input, preview.effect, scaled, isCancelled)
        if (result === input) result = input.copy(Bitmap.Config.ARGB_8888, true)
        // A cancelled effect may stop early with partial pixels; never cache those.
        try {
            coroutineContext.ensureActive()
        } catch (e: CancellationException) {
            if (!result.isRecycled) result.recycle()
            throw e
        }
        synchronized(proCacheLock) {
            proCache.remove(key)?.let { if (!it.isRecycled) it.recycle() }
            proCache[key] = result.copy(Bitmap.Config.ARGB_8888, false)
            while (proCache.size > 2) {
                val eldest = proCache.keys.first()
                proCache.remove(eldest)?.let { if (!it.isRecycled) it.recycle() }
            }
        }
        return result
    }

    /**
     * [input] (the layer's pixels, possibly a reduced copy of a layer whose full size is
     * [fullResMax] on its long side) with the layer's Smart Filters applied in order, each with
     * its opacity and blend mode, shown through the filter mask. Returns a new bitmap.
     */
    suspend fun applySmartFilters(input: Bitmap, layer: Layer, fullResMax: Int, isCancelled: () -> Boolean = { false }): Bitmap {
        val ratio = if (fullResMax > 0) (max(input.width, input.height).toFloat() / fullResMax).coerceAtMost(1f) else 1f
        var cur = input.copy(Bitmap.Config.ARGB_8888, true)
        for (f in layer.smartFilters) {
            if (!f.enabled) continue
            coroutineContext.ensureActive()
            val params = ProEffects.scaleForPreview(f.effect, f.params, ratio)
            val out = ProEffects.apply(cur, f.effect, params, isCancelled)
            if (out === cur) continue
            if (f.opacity >= 0.999f && f.blendMode == BlendModeType.NORMAL) {
                cur.recycle(); cur = out
            } else {
                // Filter blending options: the result over what came before.
                val base = cur
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                drawBlendedPlain(Canvas(base), base, out, f.blendMode, f.opacity, paint)
                out.recycle()
                cur = base
            }
        }
        // Filter mask: the unfiltered pixels where the mask is dark.
        val mask = layer.smartFilterMask?.takeIf { !it.isRecycled }
        if (mask != null) {
            val w = cur.width; val h = cur.height
            val m = Bitmap.createScaledBitmap(mask, w, h, true)
            val (mb, stride) = SelectionEngine.readAlphaBytes(m)
            if (m !== mask) m.recycle()
            val orig = IntArray(w * h); input.getPixels(orig, 0, w, 0, 0, minOf(w, input.width), minOf(h, input.height))
            val px = IntArray(w * h); cur.getPixels(px, 0, w, 0, 0, w, h)
            for (y in 0 until h) for (x in 0 until w) {
                val k = (mb[y * stride + x].toInt() and 255)
                if (k == 255) continue
                val i = y * w + x
                px[i] = mixArgb(orig[i], px[i], k / 255f)
            }
            cur.setPixels(px, 0, w, 0, 0, w, h)
        }
        return cur
    }

    /** [a] to [b] by [t] (unpremultiplied ARGB, all channels). */
    private fun mixArgb(a: Int, b: Int, t: Float): Int {
        fun ch(sh: Int) = ((((a shr sh) and 255) * (1f - t) + ((b shr sh) and 255) * t) + 0.5f).toInt().coerceIn(0, 255)
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** True when [preview] targets [layer] and still matches its current pixels. */
    private fun previewApplies(preview: ProEffectPreview?, layer: Layer): Boolean =
        preview != null && preview.layerId == layer.id && layer.type == LayerType.IMAGE &&
                preview.sourceBitmap != null && preview.sourceBitmap === layer.bitmap

    /**
     * Composites all visible layers onto a final canvas bitmap.
     * Supports [maxPreviewDimension] to compute a fast Proxy Preview for real-time UI editing,
     * while allowing full-resolution rendering when set to null (for Export / Save).
     * Supports [targetBitmap] buffer reuse to eliminate garbage collection & memory spikes during rapid slider scrubbing.
     */
    suspend fun renderCompositeCanvas(
        context: Context,
        layers: List<Layer>,
        width: Int,
        height: Int,
        includeBackground: Boolean = true,
        backgroundColor: Int? = null,
        maxPreviewDimension: Int? = null,
        targetBitmap: Bitmap? = null,
        generationId: Long? = null,
        activeSelectionMask: Bitmap? = null,
        selectedLayerId: String? = null,
        proEffectPreview: ProEffectPreview? = null,
        /** Document-space selection limiting [proEffectPreview], as the real effect is limited. */
        proEffectMask: Bitmap? = null,
        /** Renders only the members of this group (internal: groups are drawn as one unit). */
        groupLevel: String? = null,
        /** Internal (Pass Through groups): the image the members are drawn onto. */
        seed: Bitmap? = null,
        /** Internal (knockout): what Deep and Shallow knockouts reveal (null = transparent). */
        knockDeep: Bitmap? = null,
        knockShallow: Bitmap? = null
    ): Bitmap {
        coroutineContext.ensureActive()
        FilterLibrary.ensureLoaded(context)
        // With groups, this pass draws one level; each group is rendered on its own first.
        val allLayers = layers
        @Suppress("NAME_SHADOWING")
        val layers = if (groupLevel != null || allLayers.any { it.type == LayerType.GROUP || it.parentId != null })
            LayerTree.level(allLayers, groupLevel) else allLayers
        val currentJob = coroutineContext[Job]

        var targetW = width
        var targetH = height
        var scaleRatio = 1.0f

        if (maxPreviewDimension != null && (width > maxPreviewDimension || height > maxPreviewDimension)) {
            val maxSide = max(width, height)
            scaleRatio = maxPreviewDimension.toFloat() / maxSide.toFloat()
            targetW = (width * scaleRatio).toInt().coerceAtLeast(1)
            targetH = (height * scaleRatio).toInt().coerceAtLeast(1)
        }

        val canReuseTarget = targetBitmap != null &&
                !targetBitmap.isRecycled &&
                targetBitmap.isMutable &&
                targetBitmap.width == targetW &&
                targetBitmap.height == targetH

        val composite = if (canReuseTarget) {
            targetBitmap!!.apply {
                eraseColor(backgroundColor ?: Color.TRANSPARENT)
            }
        } else {
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            if (backgroundColor != null) {
                bmp.eraseColor(backgroundColor)
            } else {
                bmp.eraseColor(Color.TRANSPARENT)
            }
            bmp
        }

        if (seed != null && !seed.isRecycled) {
            Canvas(composite).drawBitmap(seed, null, android.graphics.Rect(0, 0, targetW, targetH),
                Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) })
        }

        val canvas = Canvas(composite)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Knockout: Deep reveals the bottom layer (Photoshop's Background), else transparency;
        // Shallow reveals what was under the group (at the top level, the same as Deep).
        val anyKnockout = allLayers.any { it.knockout != 0 && it.isVisible }
        var deepLocal: Bitmap? = null
        var clearBase: Bitmap? = null
        fun clear(): Bitmap = clearBase ?: Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(backgroundColor ?: Color.TRANSPARENT); clearBase = it
        }
        fun knockFor(l: Layer): Bitmap? = when (l.knockout) {
            com.example.data.model.Knockout.DEEP -> knockDeep ?: deepLocal ?: clear()
            com.example.data.model.Knockout.SHALLOW ->
                if (groupLevel == null) knockDeep ?: deepLocal ?: clear() else knockShallow ?: clear()
            else -> null
        }

        try {
            val docW = width
            val docH = height
            var i = 0
            while (i < layers.size) {
                coroutineContext.ensureActive()
                val layer = layers[i]
                // A clipping group: a normal base layer plus the clipped layers directly above it.
                var j = i + 1
                if (layer.type != LayerType.ADJUSTMENT && !layer.isClipped) {
                    while (j < layers.size && layers[j].isClipped) j++
                }
                val clipped = if (j > i + 1) layers.subList(i + 1, j) else emptyList()
                // What is drawn under the second top-level layer is what a Deep knockout reveals.
                if (anyKnockout && groupLevel == null && knockDeep == null && deepLocal == null && i > 0) {
                    deepLocal = composite.copy(Bitmap.Config.ARGB_8888, false)
                }
                i = j
                // A hidden base hides its clipped layers too (as in Photoshop).
                if (!layer.isVisible || layer.opacity <= 0.01f) continue

                if (layer.type == LayerType.GROUP && layer.blendMode == BlendModeType.PASS_THROUGH && clipped.isEmpty() && layer.style.isEmpty() &&
                    layer.adjustments.isIdentity() && layer.filter == com.example.data.model.FilterType.NONE && layer.lutId == null
                ) {
                    // Pass Through: the members blend straight into the image under the group.
                    val before = composite.copy(Bitmap.Config.ARGB_8888, false)
                    try {
                        val after = renderCompositeCanvas(
                            context, allLayers, width, height, includeBackground = false, backgroundColor = null,
                            maxPreviewDimension = maxPreviewDimension, activeSelectionMask = activeSelectionMask,
                            selectedLayerId = selectedLayerId, proEffectPreview = proEffectPreview,
                            proEffectMask = proEffectMask, groupLevel = layer.id, seed = before,
                            knockDeep = if (anyKnockout) knockDeep ?: deepLocal ?: clear() else null, knockShallow = before
                        )
                        try {
                            coroutineContext.ensureActive()
                            mixPassThrough(composite, before, after, layer, docW, docH)
                        } finally { after.recycle() }
                    } finally { before.recycle() }
                    continue
                }

                if (layer.type == LayerType.GROUP) {
                    // The group's members composited on their own, then drawn as one layer with
                    // the group's mask, opacity and blend mode (Photoshop's group in Normal mode).
                    val sub = renderCompositeCanvas(
                        context, allLayers, width, height, includeBackground = false, backgroundColor = null,
                        maxPreviewDimension = maxPreviewDimension, activeSelectionMask = activeSelectionMask,
                        selectedLayerId = selectedLayerId, proEffectPreview = proEffectPreview,
                        proEffectMask = proEffectMask, groupLevel = layer.id,
                        knockDeep = if (anyKnockout) knockDeep ?: deepLocal ?: clear() else null
                    )
                    var groupBmp = sub
                    try {
                        coroutineContext.ensureActive()
                        // A look set on the group (adjustments, filter, LUT) applies to all of it.
                        groupBmp = applyLook(sub, layer, currentJob, scaleRatio.coerceAtMost(1f))
                        if (groupBmp !== sub) { sub.recycle() }
                        applyLayerMask(Canvas(groupBmp), layer, groupBmp.width, groupBmp.height, docW, docH)
                        for (c in clipped) {
                            coroutineContext.ensureActive()
                            if (!c.isVisible || c.opacity <= 0.01f) continue
                            drawClippedLayer(context, groupBmp, c, targetW, targetH, scaleRatio, docW, docH, currentJob,
                                if (c.id == selectedLayerId) activeSelectionMask else null)
                        }
                        drawStyled(canvas, composite, groupBmp, layer, paint, scaleRatio, knockFor(layer))
                    } finally {
                        if (!sub.isRecycled) sub.recycle()
                        if (!groupBmp.isRecycled) groupBmp.recycle()
                    }
                    continue
                }

                if (layer.type == LayerType.ADJUSTMENT) {
                    // Non-destructive Adjustment Layer: applies adjustments/filters to accumulated composite
                    if (composite.width > 0 && composite.height > 0) {
                        val copy = composite.copy(Bitmap.Config.ARGB_8888, true)
                        var adjustedComposite = copy
                        try {
                            adjustedComposite = applyLook(copy, layer, currentJob, scaleRatio.coerceAtMost(1f))
                            coroutineContext.ensureActive()
                            // A masked adjustment layer only affects the revealed area; the hidden
                            // area becomes transparent and the composite below shows through unchanged.
                            applyLayerMask(Canvas(adjustedComposite), layer, adjustedComposite.width, adjustedComposite.height, docW, docH)
                            drawLayerBlended(canvas, composite, adjustedComposite, layer, paint, knockFor(layer))
                        } finally {
                            if (!copy.isRecycled) copy.recycle()
                            if (!adjustedComposite.isRecycled) adjustedComposite.recycle()
                        }
                    }
                    continue
                }

                coroutineContext.ensureActive()
                val maskForLayer = if (layer.id == selectedLayerId) activeSelectionMask else null
                val withProEffect = proEffectPreview != null && previewApplies(proEffectPreview, layer)
                // Preview renders draw each layer into a reused scratch bitmap (see obtainScratch).
                val pooled = !withProEffect && maxPreviewDimension != null
                val layerBitmap = if (withProEffect) {
                    renderLayerWithProPreview(context, layer, targetW, targetH, scaleRatio, maskForLayer, proEffectPreview, proEffectMask)
                } else {
                    renderSingleLayerToBitmap(context, layer, targetW, targetH, scaleRatio, maskForLayer, cacheLook = pooled)
                } ?: continue
                try {
                    for (c in clipped) {
                        coroutineContext.ensureActive()
                        if (!c.isVisible || c.opacity <= 0.01f) continue
                        drawClippedLayer(context, layerBitmap, c, targetW, targetH, scaleRatio, docW, docH, currentJob,
                            if (c.id == selectedLayerId) activeSelectionMask else null)
                    }
                    coroutineContext.ensureActive()
                    drawStyled(canvas, composite, layerBitmap, layer, paint, scaleRatio, knockFor(layer))
                } finally {
                    if (pooled) releaseScratch(layerBitmap)
                    else if (!layerBitmap.isRecycled) layerBitmap.recycle()
                }
            }
            coroutineContext.ensureActive()
        } catch (e: CancellationException) {
            // Clean up newly allocated bitmap on cooperative cancellation to prevent memory spikes
            if (!canReuseTarget && !composite.isRecycled) {
                composite.recycle()
            }
            throw e
        } finally {
            deepLocal?.recycle()
            clearBase?.recycle()
        }

        return composite
    }

    /**
     * Renders a lightweight thumbnail bitmap directly scaled to targetMaxDimension (320px default)
     * without rendering full resolution canvas first.
     */
    suspend fun renderThumbnail(
        context: Context,
        layers: List<Layer>,
        width: Int,
        height: Int,
        targetMaxDimension: Int = 320
    ): Bitmap {
        return renderCompositeCanvas(
            context = context,
            layers = layers,
            width = width,
            height = height,
            includeBackground = true,
            maxPreviewDimension = targetMaxDimension
        )
    }

    /**
     * Renders a single layer (Image, Text, Color Fill) to a canvas sized bitmap
     */
    /** Applies [layer]'s adjustments, filter and LUT to [input]; returns [input] or a new bitmap. */
    /**
     * [pixelScale]: pixels of [input] per pixel of the full-resolution image it stands for (a
     * preview is < 1), so detail-size adjustments (noise reduction) look the same in the preview
     * and in the export.
     */
    private suspend fun applyLook(input: Bitmap, layer: Layer, currentJob: Job?, pixelScale: Float = 1f): Bitmap {
        val isCancelled: () -> Boolean = { currentJob?.isActive == false }
        var bmp = input
        fun swap(next: Bitmap) {
            if (next !== bmp && bmp !== input && !bmp.isRecycled) bmp.recycle()
            bmp = next
        }
        if (!layer.adjustments.isIdentity()) {
            coroutineContext.ensureActive()
            swap(ImageProcessor.applyAdjustments(bmp, layer.adjustments, isCancelled, pixelScale))
        }
        if (layer.filter != com.example.data.model.FilterType.NONE) {
            coroutineContext.ensureActive()
            swap(ImageProcessor.applyFilter(bmp, layer.filter, layer.filterIntensity, isCancelled))
        }
        FilterLibrary.lut(layer.lutId)?.let { lut ->
            coroutineContext.ensureActive()
            swap(ImageProcessor.applyLut(bmp, lut, layer.filterIntensity, isCancelled))
        }
        // Hue/Saturation with Colorize: the hue/saturation sliders first, then one colour.
        if (layer.type == LayerType.ADJUSTMENT && layer.adjustmentKind == com.example.data.model.AdjustmentKind.HUE_SATURATION &&
            layer.adjustmentParams.colorize) {
            coroutineContext.ensureActive()
            swap(AdjustmentLayerEngine.colorize(bmp, layer.adjustmentParams))
        }
        // Photoshop-style adjustment kinds (Levels, Black & White, Gradient Map...).
        if (layer.type == LayerType.ADJUSTMENT && !AdjustmentLayerEngine.usesColorAdjustments(layer.adjustmentKind)) {
            coroutineContext.ensureActive()
            swap(AdjustmentLayerEngine.apply(bmp, layer.adjustmentKind, layer.adjustmentParams, isCancelled))
        }
        return bmp
    }

    /**
     * Draws clipped layer [c] onto its clipping base [base] (canvas-sized): it only shows where the
     * base is opaque. A clipped adjustment layer adjusts the base only, not everything below.
     */
    private suspend fun drawClippedLayer(
        context: Context,
        base: Bitmap,
        c: Layer,
        targetW: Int,
        targetH: Int,
        scaleRatio: Float,
        docW: Int,
        docH: Int,
        currentJob: Job?,
        selectionForLayer: Bitmap?
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.alpha = (c.opacity * 255).toInt().coerceIn(0, 255)
        applyBlendMode(paint, c.blendMode)
        val keepBaseAlpha = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        if (c.type == LayerType.ADJUSTMENT) {
            val copy = base.copy(Bitmap.Config.ARGB_8888, true)
            var adjusted = copy
            try {
                adjusted = applyLook(copy, c, currentJob, scaleRatio.coerceAtMost(1f))
                applyLayerMask(Canvas(adjusted), c, adjusted.width, adjusted.height, docW, docH)
                Canvas(adjusted).drawBitmap(base, 0f, 0f, keepBaseAlpha)
                drawLayerBlended(Canvas(base), base, adjusted, c, paint)
            } finally {
                if (!copy.isRecycled) copy.recycle()
                if (!adjusted.isRecycled) adjusted.recycle()
            }
            return
        }
        val cb = renderSingleLayerToBitmap(context, c, targetW, targetH, scaleRatio, selectionForLayer) ?: return
        try {
            Canvas(cb).drawBitmap(base, 0f, 0f, keepBaseAlpha)
            drawLayerBlended(Canvas(base), base, cb, c, paint)
        } finally {
            if (!cb.isRecycled) cb.recycle()
        }
    }

    private fun placementMatrix(x: Float, y: Float, sx: Float, sy: Float, rot: Float, docW: Int, docH: Int): Matrix =
        Matrix().apply {
            postScale(sx, sy)
            postRotate(rot)
            postTranslate(docW / 2f + x, docH / 2f + y)
        }

    /**
     * Document-to-document matrix that moves a linked mask from where it was painted (its anchor)
     * to where the layer is now; null when the mask does not need to move.
     */
    fun linkedMaskMatrix(layer: Layer, docW: Int, docH: Int): Matrix? {
        if (!layer.isMaskLinked) return null
        val a = layer.maskAnchor ?: return null
        if (a == layer.currentMaskAnchor()) return null
        val anchor = placementMatrix(a.x, a.y, a.scaleX, a.scaleY, a.rotation, docW, docH)
        val inv = Matrix()
        if (!anchor.invert(inv)) return null
        inv.postConcat(placementMatrix(layer.positionX, layer.positionY, layer.scaleX, layer.scaleY, layer.rotation, docW, docH))
        return inv
    }

    // Effective masks (moved with the layer, feathered, density applied) at the render size. They
    // only change when the mask or its settings change, so panning and slider moves elsewhere do
    // not re-blur a full document-sized mask on every frame. Evicted entries are left to the GC
    // because another render may still be drawing them.
    private val maskCacheLock = Any()
    private val maskCache = object : LinkedHashMap<String, Pair<String, Bitmap>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Bitmap>>?): Boolean = size > 12
    }

    fun clearMaskCache() {
        synchronized(maskCacheLock) { maskCache.clear() }
    }

    private fun effectiveMask(layer: Layer, targetW: Int, targetH: Int, docW: Int, docH: Int, useCache: Boolean): Bitmap? {
        val mask = layer.maskBitmap ?: return null
        if (mask.isRecycled) return null
        val moved = linkedMaskMatrix(layer, docW, docH)
        val key = buildString {
            append(System.identityHashCode(mask)).append('|').append(mask.generationId).append('|')
            append(targetW).append('x').append(targetH).append('|').append(docW).append('x').append(docH).append('|')
            append(layer.maskFeather).append('|').append(layer.maskDensity)
            if (moved != null) {
                val v = FloatArray(9)
                moved.getValues(v)
                append('|').append(v.joinToString(","))
            }
        }
        if (useCache) {
            synchronized(maskCacheLock) {
                maskCache["${layer.id}@${targetW}x${targetH}"]?.let { (k, bmp) -> if (k == key && !bmp.isRecycled) return bmp }
            }
        }
        var out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ALPHA_8)
        val matrix = Matrix().apply {
            // Legacy masks of another size are stretched to the document first.
            setScale(docW.toFloat() / mask.width.coerceAtLeast(1), docH.toFloat() / mask.height.coerceAtLeast(1))
            if (moved != null) postConcat(moved)
            postScale(targetW.toFloat() / docW.coerceAtLeast(1), targetH.toFloat() / docH.coerceAtLeast(1))
        }
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (moved != null) {
            // Area the moved mask no longer covers is revealed (white), like Photoshop's default.
            out.eraseColor(Color.WHITE)
            drawPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        }
        Canvas(out).drawBitmap(mask, matrix, drawPaint)

        val featherPx = layer.maskFeather * targetW.toFloat() / docW.coerceAtLeast(1)
        if (featherPx > 0.5f) {
            val blurred = ImageProcessor.applyGaussianBlur(out, featherPx)
            if (blurred !== out) out.recycle()
            out = blurred
        }
        if (layer.maskDensity < 0.99f) {
            val modMask = out.copy(Bitmap.Config.ARGB_8888, true)
            val whiteOverlay = Paint().apply {
                color = Color.WHITE
                alpha = ((1f - layer.maskDensity) * 255).toInt().coerceIn(0, 255)
            }
            Canvas(modMask).drawRect(0f, 0f, modMask.width.toFloat(), modMask.height.toFloat(), whiteOverlay)
            out.recycle()
            out = modMask
        }
        // Drawn with DST_IN onto colour bitmaps, which ignores an ALPHA_8 source (see MaskDraw).
        if (out.config == Bitmap.Config.ALPHA_8) {
            val argb = out.copy(Bitmap.Config.ARGB_8888, false)
            out.recycle()
            out = argb
        }
        if (useCache) synchronized(maskCacheLock) { maskCache["${layer.id}@${targetW}x${targetH}"] = key to out }
        return out
    }

    /**
     * Renders [layer] with the live Pro effect. With an active selection the effect is shown only
     * inside it (soft edges included): the plain layer is drawn and the effected one is masked over it.
     */
    private suspend fun renderLayerWithProPreview(
        context: Context,
        layer: Layer,
        targetW: Int,
        targetH: Int,
        scaleRatio: Float,
        maskForLayer: Bitmap?,
        preview: ProEffectPreview,
        selection: Bitmap?
    ): Bitmap? {
        val hasSelection = selection != null && !selection.isRecycled && SelectionEngine.hasSelection(selection)
        val effected = renderSingleLayerToBitmap(context, layer, targetW, targetH, scaleRatio, maskForLayer, preview)
            ?: return null
        if (!hasSelection || selection == null) return effected
        val base = try {
            renderSingleLayerToBitmap(context, layer, targetW, targetH, scaleRatio, maskForLayer)
        } catch (e: Throwable) {
            if (!effected.isRecycled) effected.recycle()
            throw e
        }
        if (base == null) return effected
        try {
            coroutineContext.ensureActive()
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            val maskMatrix = Matrix().apply {
                postScale(
                    targetW.toFloat() / selection.width.coerceAtLeast(1).toFloat(),
                    targetH.toFloat() / selection.height.coerceAtLeast(1).toFloat()
                )
            }
            Canvas(effected).drawBitmap(MaskDraw.argb(selection), maskMatrix, maskPaint)
            Canvas(base).drawBitmap(effected, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        } catch (e: Throwable) {
            if (!base.isRecycled) base.recycle()
            throw e
        } finally {
            if (!effected.isRecycled) effected.recycle()
        }
        return base
    }

    suspend fun renderSingleLayerToBitmap(
        context: Context,
        layer: Layer,
        canvasWidth: Int,
        canvasHeight: Int,
        scaleRatio: Float = 1.0f,
        activeSelectionMask: Bitmap? = null,
        proEffect: ProEffectPreview? = null,
        /** Preview renders: reuse the layer's computed look (see [lookGet]). */
        cacheLook: Boolean = false
    ): Bitmap? {
        coroutineContext.ensureActive()
        FilterLibrary.ensureLoaded(context)
        val currentJob = coroutineContext[Job]
        val output = if (cacheLook) obtainScratch(canvasWidth, canvasHeight) else Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            when (layer.type) {
                LayerType.IMAGE -> {
                    coroutineContext.ensureActive()
                    // Full render uses the authoritative source, but never decodes more pixels than the document can use.
                    // The pixels needed are set by the layer's size on the canvas, not by the canvas:
                    // after cropping to a small part of a photo the canvas is small but that part
                    // still needs the photo's full detail.
                    var fullResSourceBmp: Bitmap? = null
                    var sourceFromCache = false
                    var lookFromCache = false
                    if (scaleRatio >= 1.0f && layer.sourceAssetPath != null) {
                        val needed = sourcePixelsNeeded(layer, scaleRatio)
                        val preview = layer.bitmap?.takeIf { !it.isRecycled }
                        if (preview == null || max(preview.width, preview.height) < needed) {
                            val path = layer.sourceAssetPath!!
                            val srcKey = "src:$path:$needed"
                            val cachedSrc = if (cacheLook) lookGet(srcKey) else null
                            if (cachedSrc != null) {
                                fullResSourceBmp = cachedSrc; sourceFromCache = true
                            } else {
                                val srcFile = File(path)
                                if (srcFile.exists()) fullResSourceBmp = ImageProcessor.decodeFileWithExifSampled(srcFile, needed)
                                if (cacheLook) fullResSourceBmp?.let { lookPut(srcKey, it); sourceFromCache = true }
                            }
                        }
                    }

                    val baseBmp = fullResSourceBmp ?: layer.bitmap ?: run {
                        if (!output.isRecycled) output.recycle()
                        return null
                    }
                    var processedBmp: Bitmap = baseBmp
                    val smart = layer.isSmartObject && layer.smartFiltersVisible && layer.smartFilters.any { it.enabled }
                    val hasLook = smart || !layer.adjustments.isIdentity() || layer.filter != com.example.data.model.FilterType.NONE || layer.lutId != null
                    val downscale = scaleRatio < 1.0f && (baseBmp.width > 800 || baseBmp.height > 800)
                    val lookKey = if (cacheLook && proEffect == null && (hasLook || downscale)) {
                        val pw = if (downscale) (baseBmp.width * scaleRatio).toInt().coerceAtLeast(1) else baseBmp.width
                        val ph = if (downscale) (baseBmp.height * scaleRatio).toInt().coerceAtLeast(1) else baseBmp.height
                        "look:${System.identityHashCode(baseBmp)}:${baseBmp.generationId}:${pw}x$ph:" +
                            "${layer.adjustments}:${layer.adjustmentKind}:${layer.filter}:${layer.filterIntensity}:${layer.lutId}" +
                            (if (smart) ":sf:${layer.smartFilters}:${System.identityHashCode(layer.smartFilterMask)}" else "")
                    } else null
                    lookKey?.let { k -> lookGet(k)?.let { processedBmp = it; lookFromCache = true } }

                    // Optimize preview rendering by downscaling first before running heavy color matrices and filters
                    if (!lookFromCache && downscale) {
                        coroutineContext.ensureActive()
                        val pw = (baseBmp.width * scaleRatio).toInt().coerceAtLeast(1)
                        val ph = (baseBmp.height * scaleRatio).toInt().coerceAtLeast(1)
                        processedBmp = Bitmap.createScaledBitmap(baseBmp, pw, ph, true)
                    }

                    try {
                        // Live Pro effect preview: applied to the pixels first, exactly like the real
                        // destructive effect, so the layer's adjustments and filter stay on top of it.
                        if (!lookFromCache && proEffect != null && previewApplies(proEffect, layer)) {
                            coroutineContext.ensureActive()
                            val isCancelledCheck: () -> Boolean = { currentJob?.isActive == false }
                            val effected = proEffectFor(processedBmp, proEffect, isCancelledCheck)
                            if (processedBmp !== baseBmp && !processedBmp.isRecycled) processedBmp.recycle()
                            processedBmp = effected
                        }

                        // Smart Filters: the Smart Object's effects, in order, on its own pixels.
                        if (!lookFromCache && smart) {
                            coroutineContext.ensureActive()
                            val fullMax = run {
                                val original = max(layer.originalWidth, layer.originalHeight)
                                val intrinsic = max(layer.intrinsicDocumentWidth(), layer.intrinsicDocumentHeight()).toInt().coerceIn(64, 4096)
                                if (original > 0) min(intrinsic, original) else intrinsic
                            }
                            val filtered = applySmartFilters(processedBmp, layer, fullMax) { currentJob?.isActive == false }
                            if (processedBmp !== baseBmp && processedBmp !== filtered && !processedBmp.isRecycled) processedBmp.recycle()
                            processedBmp = filtered
                        }

                        // Apply color adjustments if present
                        if (!lookFromCache && !layer.adjustments.isIdentity()) {
                            coroutineContext.ensureActive()
                            val isCancelledCheck: () -> Boolean = { currentJob?.isActive == false }
                            // The layer's full-resolution width: what the export works on.
                            val fullW = layer.originalWidth.takeIf { it > 0 }?.toFloat() ?: layer.intrinsicDocumentWidth()
                            val pixelScale = (processedBmp.width / fullW.coerceAtLeast(1f)).coerceIn(0.02f, 1f)
                            val adjusted = ImageProcessor.applyAdjustments(processedBmp, layer.adjustments, isCancelledCheck, pixelScale)
                            if (processedBmp !== baseBmp && processedBmp !== adjusted && !processedBmp.isRecycled) {
                                processedBmp.recycle()
                            }
                            processedBmp = adjusted
                        }

                        // Apply filter if present
                        if (!lookFromCache && layer.filter != com.example.data.model.FilterType.NONE) {
                            coroutineContext.ensureActive()
                            val isCancelledCheck: () -> Boolean = { currentJob?.isActive == false }
                            val filtered = ImageProcessor.applyFilter(processedBmp, layer.filter, layer.filterIntensity, isCancelledCheck)
                            if (processedBmp !== baseBmp && processedBmp !== filtered && !processedBmp.isRecycled) {
                                processedBmp.recycle()
                            }
                            processedBmp = filtered
                        }

                        // Imported 3D LUT look
                        if (!lookFromCache) FilterLibrary.lut(layer.lutId)?.let { lut ->
                            coroutineContext.ensureActive()
                            val isCancelledCheck: () -> Boolean = { currentJob?.isActive == false }
                            val graded = ImageProcessor.applyLut(processedBmp, lut, layer.filterIntensity, isCancelledCheck)
                            if (processedBmp !== baseBmp && processedBmp !== graded && !processedBmp.isRecycled) {
                                processedBmp.recycle()
                            }
                            processedBmp = graded
                        }

                        coroutineContext.ensureActive()
                        if (lookKey != null && !lookFromCache && processedBmp !== baseBmp) {
                            lookPut(lookKey, processedBmp); lookFromCache = true
                        }
                        val matrix = Matrix().apply {
                            SelectionEngine.layerShapeMatrix(layer, processedBmp.width.toFloat(), processedBmp.height.toFloat())?.let { set(it) }
                            postTranslate(-processedBmp.width / 2f, -processedBmp.height / 2f)
                            val contentW = layer.intrinsicDocumentWidth().coerceAtLeast(1f)
                            val contentH = layer.intrinsicDocumentHeight().coerceAtLeast(1f)
                            postScale(
                                layer.scaleX * (contentW / processedBmp.width.toFloat()) * scaleRatio,
                                layer.scaleY * (contentH / processedBmp.height.toFloat()) * scaleRatio
                            )
                            postRotate(layer.rotation)
                            postTranslate((canvasWidth / 2f) + layer.positionX * scaleRatio, (canvasHeight / 2f) + layer.positionY * scaleRatio)
                        }

                        val hasActiveSel = activeSelectionMask != null && !activeSelectionMask.isRecycled && SelectionEngine.hasSelection(activeSelectionMask)
                        val hasModifications = (!layer.adjustments.isIdentity() || layer.filter != com.example.data.model.FilterType.NONE || layer.lutId != null)

                        if (hasActiveSel && hasModifications) {
                            // Draw base unadjusted layer first
                            val baseMatrix = Matrix().apply {
                                SelectionEngine.layerShapeMatrix(layer, baseBmp.width.toFloat(), baseBmp.height.toFloat())?.let { set(it) }
                                postTranslate(-baseBmp.width / 2f, -baseBmp.height / 2f)
                                val contentW = layer.intrinsicDocumentWidth().coerceAtLeast(1f)
                                val contentH = layer.intrinsicDocumentHeight().coerceAtLeast(1f)
                                postScale(
                                    layer.scaleX * (contentW / baseBmp.width.toFloat()) * scaleRatio,
                                    layer.scaleY * (contentH / baseBmp.height.toFloat()) * scaleRatio
                                )
                                postRotate(layer.rotation)
                                postTranslate((canvasWidth / 2f) + layer.positionX * scaleRatio, (canvasHeight / 2f) + layer.positionY * scaleRatio)
                            }
                            canvas.drawBitmap(baseBmp, baseMatrix, paint)

                            // Composite adjusted/filtered result strictly within active selection mask
                            val bounds = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
                            canvas.saveLayer(bounds, null)
                            canvas.drawBitmap(processedBmp, matrix, paint)

                            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                            }
                            val selArgb = MaskDraw.argb(activeSelectionMask)
                            if (activeSelectionMask.width == canvasWidth && activeSelectionMask.height == canvasHeight) {
                                canvas.drawBitmap(selArgb, 0f, 0f, maskPaint)
                            } else {
                                val maskMatrix = Matrix().apply {
                                    postScale(
                                        canvasWidth.toFloat() / activeSelectionMask.width.coerceAtLeast(1).toFloat(),
                                        canvasHeight.toFloat() / activeSelectionMask.height.coerceAtLeast(1).toFloat()
                                    )
                                }
                                canvas.drawBitmap(selArgb, maskMatrix, maskPaint)
                            }
                            canvas.restore()
                        } else {
                            canvas.drawBitmap(processedBmp, matrix, paint)
                        }
                    } finally {
                        // Cached bitmaps stay alive for the next render.
                        if (!lookFromCache && processedBmp !== baseBmp && !processedBmp.isRecycled) {
                            processedBmp.recycle()
                        }
                        if (!sourceFromCache && fullResSourceBmp != null && !fullResSourceBmp.isRecycled) {
                            fullResSourceBmp.recycle()
                        }
                    }
                }

                LayerType.COLOR_FILL -> {
                    canvas.drawColor(layer.colorFillHex)
                }

                LayerType.TEXT -> {
                    coroutineContext.ensureActive()
                    // Text is laid out in document units, then mapped to the render target once.
                    val docWidth = if (scaleRatio > 0f) (canvasWidth / scaleRatio) else canvasWidth.toFloat()
                    val text = TextRenderSpec.create(context, layer.textConfig, docWidth)

                    val matrix = Matrix().apply {
                        SelectionEngine.layerShapeMatrix(layer, text.layoutWidth, text.layoutHeight)?.let { set(it) }
                        postTranslate(-text.layoutWidth / 2f, -text.layoutHeight / 2f)
                        postScale(layer.scaleX * scaleRatio, layer.scaleY * scaleRatio)
                        postRotate(layer.rotation)
                        postTranslate(
                            (canvasWidth / 2f) + (layer.positionX * scaleRatio),
                            (canvasHeight / 2f) + (layer.positionY * scaleRatio)
                        )
                    }
                    canvas.save()
                    canvas.concat(matrix)
                    text.draw(canvas)
                    canvas.restore()
                }

                LayerType.SHAPE -> {
                    coroutineContext.ensureActive()
                    // Drawn from its outline at the target resolution: crisp at any size.
                    val cfg = layer.shapeConfig
                    val bw = cfg.width.coerceAtLeast(1f); val bh = cfg.height.coerceAtLeast(1f)
                    val matrix = Matrix().apply {
                        SelectionEngine.layerShapeMatrix(layer, bw, bh)?.let { set(it) }
                        postTranslate(-bw / 2f, -bh / 2f)
                        postScale(layer.scaleX * scaleRatio, layer.scaleY * scaleRatio)
                        postRotate(layer.rotation)
                        postTranslate(
                            (canvasWidth / 2f) + (layer.positionX * scaleRatio),
                            (canvasHeight / 2f) + (layer.positionY * scaleRatio)
                        )
                    }
                    canvas.save()
                    canvas.concat(matrix)
                    ShapeRenderer.draw(canvas, cfg)
                    canvas.restore()
                }

                LayerType.ADJUSTMENT -> {
                    // Adjustment layer
                }

                LayerType.GROUP -> {
                    // Drawn by renderCompositeCanvas from its members.
                }
            }

            // Apply Layer Mask if present and enabled (Photoshop-standard DST_IN compositing)
            coroutineContext.ensureActive()
            val docW = (canvasWidth / scaleRatio.coerceAtLeast(0.0001f)).roundToInt().coerceAtLeast(1)
            val docH = (canvasHeight / scaleRatio.coerceAtLeast(0.0001f)).roundToInt().coerceAtLeast(1)
            applyLayerMask(canvas, layer, output.width, output.height, docW, docH)
        } catch (e: CancellationException) {
            if (!output.isRecycled) {
                output.recycle()
            }
            throw e
        }

        return output
    }

    /**
     * Everything needed to draw one text layer in document units. Sizes in [TextLayerConfig] are
     * relative to a 500 px wide document, so text and all its effects (stroke, shadow, glow,
     * background) keep the same proportions on any image size.
     */
    private class TextRenderSpec(
        val cfg: TextLayerConfig,
        val unit: Float,
        val basePaint: TextPaint,
        val mainLayout: StaticLayout,
        val layoutWidth: Float,
        val layoutHeight: Float
    ) {
        private fun withOpacity(color: Int, opacity: Float): Int =
            (color and 0x00FFFFFF) or ((opacity.coerceIn(0f, 1f) * 255f).toInt() shl 24)

        private fun layoutWith(paint: TextPaint): StaticLayout = LayerRenderer.buildTextLayout(cfg, paint, layoutWidth.toInt())

        val strokePx: Float get() = cfg.effectiveStrokeDp * 3f * unit
        val paddingPx: Float get() = if (cfg.backgroundEnabled) cfg.backgroundPadding * unit else 0f

        fun draw(canvas: Canvas) {
            // Background box behind the whole text block.
            if (cfg.backgroundEnabled && cfg.backgroundOpacity > 0f) {
                val p = paddingPx
                val r = cfg.backgroundCorner * unit
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withOpacity(cfg.backgroundColorHex, cfg.backgroundOpacity) }
                canvas.drawRoundRect(RectF(-p, -p, layoutWidth + p, layoutHeight + p), r, r, bg)
            }

            // Outer glow: only the blurred halo outside the glyphs (no tinted copy of the text).
            if (cfg.glowEnabled && cfg.outerGlowRadiusDp > 0f && cfg.glowOpacity > 0f) {
                val glowPaint = TextPaint(basePaint).apply {
                    shader = null
                    color = withOpacity(cfg.outerGlowColorHex, cfg.glowOpacity)
                    style = if (strokePx > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
                    strokeWidth = strokePx
                    maskFilter = android.graphics.BlurMaskFilter(
                        (cfg.outerGlowRadiusDp * 2.5f * unit).coerceAtLeast(0.5f),
                        android.graphics.BlurMaskFilter.Blur.OUTER
                    )
                }
                val glowLayout = layoutWith(glowPaint)
                glowLayout.draw(canvas)
                glowLayout.draw(canvas)
            }

            // Drop shadow: the text shape (with its outline) blurred and offset, drawn only once.
            // Size 0 is a hard shadow, as in Photoshop.
            if (cfg.shadowEnabled && cfg.shadowOpacity > 0f) {
                val blur = cfg.shadowRadiusDp * 2f * unit
                val shadowPaint = TextPaint(basePaint).apply {
                    shader = null
                    color = withOpacity(cfg.shadowColorHex, cfg.shadowOpacity)
                    style = if (strokePx > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
                    strokeWidth = strokePx
                    if (blur > 0.5f) maskFilter = android.graphics.BlurMaskFilter(blur, android.graphics.BlurMaskFilter.Blur.NORMAL)
                }
                canvas.save()
                canvas.translate(cfg.shadowDxDp * 2f * unit, cfg.shadowDyDp * 2f * unit)
                layoutWith(shadowPaint).draw(canvas)
                canvas.restore()
            }

            // Outline under the fill.
            if (strokePx > 0f) {
                val strokePaint = TextPaint(basePaint).apply {
                    shader = null
                    style = Paint.Style.STROKE
                    strokeWidth = strokePx
                    color = cfg.strokeColorHex
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                }
                layoutWith(strokePaint).draw(canvas)
            }

            // Fill (solid or gradient across the text box).
            if (cfg.gradientEnabled) {
                val rad = Math.toRadians(cfg.gradientAngle.toDouble())
                val cx = layoutWidth / 2f
                val cy = layoutHeight / 2f
                val dx = kotlin.math.cos(rad).toFloat()
                val dy = kotlin.math.sin(rad).toFloat()
                val half = (kotlin.math.abs(layoutWidth * dx) + kotlin.math.abs(layoutHeight * dy)) / 2f
                basePaint.shader = android.graphics.LinearGradient(
                    cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half,
                    cfg.colorHex, cfg.gradientEndColorHex, android.graphics.Shader.TileMode.CLAMP
                )
                basePaint.color = Color.WHITE
            }
            mainLayout.draw(canvas)
        }

        companion object {
            fun create(context: Context, cfg: TextLayerConfig, docWidth: Float): TextRenderSpec {
                val unit = LayerRenderer.textUnit(docWidth)
                val paint = LayerRenderer.buildTextPaint(context, cfg, docWidth)
                val width = LayerRenderer.textLayoutWidth(cfg, paint, docWidth)
                val layout = LayerRenderer.buildTextLayout(cfg, paint, width)
                return TextRenderSpec(cfg, unit, paint, layout, layout.width.toFloat(), layout.height.toFloat())
            }
        }
    }

    /** Document pixels per text "unit": sizes are designed for a 500 px wide document. */
    private fun textUnit(docWidth: Float): Float = (docWidth / 500f).coerceAtLeast(1f)

    private fun buildTextPaint(context: Context, cfg: TextLayerConfig, docWidth: Float): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = cfg.fontSizeSp * textUnit(docWidth)
            color = cfg.colorHex
            style = Paint.Style.FILL
            letterSpacing = cfg.letterSpacingEm
            isUnderlineText = cfg.isUnderline

            val fontItem = AvailableFonts.find { it.name.equals(cfg.fontName, ignoreCase = true) }
            val base = if (fontItem?.fontResId != null) {
                try {
                    ResourcesCompat.getFont(context, fontItem.fontResId) ?: Typeface.DEFAULT
                } catch (e: Exception) {
                    Typeface.DEFAULT
                }
            } else {
                Typeface.DEFAULT
            }
            val style = (if (cfg.isBold) Typeface.BOLD else 0) or (if (cfg.isItalic) Typeface.ITALIC else 0)
            typeface = if (style != 0) Typeface.create(base, style) else base
            // Fonts without a real bold / italic face get a synthetic one.
            if (cfg.isBold && typeface?.isBold != true) isFakeBoldText = true
            if (cfg.isItalic && typeface?.isItalic != true) textSkewX = -0.22f
        }

    /**
     * Width of the text box: as wide as the longest line needs (plus room for outline / italic),
     * never wider than [TextLayerConfig.maxLineWidthPercent] of the document. Long lines wrap.
     */
    private fun textLayoutWidth(cfg: TextLayerConfig, paint: TextPaint, docWidth: Float): Int {
        val maxWidth = (docWidth * (cfg.maxLineWidthPercent.coerceIn(10f, 100f) / 100f)).coerceAtLeast(1f)
        val extra = cfg.effectiveStrokeDp * 3f * textUnit(docWidth) + (if (cfg.isItalic) paint.textSize * 0.25f else 0f) + 2f
        val desired = StaticLayout.getDesiredWidth(cfg.text, paint) + extra
        return kotlin.math.ceil(minOf(maxWidth, desired)).toInt().coerceAtLeast(1)
    }

    private fun buildTextLayout(cfg: TextLayerConfig, paint: TextPaint, width: Int): StaticLayout {
        // Left / right are visual sides: for right-to-left text (Arabic) "normal" is the right side.
        val rtl = cfg.text.isNotEmpty() && TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(cfg.text, 0, cfg.text.length)
        val layoutAlign = when (cfg.alignment) {
            TextAlignment.LEFT -> if (rtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> if (rtl) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            StaticLayout.Builder.obtain(cfg.text, 0, cfg.text.length, paint, width)
                .setAlignment(layoutAlign)
                .setLineSpacing(0f, cfg.lineSpacingMultiplier)
                .setIncludePad(true)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(cfg.text, paint, width, layoutAlign, cfg.lineSpacingMultiplier, 0f, true)
        }
    }

    /**
     * Unscaled document-space size (width, height) of a text layer's box, i.e. the rectangle the
     * renderer centres on the layer position before applying scale and rotation (including the
     * background box when enabled), used for selection frames and hit testing.
     */
    fun measureTextLayer(context: Context, layer: Layer, docWidth: Float): Pair<Float, Float> {
        // Vector shapes: their box.
        if (layer.type == LayerType.SHAPE) return layer.shapeConfig.width.coerceAtLeast(1f) to layer.shapeConfig.height.coerceAtLeast(1f)
        val spec = TextRenderSpec.create(context, layer.textConfig, docWidth)
        val p = spec.paddingPx * 2f
        return (spec.layoutWidth + p).coerceAtLeast(1f) to (spec.layoutHeight + p).coerceAtLeast(1f)
    }

    /**
     * Renders the mask exactly as the compositor applies it (feather + density) into a
     * [width] x [height] ARGB bitmap whose alpha channel is the effective mask.
     */
    /** The mask exactly as rendered (moved with the layer, feathered, density), at [width] x [height]. */
    fun renderEffectiveMask(layer: Layer, width: Int, height: Int): Bitmap? {
        val mask = layer.maskBitmap ?: return null
        if (mask.isRecycled) return null
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.WHITE)
        applyLayerMask(Canvas(out), layer.copy(isMaskEnabled = true), width, height, width, height, useCache = false)
        return out
    }

    /**
     * Multiplies the canvas content by the layer mask (DST_IN). Layer masks live in DOCUMENT space
     * ([docW] x [docH]); a linked mask is moved with the layer, and the result is drawn at the
     * render target size.
     */
    private fun applyLayerMask(
        canvas: Canvas,
        layer: Layer,
        targetWidth: Int,
        targetHeight: Int,
        docW: Int,
        docH: Int,
        useCache: Boolean = true
    ) {
        if (layer.maskBitmap == null || !layer.isMaskEnabled) return
        val eff = effectiveMask(layer, targetWidth, targetHeight, docW, docH, useCache) ?: return
        val maskPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        canvas.drawBitmap(eff, 0f, 0f, maskPaint)
        if (!useCache && !eff.isRecycled) eff.recycle()
    }

    /**
     * Draws canvas-sized [layerBitmap] onto [target] (drawn through [canvas]) with [mode] and
     * [opacity]. Blend modes Android lacks (Linear Light) are computed per pixel.
     */
    private fun drawBlended(
        canvas: Canvas, target: Bitmap, layerBitmapIn: Bitmap, mode: BlendModeType, opacity: Float, paint: Paint,
        blendIf: com.example.data.model.BlendIf = com.example.data.model.BlendIf(),
        fill: Float = 1f, channels: Int = 7, knockBase: Bitmap? = null
    ) {
        // Blend If: the layer's pixels fade out by their own value and the value under them.
        val layerBitmap = if (blendIf.isIdentity()) layerBitmapIn else BlendIfEngine.apply(layerBitmapIn, target, blendIf)
        try {
            val m = if (mode == BlendModeType.PASS_THROUGH) BlendModeType.NORMAL else mode
            if (fill < 0.999f || (channels and 7) != 7 || knockBase != null) {
                // Fill, Advanced Blending channels and knockout are composited per pixel.
                BlendMath.compose(target, layerBitmap, m, opacity, fill, channels, knockBase)
            } else {
                drawBlendedPlain(canvas, target, layerBitmap, m, opacity, paint)
            }
        } finally {
            if (layerBitmap !== layerBitmapIn && !layerBitmap.isRecycled) layerBitmap.recycle()
        }
    }

    /**
     * Draws [layer]'s bitmap with its Layer Style: Drop Shadow and Outer Glow under it, Inner
     * Glow and Stroke into it (Fill fades only the layer's own pixels), then the layer with all
     * its blending options.
     */
    private fun drawStyled(canvas: Canvas, target: Bitmap, bmpIn: Bitmap, layer: Layer, paint: Paint, scale: Float, knockBase: Bitmap?) {
        val st = layer.style
        if (st.isEmpty()) { drawLayerBlended(canvas, target, bmpIn, layer, paint, knockBase); return }
        for ((fx, mode) in LayerStyles.behind(bmpIn, st, scale)) {
            try { drawBlended(canvas, target, fx, mode, layer.opacity, paint) } finally { fx.recycle() }
        }
        val bmp = if (bmpIn.isMutable) bmpIn else bmpIn.copy(Bitmap.Config.ARGB_8888, true)
        try {
            LayerStyles.applyOnLayer(bmp, st, scale, layer.fillOpacity)
            drawBlended(canvas, target, bmp, layer.blendMode, layer.opacity, paint, layer.blendIf, 1f, layer.blendChannels, knockBase)
        } finally {
            if (bmp !== bmpIn) bmp.recycle()
        }
    }

    /** Draws [layer]'s bitmap with all its blending options (mode, opacity, Fill, Blend If, channels). */
    private fun drawLayerBlended(canvas: Canvas, target: Bitmap, bmp: Bitmap, layer: Layer, paint: Paint, knockBase: Bitmap? = null) =
        drawBlended(canvas, target, bmp, layer.blendMode, layer.opacity, paint, layer.blendIf,
            layer.fillOpacity, layer.blendChannels, knockBase)

    private fun drawBlendedPlain(canvas: Canvas, target: Bitmap, layerBitmap: Bitmap, mode: BlendModeType, opacity: Float, paint: Paint) {
        if (mode == BlendModeType.LINEAR_LIGHT) {
            FrequencySeparation.linearLight(target, layerBitmap, opacity)
            return
        }
        // Modes the platform lacks (or lacks before Android 10) are computed per pixel.
        if (BlendMath.needsSoftware(mode, 1f, 7, false)) {
            BlendMath.compose(target, layerBitmap, mode, opacity)
            return
        }
        paint.alpha = (opacity * 255).toInt().coerceIn(0, 255)
        applyBlendMode(paint, mode)
        canvas.drawBitmap(layerBitmap, 0f, 0f, paint)
    }

    /**
     * Pass Through group: [after] (the members drawn straight onto the image below) replaces
     * [composite] where the group shows, by its opacity and mask; elsewhere [before] stays.
     */
    private fun mixPassThrough(composite: Bitmap, before: Bitmap, after: Bitmap, layer: Layer, docW: Int, docH: Int) {
        val w = composite.width; val h = composite.height
        val op = layer.opacity.coerceIn(0f, 1f)
        val cov = if (layer.maskBitmap != null && layer.isMaskEnabled) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            applyLayerMask(Canvas(it), layer, w, h, docW, docH)
        } else null
        try {
            if (cov == null && op >= 0.999f) {
                Canvas(composite).drawBitmap(after, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) })
                return
            }
            ImageProcessor.parallelRows(h) { y0, y1 ->
                val a = IntArray(w); val b = IntArray(w); val c = if (cov != null) IntArray(w) else null
                for (y in y0 until y1) {
                    before.getPixels(a, 0, w, 0, y, w, 1)
                    after.getPixels(b, 0, w, 0, y, w, 1)
                    if (c != null) cov!!.getPixels(c, 0, w, 0, y, w, 1)
                    for (x in 0 until w) {
                        val t = op * (if (c != null) (c[x] ushr 24) / 255f else 1f)
                        if (t > 0f) a[x] = if (t >= 1f) b[x] else mixArgb(a[x], b[x], t)
                    }
                    composite.setPixels(a, 0, w, 0, y, w, 1)
                }
            }
        } finally { cov?.recycle() }
    }


    /** Applies [layer]'s adjustments, filter and LUT (its "look") to [input]; returns [input] or a new bitmap. */
    /**
     * Longest side, in source pixels, at which [layer] must be decoded to be drawn sharp: its size
     * on the document (with its scale) times the render scale. At least 64, at most 4096.
     */
    fun sourcePixelsNeeded(layer: Layer, scaleRatio: Float): Int {
        val w = layer.intrinsicDocumentWidth() * kotlin.math.abs(layer.scaleX)
        val h = layer.intrinsicDocumentHeight() * kotlin.math.abs(layer.scaleY)
        return kotlin.math.ceil(max(w, h) * scaleRatio).toInt().coerceIn(64, 4096)
    }

    suspend fun applyLayerLook(input: Bitmap, layer: Layer): Bitmap = applyLook(input, layer, coroutineContext[Job])

    private fun applyBlendMode(paint: Paint, mode: BlendModeType) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            paint.blendMode = when (mode) {
                BlendModeType.NORMAL -> android.graphics.BlendMode.SRC_OVER
                BlendModeType.MULTIPLY -> android.graphics.BlendMode.MULTIPLY
                BlendModeType.SCREEN -> android.graphics.BlendMode.SCREEN
                BlendModeType.OVERLAY -> android.graphics.BlendMode.OVERLAY
                BlendModeType.DARKEN -> android.graphics.BlendMode.DARKEN
                BlendModeType.LIGHTEN -> android.graphics.BlendMode.LIGHTEN
                BlendModeType.SOFT_LIGHT -> android.graphics.BlendMode.SOFT_LIGHT
                BlendModeType.HARD_LIGHT -> android.graphics.BlendMode.HARD_LIGHT
                BlendModeType.DIFFERENCE -> android.graphics.BlendMode.DIFFERENCE
                BlendModeType.ADD -> android.graphics.BlendMode.PLUS
                BlendModeType.COLOR_DODGE -> android.graphics.BlendMode.COLOR_DODGE
                BlendModeType.COLOR_BURN -> android.graphics.BlendMode.COLOR_BURN
                BlendModeType.EXCLUSION -> android.graphics.BlendMode.EXCLUSION
                BlendModeType.HUE -> android.graphics.BlendMode.HUE
                BlendModeType.SATURATION -> android.graphics.BlendMode.SATURATION
                BlendModeType.COLOR -> android.graphics.BlendMode.COLOR
                BlendModeType.LUMINOSITY -> android.graphics.BlendMode.LUMINOSITY
                // Computed per pixel (BlendMath); never drawn by the platform.
                else -> android.graphics.BlendMode.SRC_OVER
            }
        } else {
            paint.xfermode = when (mode) {
                BlendModeType.NORMAL -> PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
                BlendModeType.MULTIPLY -> PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
                BlendModeType.SCREEN -> PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                BlendModeType.OVERLAY -> PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
                BlendModeType.DARKEN -> PorterDuffXfermode(PorterDuff.Mode.DARKEN)
                BlendModeType.LIGHTEN -> PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
                BlendModeType.ADD -> PorterDuffXfermode(PorterDuff.Mode.ADD)
                // On API < 29, unsupported modes safely fallback to clean normal composition rather than garbled XOR/OVERLAY
                // The rest are computed per pixel (BlendMath) on API < 29.
                else -> PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
            }
        }
    }
}
