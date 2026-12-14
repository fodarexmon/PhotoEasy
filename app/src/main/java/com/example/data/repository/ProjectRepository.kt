package com.example.data.repository

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.R
import com.example.data.model.BlendModeType
import com.example.data.model.ColorAdjustments
import com.example.data.model.FilterType
import com.example.data.model.Layer
import com.example.data.model.LayerType
import com.example.data.model.Project
import com.example.data.model.TextAlignment
import com.example.data.model.TextLayerConfig
import com.example.engine.LayerRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

import com.example.data.model.ProjectSummary

class ProjectRepository(private val context: Context) {

    companion object {
        /** Before/After images: before_<layerId>_<w>_<h>.<ext>. */
        const val BEFORE_PREFIX = "before_"
        /** Marker in protected file names: keep the Before image of this layer id. */
        const val BEFORE_KEEP_PREFIX = "keep-before:"
        /** Smart filter masks: sfmask_<layerId>.png. */
        const val SMART_MASK_PREFIX = "sfmask_"
        fun beforeLayerId(fileName: String): String? =
            if (!fileName.startsWith(BEFORE_PREFIX)) null
            else fileName.removePrefix(BEFORE_PREFIX).substringBefore('_').takeIf { it.isNotEmpty() }
    }


    val projectsDir: File
        get() = File(context.filesDir, "projects").apply { if (!exists()) mkdirs() }

    fun getProjectDir(projectId: String): File =
        File(projectsDir, projectId).apply { if (!exists()) mkdirs() }

    private inline fun <reified T : Enum<T>> safeValueOf(value: String?, default: T): T {
        if (value.isNullOrEmpty()) return default
        return try {
            enumValueOf<T>(value)
        } catch (e: Exception) {
            default
        }
    }

    suspend fun getProjectSummaries(): List<ProjectSummary> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ProjectSummary>()
        val dirs = projectsDir.listFiles { file -> file.isDirectory } ?: return@withContext emptyList()

        for (dir in dirs) {
            val projectFile = File(dir, "project.json")
            val tmpFile = File(dir, "project.json.tmp")
            val targetFile = when {
                projectFile.exists() -> projectFile
                tmpFile.exists() -> tmpFile
                else -> null
            }
            if (targetFile != null) {
                try {
                    val jsonStr = targetFile.readText()
                    val summary = parseProjectSummaryJson(jsonStr)
                    list.add(summary)
                } catch (e: Exception) {
                    // Try fallback if primary was corrupt
                    if (targetFile == projectFile && tmpFile.exists()) {
                        try {
                            val summary = parseProjectSummaryJson(tmpFile.readText())
                            list.add(summary)
                        } catch (e2: Exception) {
                            e2.printStackTrace()
                        }
                    } else {
                        e.printStackTrace()
                    }
                }
            }
        }

        list.sortedByDescending { it.updatedAt }
    }

    suspend fun getProjectById(projectId: String): Project? = withContext(Dispatchers.IO) {
        val dir = File(projectsDir, projectId)
        val projectFile = File(dir, "project.json")
        val tmpFile = File(dir, "project.json.tmp")
        val targetFile = when {
            projectFile.exists() -> projectFile
            tmpFile.exists() -> tmpFile
            else -> null
        } ?: return@withContext null

        try {
            val jsonStr = targetFile.readText()
            parseProjectJson(jsonStr, dir)
        } catch (e: Exception) {
            if (targetFile == projectFile && tmpFile.exists()) {
                try {
                    parseProjectJson(tmpFile.readText(), dir)
                } catch (e2: Exception) {
                    e2.printStackTrace()
                    null
                }
            } else {
                e.printStackTrace()
                null
            }
        }
    }

    /**
     * Masks are persisted as opaque grayscale PNG (white = reveal). Encoding ALPHA_8 bitmaps
     * directly is codec-dependent, so the alpha channel is written into RGB explicitly.
     */
    private fun encodeMaskAsGray(mask: Bitmap): Bitmap {
        val w = mask.width
        val h = mask.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            mask.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val a = (row[x] ushr 24) and 0xFF
                row[x] = (0xFF shl 24) or (a shl 16) or (a shl 8) or a
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        return out
    }

    /**
     * Decodes a persisted mask into a MUTABLE ALPHA_8 bitmap so it can be edited after reopening.
     * New files store the mask in the gray channel; legacy files may store it in alpha.
     */
    private fun decodeMask(file: File, storedAsGray: Boolean): Bitmap? {
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        ) ?: return null
        val useGray = storedAsGray || !decoded.hasAlpha()
        val w = decoded.width
        val h = decoded.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val row = IntArray(w)
        for (y in 0 until h) {
            decoded.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                val v = if (useGray) (p shr 16) and 0xFF else (p ushr 24) and 0xFF
                row[x] = v shl 24
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        decoded.recycle()
        return out
    }

    /**
     * Content hash of each mask as last written to (or read from) disk, keyed by "projectId/layerId".
     * Lets autosave skip re-encoding unchanged masks, which is the most expensive part of a save.
     */
    private val savedMaskHashes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun maskHash(mask: Bitmap): Long? = try {
        val bytes = ByteArray(mask.rowBytes * mask.height)
        mask.copyPixelsToBuffer(java.nio.ByteBuffer.wrap(bytes))
        val crc = java.util.zip.CRC32()
        crc.update(bytes)
        crc.value xor (mask.width.toLong() shl 40) xor (mask.height.toLong() shl 20)
    } catch (_: Throwable) {
        null
    }

    private fun commitTmpFile(tmpFile: File, target: File): Boolean =
        tmpFile.renameTo(target) || run { if (target.exists() && !target.delete()) false else tmpFile.renameTo(target) }

    /**
     * @param protectedFileNames file names inside the project directory that must survive orphan
     * cleanup even though the current layer stack does not reference them (e.g. undo history).
     */
    suspend fun saveProject(project: Project, protectedFileNames: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        try {
            val projDir = File(projectsDir, project.id).apply { if (!exists()) mkdirs() }
            project.updatedAt = System.currentTimeMillis()

            val activeLayerFiles = mutableSetOf<String>()

            // Save layer bitmaps & build JSON
            val jsonObj = JSONObject().apply {
                put("schemaVersion", 5)
                put("id", project.id)
                put("name", project.name)
                put("width", project.width)
                put("height", project.height)
                if (project.guidesX.isNotEmpty()) put("guidesX", JSONArray().apply { project.guidesX.forEach { put(it.toDouble()) } })
                if (project.guidesY.isNotEmpty()) put("guidesY", JSONArray().apply { project.guidesY.forEach { put(it.toDouble()) } })
                put("createdAt", project.createdAt)
                put("updatedAt", project.updatedAt)

                val layersArray = JSONArray()
                for (layer in project.layers) {
                    val layerObj = JSONObject().apply {
                        put("id", layer.id)
                        put("name", layer.name)
                        put("type", layer.type.name)
                        put("opacity", layer.opacity.toDouble())
                        put("isVisible", layer.isVisible)
                        put("isLocked", layer.isLocked)
                        put("blendMode", layer.blendMode.name)
                        put("positionX", layer.positionX.toDouble())
                        put("positionY", layer.positionY.toDouble())
                        put("scaleX", layer.scaleX.toDouble())
                        put("scaleY", layer.scaleY.toDouble())
                        put("rotation", layer.rotation.toDouble())
                        put("skewX", layer.skewX.toDouble())
                        put("skewY", layer.skewY.toDouble())
                        layer.distort?.takeIf { it.size == 8 }?.let { d ->
                            put("distort", JSONArray().apply { d.forEach { v -> put(v.toDouble()) } })
                        }
                        put("colorFillHex", layer.colorFillHex)
                        put("filter", layer.filter.name)
                        put("filterIntensity", layer.filterIntensity.toDouble())
                        layer.lutId?.let { put("lutId", it) }
                        if (layer.type == LayerType.ADJUSTMENT) {
                            put("adjustmentKind", layer.adjustmentKind.name)
                            put("adjustmentParams", com.example.engine.AdjustmentLayerEngine.toJson(layer.adjustmentParams))
                        }
                        layer.exifTags?.takeIf { it.isNotEmpty() }?.let { tags ->
                            put("exifTags", JSONObject().apply { tags.forEach { (k, v) -> put(k, v) } })
                        }

                        // Save adjustments config
                        val adj = layer.adjustments
                        val adjObj = com.example.engine.AdjustmentsJson.toJson(adj)
                        put("adjustments", adjObj)

                        // Save text config
                        val textObj = JSONObject().apply {
                            put("text", layer.textConfig.text)
                            put("fontName", layer.textConfig.fontName)
                            put("fontSizeSp", layer.textConfig.fontSizeSp.toDouble())
                            put("colorHex", layer.textConfig.colorHex)
                            put("strokeColorHex", layer.textConfig.strokeColorHex)
                            put("strokeWidthDp", layer.textConfig.strokeWidthDp.toDouble())
                            put("alignment", layer.textConfig.alignment.name)
                            put("shadowColorHex", layer.textConfig.shadowColorHex)
                            put("shadowRadiusDp", layer.textConfig.shadowRadiusDp.toDouble())
                            put("shadowDxDp", layer.textConfig.shadowDxDp.toDouble())
                            put("shadowDyDp", layer.textConfig.shadowDyDp.toDouble())
                            put("outerGlowColorHex", layer.textConfig.outerGlowColorHex)
                            put("outerGlowRadiusDp", layer.textConfig.outerGlowRadiusDp.toDouble())
                            put("lineSpacingMultiplier", layer.textConfig.lineSpacingMultiplier.toDouble())
                            put("letterSpacingEm", layer.textConfig.letterSpacingEm.toDouble())
                            put("maxLineWidthPercent", layer.textConfig.maxLineWidthPercent.toDouble())
                            put("isBold", layer.textConfig.isBold)
                            put("isItalic", layer.textConfig.isItalic)
                            put("isUnderline", layer.textConfig.isUnderline)
                            put("shadowOpacity", layer.textConfig.shadowOpacity.toDouble())
                            put("glowOpacity", layer.textConfig.glowOpacity.toDouble())
                            put("backgroundEnabled", layer.textConfig.backgroundEnabled)
                            put("backgroundColorHex", layer.textConfig.backgroundColorHex)
                            put("backgroundOpacity", layer.textConfig.backgroundOpacity.toDouble())
                            put("backgroundPadding", layer.textConfig.backgroundPadding.toDouble())
                            put("backgroundCorner", layer.textConfig.backgroundCorner.toDouble())
                            put("gradientEnabled", layer.textConfig.gradientEnabled)
                            put("gradientEndColorHex", layer.textConfig.gradientEndColorHex)
                            put("gradientAngle", layer.textConfig.gradientAngle.toDouble())
                            put("strokeEnabled", layer.textConfig.strokeEnabled)
                            put("glowEnabled", layer.textConfig.glowEnabled)
                            put("shadowEnabled", layer.textConfig.shadowEnabled)
                        }
                        put("textConfig", textObj)
                        if (layer.type == LayerType.SHAPE) put("shapeConfig", shapeToJson(layer.shapeConfig))

                        // Save bitmap if present (using dirty flag, transactional save & WebP format)
                        layer.bitmap?.let { bmp ->
                            // Lossless only: WEBP_LOSSLESS on API 30+, PNG below (the old lossy WEBP
                            // fallback degraded the layer a little more on every save).
                            val losslessWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                            val preferredFileName = if (losslessWebp) "layer_${layer.id}.webp" else "layer_${layer.id}.png"
                            val legacyFileName = if (losslessWebp) "layer_${layer.id}.png" else "layer_${layer.id}.webp"
                            val preferredFile = File(projDir, preferredFileName)
                            val legacyFile = File(projDir, legacyFileName)

                            val actualFileName = if (preferredFile.exists() && !layer.isBitmapDirty) {
                                preferredFileName
                            } else if (legacyFile.exists() && !layer.isBitmapDirty) {
                                legacyFileName
                            } else {
                                val tmpFileName = "$preferredFileName.tmp"
                                val tmpFile = File(projDir, tmpFileName)
                                val compressFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG
                                FileOutputStream(tmpFile).use { out ->
                                    // Lossless either way; a low effort keeps autosave quick (this file is
                                    // the editing preview, re-encoded after every change of the layer).
                                    if (!bmp.compress(compressFormat, if (compressFormat == Bitmap.CompressFormat.PNG) 100 else 20, out)) throw java.io.IOException("Layer encoding failed")
                                    out.flush(); out.fd.sync()
                                }
                                val committed = tmpFile.renameTo(preferredFile) || run { if (preferredFile.exists() && !preferredFile.delete()) false else tmpFile.renameTo(preferredFile) }
                                if (!committed) throw java.io.IOException("Layer file commit failed")
                                layer.isBitmapDirty = false
                                preferredFileName
                            }

                            activeLayerFiles.add(actualFileName)
                            put("bitmapFile", actualFileName)
                        }

                        layer.sourceAssetPath?.let { sourcePath ->
                            put("sourceAssetPath", sourcePath)
                            put("originalWidth", layer.originalWidth)
                            put("originalHeight", layer.originalHeight)
                            put("contentWidth", layer.intrinsicDocumentWidth().toDouble())
                            put("contentHeight", layer.intrinsicDocumentHeight().toDouble())
                            // Mark source asset as active if it's stored inside project dir
                            val sourceFileName = File(sourcePath).name
                            activeLayerFiles.add(sourceFileName)
                        }

                        put("isMaskEnabled", layer.isMaskEnabled)
                        put("isEditingMask", layer.isEditingMask)
                        put("maskDensity", layer.maskDensity.toDouble())
                        put("maskFeather", layer.maskFeather.toDouble())
                        put("isMaskLinked", layer.isMaskLinked)
                        put("isClipped", layer.isClipped)
                        put("isSticker", layer.isSticker)
                        if (layer.isEffectResult) put("isEffectResult", true)
                        layer.parentId?.let { put("parentId", it) }
                        if (layer.isSmartObject) {
                            put("smartObject", true)
                            if (!layer.smartFiltersVisible) put("smartFiltersVisible", false)
                            put("smartFilters", JSONArray().apply {
                                layer.smartFilters.forEach { f ->
                                    put(JSONObject().apply {
                                        put("id", f.id); put("effect", f.effect.name)
                                        put("enabled", f.enabled); put("opacity", f.opacity.toDouble()); put("blend", f.blendMode.name)
                                        val p = f.params
                                        put("p1", p.p1.toDouble()); put("p2", p.p2.toDouble()); put("p3", p.p3.toDouble())
                                        put("cx", p.centerX.toDouble()); put("cy", p.centerY.toDouble()); put("mode", p.mode)
                                        put("angle", p.angle.toDouble()); put("fade", p.fade.toDouble())
                                        put("p4", p.p4.toDouble()); put("p5", p.p5.toDouble()); put("p6", p.p6.toDouble())
                                        put("p7", p.p7.toDouble()); put("p8", p.p8.toDouble()); put("halo", p.halo)
                                    })
                                }
                            })
                            // The filter mask, as a grey PNG next to the project.
                            val sfName = "$SMART_MASK_PREFIX${layer.id}.png"
                            val sfFile = File(projDir, sfName)
                            val m = layer.smartFilterMask?.takeIf { !it.isRecycled }
                            if (m != null) {
                                val grey = encodeMaskAsGray(m)
                                try {
                                    val tmp = File(projDir, "$sfName.tmp")
                                    FileOutputStream(tmp).use { out -> grey.compress(Bitmap.CompressFormat.PNG, 100, out); out.flush(); out.fd.sync() }
                                    if (sfFile.exists()) sfFile.delete()
                                    tmp.renameTo(sfFile)
                                } finally { grey.recycle() }
                                put("smartFilterMask", sfName)
                            } else if (sfFile.exists()) sfFile.delete()
                        }
                        if (!layer.blendIf.isIdentity()) put("blendIf", JSONObject().apply {
                            val b = layer.blendIf
                            put("channel", b.channel)
                            put("t", JSONArray(listOf(b.thisLow0, b.thisLow1, b.thisHigh0, b.thisHigh1).map { it.toDouble() }))
                            put("u", JSONArray(listOf(b.underLow0, b.underLow1, b.underHigh0, b.underHigh1).map { it.toDouble() }))
                            // Every channel's ranges (newer projects); "t"/"u" keep the edited one for older versions.
                            if (b.ranges != null) put("ch", JSONArray(b.all().map { r ->
                                JSONArray(listOf(r.thisLow0, r.thisLow1, r.thisHigh0, r.thisHigh1,
                                    r.underLow0, r.underLow1, r.underHigh0, r.underHigh1).map { it.toDouble() })
                            }))
                        })
                        if (layer.fillOpacity < 0.999f) put("fillOpacity", layer.fillOpacity.toDouble())
                        if (layer.blendChannels != 7) put("blendChannels", layer.blendChannels)
                        if (layer.knockout != 0) put("knockout", layer.knockout)
                        if (!layer.style.isEmpty()) put("style", JSONObject().apply {
                            val st = layer.style
                            put("sh", st.shadowOn); put("shC", st.shadowColor); put("shO", st.shadowOpacity.toDouble())
                            put("shA", st.shadowAngle.toDouble()); put("shD", st.shadowDistance.toDouble())
                            put("shS", st.shadowSpread.toDouble()); put("shZ", st.shadowSize.toDouble())
                            put("og", st.glowOn); put("ogC", st.glowColor); put("ogO", st.glowOpacity.toDouble())
                            put("ogS", st.glowSpread.toDouble()); put("ogZ", st.glowSize.toDouble())
                            put("ig", st.innerGlowOn); put("igC", st.innerGlowColor); put("igO", st.innerGlowOpacity.toDouble())
                            put("igS", st.innerGlowChoke.toDouble()); put("igZ", st.innerGlowSize.toDouble()); put("igM", st.innerGlowCenter)
                            put("st", st.strokeOn); put("stC", st.strokeColor); put("stO", st.strokeOpacity.toDouble())
                            put("stZ", st.strokeSize.toDouble()); put("stP", st.strokePosition)
                        })
                        if (layer.isCollapsed) put("isCollapsed", true)
                        layer.maskAnchor?.let { a ->
                            put("maskAnchor", JSONObject().apply {
                                put("x", a.x.toDouble()); put("y", a.y.toDouble())
                                put("scaleX", a.scaleX.toDouble()); put("scaleY", a.scaleY.toDouble())
                                put("rotation", a.rotation.toDouble())
                            })
                        }
                        layer.maskBitmap?.let { maskBmp ->
                            if (!maskBmp.isRecycled) {
                                val maskFileName = "mask_${layer.id}.png"
                                val maskFile = File(projDir, maskFileName)
                                val tmpMaskFile = File(projDir, "$maskFileName.tmp")
                                val hashKey = "${project.id}/${layer.id}"
                                val currentHash = maskHash(maskBmp)
                                val unchanged = currentHash != null && savedMaskHashes[hashKey] == currentHash && maskFile.exists()
                                if (!unchanged) {
                                    // Any failure aborts the whole save: the previous manifest and its
                                    // mask file stay intact instead of being orphan-cleaned.
                                    val grayMask = encodeMaskAsGray(maskBmp)
                                    try {
                                        FileOutputStream(tmpMaskFile).use { out ->
                                            if (!grayMask.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                                throw java.io.IOException("Mask encoding failed")
                                            }
                                            out.flush(); out.fd.sync()
                                        }
                                    } finally {
                                        grayMask.recycle()
                                    }
                                    if (!commitTmpFile(tmpMaskFile, maskFile)) throw java.io.IOException("Mask file commit failed")
                                    if (currentHash != null) savedMaskHashes[hashKey] = currentHash else savedMaskHashes.remove(hashKey)
                                }
                                activeLayerFiles.add(maskFileName)
                                put("maskFile", maskFileName)
                                put("maskFormat", "gray")
                            }
                        }
                    }
                    layersArray.put(layerObj)
                }
                put("layers", layersArray)
            }

            // Render thumbnail preview directly at 320px target size
            val thumbBmp = LayerRenderer.renderThumbnail(context, project.layers, project.width, project.height, 320)
            val thumbFile = File(projDir, "thumbnail.jpg")
            val tmpThumbFile = File(projDir, "thumbnail.jpg.tmp")
            FileOutputStream(tmpThumbFile).use { out ->
                if (!thumbBmp.compress(Bitmap.CompressFormat.JPEG, 85, out)) throw java.io.IOException("Thumbnail encoding failed")
                out.flush(); out.fd.sync()
            }
            if (!thumbBmp.isRecycled) {
                thumbBmp.recycle()
            }
            val thumbCommitted = tmpThumbFile.renameTo(thumbFile) || run { if (thumbFile.exists() && !thumbFile.delete()) false else tmpThumbFile.renameTo(thumbFile) }
            if (!thumbCommitted) throw java.io.IOException("Thumbnail commit failed")
            jsonObj.put("thumbnailPath", thumbFile.absolutePath)
            project.thumbnailPath = thumbFile.absolutePath

            // Write JSON atomically with fsync via temporary file
            val tmpJsonFile = File(projDir, "project.json.tmp")
            val targetJsonFile = File(projDir, "project.json")
            FileOutputStream(tmpJsonFile).use { out ->
                out.write(jsonObj.toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            val manifestCommitted = tmpJsonFile.renameTo(targetJsonFile) || run { if (targetJsonFile.exists() && !targetJsonFile.delete()) false else tmpJsonFile.renameTo(targetJsonFile) }
            if (!manifestCommitted) throw java.io.IOException("Project manifest commit failed")

            // CRITICAL: Cleanup orphaned files ONLY AFTER new manifest has been successfully committed
            val now = System.currentTimeMillis()
            val liveLayerIds = project.layers.map { it.id }.toSet()
            projDir.listFiles()?.forEach { file ->
                val name = file.name
                if (name.startsWith(SMART_MASK_PREFIX) && !name.endsWith(".tmp")) {
                    val id = name.removePrefix(SMART_MASK_PREFIX).removeSuffix(".png")
                    if (id !in liveLayerIds && (BEFORE_KEEP_PREFIX + id) !in protectedFileNames) file.delete()
                    return@forEach
                }
                // Before images of layers that no longer exist (and that history cannot bring back).
                if (name.startsWith(BEFORE_PREFIX) && !name.endsWith(".tmp")) {
                    val id = beforeLayerId(name)
                    if (id != null && id !in liveLayerIds && (BEFORE_KEEP_PREFIX + id) !in protectedFileNames) file.delete()
                    return@forEach
                }
                val isLayerAsset = (name.startsWith("layer_") || name.startsWith("mask_") || name.startsWith("source_")) && !name.endsWith(".tmp")
                if (isLayerAsset && name !in activeLayerFiles && name !in protectedFileNames) {
                    // Source assets may be written by an in-flight destructive edit that is not yet
                    // referenced by any layer; only delete them once they are clearly stale.
                    if (!name.startsWith("source_") || now - file.lastModified() > 60000) {
                        file.delete()
                    }
                } else if (name.endsWith(".tmp") && now - file.lastModified() > 60000) {
                    file.delete()
                }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Saves a layer's pixels from before its first pixel edit (Before/After) next to the project
     * as before_<layerId>_<contentW bits>_<contentH bits>.webp|png, replacing an older one.
     */
    suspend fun saveBeforeImage(projectId: String, layerId: String, before: com.example.data.model.LayerBefore): Boolean = withContext(Dispatchers.IO) {
        try {
            val dir = getProjectDir(projectId)
            if (!dir.exists()) return@withContext false
            if (before.bitmap.isRecycled) return@withContext false
            val ext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "webp" else "png"
            val name = "$BEFORE_PREFIX${layerId}_${Integer.toHexString(before.contentWidth.toRawBits())}_${Integer.toHexString(before.contentHeight.toRawBits())}.$ext"
            val file = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            if (!com.example.engine.ImageProcessor.saveLosslessBitmap(before.bitmap, tmp)) { tmp.delete(); return@withContext false }
            dir.listFiles()?.forEach { f -> if (f.name != name && f.name.startsWith("$BEFORE_PREFIX${layerId}_") && !f.name.endsWith(".tmp")) f.delete() }
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (e: Exception) {
            false
        }
    }

    /** The saved Before images of [layerIds] (see [saveBeforeImage]). */
    suspend fun loadBeforeImages(projectId: String, layerIds: Set<String>): Map<String, com.example.data.model.LayerBefore> = withContext(Dispatchers.IO) {
        val out = HashMap<String, com.example.data.model.LayerBefore>()
        try {
            getProjectDir(projectId).listFiles()?.forEach { f ->
                val name = f.name
                if (!name.startsWith(BEFORE_PREFIX) || name.endsWith(".tmp")) return@forEach
                val id = beforeLayerId(name) ?: return@forEach
                if (id !in layerIds) return@forEach
                val parts = name.removePrefix(BEFORE_PREFIX).substringBeforeLast('.').split('_')
                if (parts.size != 3) return@forEach
                val cw = java.lang.Float.intBitsToFloat(java.lang.Long.parseLong(parts[1], 16).toInt())
                val ch = java.lang.Float.intBitsToFloat(java.lang.Long.parseLong(parts[2], 16).toInt())
                val bmp = try {
                    BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
                } catch (e: OutOfMemoryError) { null } ?: return@forEach
                out[id] = com.example.data.model.LayerBefore(bmp, cw, ch)
            }
        } catch (e: Exception) {
            // Before/After of earlier sessions is a convenience: missing files are fine.
        }
        out
    }

    /**
     * Persists the active selection next to the project (selection.png, gray = selected) so it
     * survives closing the app. An empty selection removes the file. Unchanged masks are skipped.
     */
    suspend fun saveSelection(projectId: String, mask: Bitmap?): Boolean = withContext(Dispatchers.IO) {
        try {
            val dir = File(projectsDir, projectId)
            if (!dir.exists()) return@withContext false
            val file = File(dir, "selection.png")
            val key = "$projectId/__selection__"
            if (mask == null || mask.isRecycled || !com.example.engine.SelectionEngine.hasSelection(mask)) {
                if (file.exists()) file.delete()
                savedMaskHashes.remove(key)
                return@withContext true
            }
            val hash = maskHash(mask)
            if (hash != null && savedMaskHashes[key] == hash && file.exists()) return@withContext true
            val tmp = File(dir, "selection.png.tmp")
            val gray = encodeMaskAsGray(mask)
            try {
                FileOutputStream(tmp).use { out ->
                    if (!gray.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("Selection encoding failed")
                    out.flush(); out.fd.sync()
                }
            } finally {
                gray.recycle()
            }
            val ok = commitTmpFile(tmp, file)
            if (ok && hash != null) savedMaskHashes[key] = hash
            ok
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Loads the saved selection if it matches the canvas size, otherwise null. */
    suspend fun loadSelection(projectId: String, width: Int, height: Int): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val file = File(File(projectsDir, projectId), "selection.png")
            if (!file.exists()) return@withContext null
            val mask = decodeMask(file, storedAsGray = true) ?: return@withContext null
            if (mask.width != width || mask.height != height) {
                mask.recycle()
                return@withContext null
            }
            maskHash(mask)?.let { savedMaskHashes["$projectId/__selection__"] = it }
            mask
        } catch (e: Exception) {
            null
        }
    }

    /** Renames a project that is not open, rewriting only its manifest (no layer re-encoding). */
    suspend fun renameProject(projectId: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val dir = File(projectsDir, projectId)
            val manifest = File(dir, "project.json")
            if (!manifest.exists()) return@withContext false
            val obj = JSONObject(manifest.readText())
            obj.put("name", newName)
            obj.put("updatedAt", System.currentTimeMillis())
            val tmp = File(dir, "project.json.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(obj.toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            commitTmpFile(tmp, manifest)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Ids of saved projects with a layer that uses the LUT [lutId]. */
    suspend fun projectIdsUsingLut(lutId: String): Set<String> = withContext(Dispatchers.IO) {
        val out = HashSet<String>()
        projectsDir.listFiles { f -> f.isDirectory }?.forEach { dir ->
            val manifest = File(dir, "project.json")
            if (!manifest.exists()) return@forEach
            try {
                val layers = JSONObject(manifest.readText()).optJSONArray("layers") ?: return@forEach
                for (i in 0 until layers.length()) {
                    if (layers.optJSONObject(i)?.optString("lutId", "") == lutId) { out.add(dir.name); break }
                }
            } catch (_: Exception) {
            }
        }
        out
    }

    suspend fun deleteProject(projectId: String): Boolean = withContext(Dispatchers.IO) {
        val dir = File(projectsDir, projectId)
        if (dir.exists()) {
            dir.deleteRecursively()
        } else false
    }

    suspend fun createSampleProject(): Project = withContext(Dispatchers.IO) {
        val width = 1080
        val height = 1080
        val proj = Project(
            name = context.getString(R.string.sample_project_name),
            width = width,
            height = height
        )

        // Background Color Layer
        val bgLayer = Layer(
            id = "layer_bg",
            name = context.getString(R.string.layer_name_background),
            type = LayerType.COLOR_FILL,
            colorFillHex = 0xFF12131C.toInt()
        )

        // Sample Photo Graphics Layer
        val sampleBmp = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sampleBmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Draw sunset gradient sample circle
        paint.color = 0xFF6366F1.toInt()
        canvas.drawCircle(400f, 400f, 320f, paint)

        paint.color = 0xFF06B6D4.toInt()
        canvas.drawCircle(360f, 360f, 220f, paint)

        paint.color = 0xFFF59E0B.toInt()
        canvas.drawCircle(300f, 300f, 120f, paint)

        val imageLayer = Layer(
            id = "layer_sample_photo",
            name = context.getString(R.string.sample_layer_art),
            type = LayerType.IMAGE,
            bitmap = sampleBmp,
            scaleX = 1f,
            scaleY = 1f
        )

        // Text Layer in Arabic and English
        val textLayer = Layer(
            id = "layer_sample_text",
            name = context.getString(R.string.sample_layer_title),
            type = LayerType.TEXT,
            textConfig = TextLayerConfig(
                text = context.getString(R.string.sample_title_text),
                fontName = "Cairo",
                fontSizeSp = 36f,
                colorHex = 0xFFFFFFFF.toInt(),
                strokeColorHex = 0xFF6366F1.toInt(),
                strokeWidthDp = 2f,
                strokeEnabled = true,
                alignment = TextAlignment.CENTER
            ),
            positionY = 280f
        )

        proj.layers.addAll(listOf(bgLayer, imageLayer, textLayer))
        saveProject(proj)
        proj
    }

    /**
     * Exports canvas bitmap to user gallery / MediaStore as JPG or PNG
     */
    suspend fun exportToGallery(
        compositeBitmap: Bitmap,
        filename: String,
        isPng: Boolean,
        jpegQuality: Int
    ): Uri? = withContext(Dispatchers.IO) {
        try {
            val formatStr = if (isPng) "png" else "jpg"
            val mimeType = if (isPng) "image/png" else "image/jpeg"
            val displayName = "${filename}_${System.currentTimeMillis()}.$formatStr"

            var exportSuccessUri: Uri? = null

            // 1. First Attempt: Standard MediaStore (modern scoped storage on API 29+, or MediaStore provider on API 24-28 if permitted)
            try {
                val resolver = context.contentResolver
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PhotoEasy")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }

                val imageUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                if (imageUri != null) {
                    var writeSuccess = false
                    try {
                        resolver.openOutputStream(imageUri)?.use { stream ->
                            writeSuccess = compressBitmap(compositeBitmap, isPng, jpegQuality, stream)
                        }
                        if (writeSuccess) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                contentValues.clear()
                                contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                                resolver.update(imageUri, contentValues, null, null)
                            }
                            exportSuccessUri = imageUri
                        } else {
                            resolver.delete(imageUri, null, null)
                        }
                    } catch (e: Exception) {
                        try { resolver.delete(imageUri, null, null) } catch (_: Exception) {}
                    }
                }
            } catch (secEx: SecurityException) {
                // Expected on API 24-28 when runtime WRITE_EXTERNAL_STORAGE is not granted
                exportSuccessUri = null
            } catch (e: Exception) {
                exportSuccessUri = null
            }

            if (exportSuccessUri != null) {
                return@withContext exportSuccessUri
            }

            // 2. Fallback for API 24-28 (Android 7–9):
            // Try public directory if permission is granted, otherwise use app-specific external files directory
            // (context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)) which NEVER requires runtime permission on Android 4.4+ (API 19+)
            val targetDir: File = try {
                val publicPicturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val photoEasyDir = File(publicPicturesDir, "PhotoEasy")
                if (photoEasyDir.exists() || photoEasyDir.mkdirs()) photoEasyDir else context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            } catch (e: Exception) {
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            }

            val imageFile = File(targetDir, displayName)
            var writeSuccess = false
            try {
                FileOutputStream(imageFile).use { outStream ->
                    writeSuccess = compressBitmap(compositeBitmap, isPng, jpegQuality, outStream)
                }
                if (writeSuccess) {
                    try {
                        android.media.MediaScannerConnection.scanFile(
                            context,
                            arrayOf(imageFile.absolutePath),
                            arrayOf(mimeType),
                            null
                        )
                    } catch (scanEx: Exception) {
                        scanEx.printStackTrace()
                    }

                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        imageFile
                    )
                } else {
                    if (imageFile.exists()) imageFile.delete()
                    null
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (imageFile.exists()) imageFile.delete()
                null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Saves an already encoded export file.
     * - [target] (a document the user created with "Save to Files") receives the bytes directly.
     * - [treeUri] (a folder picked for "each layer separately") gets a new document named [displayName].
     * - Otherwise the file goes to the gallery (Pictures/PhotoEasy), with the same Android 7-9
     *   fallback as before. Returns the saved file's Uri, or null on failure.
     */
    suspend fun saveExportFile(
        encoded: File,
        displayName: String,
        mimeType: String,
        target: Uri? = null,
        treeUri: Uri? = null
    ): Uri? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        fun copyInto(uri: Uri): Boolean = try {
            resolver.openOutputStream(uri, "w")?.use { out -> encoded.inputStream().use { it.copyTo(out) }; out.flush(); true } ?: false
        } catch (e: Exception) {
            false
        }
        try {
            if (target != null) return@withContext if (copyInto(target)) target else null
            if (treeUri != null) {
                val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, android.provider.DocumentsContract.getTreeDocumentId(treeUri)
                )
                val doc = android.provider.DocumentsContract.createDocument(resolver, parent, mimeType, displayName)
                    ?: return@withContext null
                return@withContext if (copyInto(doc)) doc else null
            }
            // Gallery (MediaStore).
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PhotoEasy")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    if (copyInto(uri)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            values.clear()
                            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                        }
                        return@withContext uri
                    }
                    try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
            // Android 7-9 without the storage permission: public Pictures if possible, else app storage.
            val dir: File = try {
                val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "PhotoEasy")
                if (pub.exists() || pub.mkdirs()) pub else context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            } catch (e: Exception) {
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            }
            var file = File(dir, displayName)
            if (file.exists()) {
                val dot = displayName.lastIndexOf('.')
                val base = if (dot > 0) displayName.substring(0, dot) else displayName
                val ext = if (dot > 0) displayName.substring(dot) else ""
                var k = 1
                while (file.exists()) { file = File(dir, "${base}_$k$ext"); k++ }
            }
            encoded.copyTo(file, overwrite = true)
            try {
                android.media.MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType), null)
            } catch (_: Exception) {
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun compressBitmap(bmp: Bitmap, isPng: Boolean, quality: Int, outStream: OutputStream): Boolean {
        return try {
            val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val qual = if (isPng) 100 else quality.coerceIn(10, 100)
            val success = bmp.compress(format, qual, outStream)
            outStream.flush()
            if (outStream is FileOutputStream) {
                outStream.fd.sync()
            }
            success
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun parseProjectSummaryJson(jsonStr: String): ProjectSummary {
        val obj = JSONObject(jsonStr)
        return ProjectSummary(
            id = obj.getString("id"),
            name = obj.optString("name", "Untitled Project"),
            width = obj.optInt("width", 1080),
            height = obj.optInt("height", 1080),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
            thumbnailPath = obj.optString("thumbnailPath", null)
        )
    }

    private fun parseProjectJson(jsonStr: String, projDir: File): Project {
        val obj = JSONObject(jsonStr)
        val schemaVersion = obj.optInt("schemaVersion", 1)
        val proj = Project(
            id = obj.getString("id"),
            name = obj.optString("name", "Untitled Project"),
            width = obj.optInt("width", 1080),
            height = obj.optInt("height", 1080),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
            thumbnailPath = obj.optString("thumbnailPath", null),
            guidesX = obj.optJSONArray("guidesX")?.let { a -> (0 until a.length()).map { a.optDouble(it).toFloat() } } ?: emptyList(),
            guidesY = obj.optJSONArray("guidesY")?.let { a -> (0 until a.length()).map { a.optDouble(it).toFloat() } } ?: emptyList()
        )

        val layersArray = obj.optJSONArray("layers")
        if (layersArray != null) {
            for (i in 0 until layersArray.length()) {
                val layerObj = layersArray.getJSONObject(i)
                val layerId = layerObj.getString("id")
                val layerType = safeValueOf(layerObj.optString("type", ""), LayerType.IMAGE)

                var layerBmp: Bitmap? = null
                val bmpFileName = layerObj.optString("bitmapFile", "")
                if (bmpFileName.isNotEmpty()) {
                    val bmpFile = File(projDir, bmpFileName)
                    if (bmpFile.exists()) {
                        val options = BitmapFactory.Options().apply {
                            inJustDecodeBounds = true
                        }
                        BitmapFactory.decodeFile(bmpFile.absolutePath, options)
                        options.inSampleSize = com.example.engine.ImageProcessor.calculateInSampleSize(options, 2048)
                        options.inJustDecodeBounds = false
                        options.inPreferredConfig = Bitmap.Config.ARGB_8888
                        layerBmp = BitmapFactory.decodeFile(bmpFile.absolutePath, options)
                    }
                }

                val isMaskEnabled = layerObj.optBoolean("isMaskEnabled", true)
                val isEditingMask = layerObj.optBoolean("isEditingMask", false)
                var maskBmp: Bitmap? = null
                val maskFileName = layerObj.optString("maskFile", "")
                if (maskFileName.isNotEmpty()) {
                    val maskFile = File(projDir, maskFileName)
                    if (maskFile.exists()) {
                        try {
                            val isGray = layerObj.optString("maskFormat", "") == "gray"
                            maskBmp = decodeMask(maskFile, storedAsGray = isGray)
                            // Only the current gray PNG format is reusable as-is on the next save.
                            if (isGray && maskFileName.endsWith(".png")) {
                                maskBmp?.let { m -> maskHash(m)?.let { savedMaskHashes["${proj.id}/$layerId"] = it } }
                            }
                        } catch (_: Exception) {}
                    }
                }

                val textObj = layerObj.optJSONObject("textConfig")
                val textCfg = if (textObj != null) {
                    TextLayerConfig(
                        text = textObj.optString("text", "Text"),
                        fontName = textObj.optString("fontName", "Cairo"),
                        fontSizeSp = textObj.optDouble("fontSizeSp", 36.0).toFloat(),
                        colorHex = textObj.optInt("colorHex", 0xFFFFFFFF.toInt()),
                        strokeColorHex = textObj.optInt("strokeColorHex", 0xFF000000.toInt()),
                        strokeWidthDp = textObj.optDouble("strokeWidthDp", 0.0).toFloat(),
                        alignment = safeValueOf(textObj.optString("alignment", ""), TextAlignment.CENTER),
                        // Older projects kept the shadow transparency in the colour's alpha.
                        shadowColorHex = textObj.optInt("shadowColorHex", 0x80000000.toInt()) or 0xFF000000.toInt(),
                        shadowOpacity = textObj.optDouble(
                            "shadowOpacity",
                            ((textObj.optInt("shadowColorHex", 0x80000000.toInt()) ushr 24) and 0xFF) / 255.0
                        ).toFloat().coerceIn(0f, 1f),
                        shadowRadiusDp = textObj.optDouble("shadowRadiusDp", 0.0).toFloat(),
                        shadowDxDp = textObj.optDouble("shadowDxDp", 4.0).toFloat(),
                        shadowDyDp = textObj.optDouble("shadowDyDp", 6.0).toFloat(),
                        outerGlowColorHex = textObj.optInt("outerGlowColorHex", 0xFF00E5FF.toInt()),
                        outerGlowRadiusDp = textObj.optDouble("outerGlowRadiusDp", 0.0).toFloat(),
                        lineSpacingMultiplier = textObj.optDouble("lineSpacingMultiplier", 1.0).toFloat(),
                        letterSpacingEm = textObj.optDouble("letterSpacingEm", 0.0).toFloat(),
                        maxLineWidthPercent = textObj.optDouble("maxLineWidthPercent", 80.0).toFloat(),
                        isBold = textObj.optBoolean("isBold", false),
                        isItalic = textObj.optBoolean("isItalic", false),
                        isUnderline = textObj.optBoolean("isUnderline", false),
                        glowOpacity = textObj.optDouble("glowOpacity", 0.9).toFloat().coerceIn(0f, 1f),
                        backgroundEnabled = textObj.optBoolean("backgroundEnabled", false),
                        backgroundColorHex = textObj.optInt("backgroundColorHex", 0xFF000000.toInt()),
                        backgroundOpacity = textObj.optDouble("backgroundOpacity", 0.6).toFloat().coerceIn(0f, 1f),
                        backgroundPadding = textObj.optDouble("backgroundPadding", 12.0).toFloat(),
                        backgroundCorner = textObj.optDouble("backgroundCorner", 12.0).toFloat(),
                        gradientEnabled = textObj.optBoolean("gradientEnabled", false),
                        gradientEndColorHex = textObj.optInt("gradientEndColorHex", 0xFF06B6D4.toInt()),
                        gradientAngle = textObj.optDouble("gradientAngle", 90.0).toFloat(),
                        // Older projects had no switches: an effect was on when its size was above 0.
                        strokeEnabled = textObj.optBoolean("strokeEnabled", textObj.optDouble("strokeWidthDp", 0.0) > 0.0),
                        glowEnabled = textObj.optBoolean("glowEnabled", textObj.optDouble("outerGlowRadiusDp", 0.0) > 0.0),
                        shadowEnabled = textObj.optBoolean("shadowEnabled", textObj.optDouble("shadowRadiusDp", 0.0) > 0.0)
                    )
                } else TextLayerConfig()

                val adjObj = layerObj.optJSONObject("adjustments")
                val colorAdjustments = com.example.engine.AdjustmentsJson.fromJson(adjObj)

                val layer = Layer(
                    id = layerId,
                    name = layerObj.optString("name", "Layer $i"),
                    type = layerType,
                    bitmap = layerBmp,
                    maskBitmap = maskBmp,
                    isMaskEnabled = isMaskEnabled,
                    isEditingMask = isEditingMask,
                    maskDensity = layerObj.optDouble("maskDensity", 1.0).toFloat().coerceIn(0f, 1f),
                    maskFeather = layerObj.optDouble("maskFeather", 0.0).toFloat().coerceAtLeast(0f),
                    opacity =layerObj.optDouble("opacity", 1.0).toFloat(),
                    isVisible = layerObj.optBoolean("isVisible", true),
                    isLocked = layerObj.optBoolean("isLocked", false),
                    blendMode = safeValueOf(layerObj.optString("blendMode", ""), BlendModeType.NORMAL),
                    positionX = layerObj.optDouble("positionX", 0.0).toFloat(),
                    positionY = layerObj.optDouble("positionY", 0.0).toFloat(),
                    scaleX = layerObj.optDouble("scaleX", 1.0).toFloat(),
                    scaleY = layerObj.optDouble("scaleY", 1.0).toFloat(),
                    rotation = layerObj.optDouble("rotation", 0.0).toFloat(),
                    colorFillHex = layerObj.optInt("colorFillHex", 0xFF12131C.toInt()),
                    filter = safeValueOf(layerObj.optString("filter", ""), FilterType.NONE),
                    filterIntensity = layerObj.optDouble("filterIntensity", 1.0).toFloat().coerceIn(0f, 1f),
                    lutId = layerObj.optString("lutId", "").ifBlank { null },
                    adjustmentKind = safeValueOf(layerObj.optString("adjustmentKind", ""), com.example.data.model.AdjustmentKind.GENERAL),
                    adjustmentParams = com.example.engine.AdjustmentLayerEngine.fromJson(layerObj.optJSONObject("adjustmentParams")),
                    exifTags = layerObj.optJSONObject("exifTags")?.let { o ->
                        o.keys().asSequence().associateWith { k -> o.optString(k) }.ifEmpty { null }
                    },
                    textConfig = textCfg,
                    shapeConfig = layerObj.optJSONObject("shapeConfig")?.let { shapeFromJson(it) } ?: com.example.data.model.ShapeConfig(),
                    adjustments = colorAdjustments,
                    isBitmapDirty = false,
                    sourceAssetPath = layerObj.optString("sourceAssetPath", null.toString()).takeIf { it != "null" && it.isNotEmpty() },
                    originalWidth = layerObj.optInt("originalWidth", 0),
                    originalHeight = layerObj.optInt("originalHeight", 0),
                    contentWidth = layerObj.optDouble("contentWidth", layerBmp?.width?.toDouble() ?: 0.0).toFloat(),
                    contentHeight = layerObj.optDouble("contentHeight", layerBmp?.height?.toDouble() ?: 0.0).toFloat(),
                    isMaskLinked = layerObj.optBoolean("isMaskLinked", true),
                    isClipped = layerObj.optBoolean("isClipped", false),
                    isSticker = layerObj.optBoolean("isSticker", false),
                    isEffectResult = layerObj.optBoolean("isEffectResult", false),
                    parentId = layerObj.optString("parentId", "").ifBlank { null },
                    isCollapsed = layerObj.optBoolean("isCollapsed", false),
                    isSmartObject = layerObj.optBoolean("smartObject", false),
                    smartFiltersVisible = layerObj.optBoolean("smartFiltersVisible", true),
                    smartFilters = layerObj.optJSONArray("smartFilters")?.let { arr ->
                        (0 until arr.length()).mapNotNull { k ->
                            val f = arr.optJSONObject(k) ?: return@mapNotNull null
                            val effect = try { com.example.data.model.ProFilterType.valueOf(f.optString("effect")) } catch (e: Exception) { return@mapNotNull null }
                            com.example.data.model.SmartFilter(
                                id = f.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                                effect = effect,
                                params = com.example.engine.ProEffectParams(
                                    p1 = f.optDouble("p1", 0.0).toFloat(), p2 = f.optDouble("p2", 0.0).toFloat(), p3 = f.optDouble("p3", 0.0).toFloat(),
                                    centerX = f.optDouble("cx", 0.5).toFloat(), centerY = f.optDouble("cy", 0.5).toFloat(), mode = f.optInt("mode", 0),
                                    angle = f.optDouble("angle", 0.0).toFloat(), fade = f.optDouble("fade", 100.0).toFloat(),
                                    p4 = f.optDouble("p4", 0.0).toFloat(), p5 = f.optDouble("p5", 0.0).toFloat(), p6 = f.optDouble("p6", 50.0).toFloat(),
                                    p7 = f.optDouble("p7", 0.0).toFloat(), p8 = f.optDouble("p8", 50.0).toFloat(), halo = f.optBoolean("halo", false)
                                ),
                                enabled = f.optBoolean("enabled", true),
                                opacity = f.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f),
                                blendMode = try { BlendModeType.valueOf(f.optString("blend", "NORMAL")) } catch (e: Exception) { BlendModeType.NORMAL }
                            )
                        }
                    } ?: emptyList(),
                    smartFilterMask = layerObj.optString("smartFilterMask", "").takeIf { it.isNotBlank() }?.let { name ->
                        val f = File(projDir, name)
                        if (f.exists()) try { decodeMask(f, storedAsGray = true) } catch (e: Throwable) { null } else null
                    },
                    blendIf = layerObj.optJSONObject("blendIf")?.let { o ->
                        val t = o.optJSONArray("t"); val u = o.optJSONArray("u")
                        fun v(a: JSONArray?, i: Int, d: Float) = a?.optDouble(i, d.toDouble())?.toFloat()?.coerceIn(0f, 255f) ?: d
                        com.example.data.model.BlendIf(
                            channel = o.optInt("channel", 0).coerceIn(0, 3),
                            thisLow0 = v(t, 0, 0f), thisLow1 = v(t, 1, 0f), thisHigh0 = v(t, 2, 255f), thisHigh1 = v(t, 3, 255f),
                            underLow0 = v(u, 0, 0f), underLow1 = v(u, 1, 0f), underHigh0 = v(u, 2, 255f), underHigh1 = v(u, 3, 255f),
                            ranges = o.optJSONArray("ch")?.takeIf { it.length() == 4 }?.let { ch ->
                                List(4) { c ->
                                    val a = ch.optJSONArray(c)
                                    com.example.data.model.BlendIfRange(
                                        v(a, 0, 0f), v(a, 1, 0f), v(a, 2, 255f), v(a, 3, 255f),
                                        v(a, 4, 0f), v(a, 5, 0f), v(a, 6, 255f), v(a, 7, 255f)
                                    )
                                }
                            }
                        )
                    } ?: com.example.data.model.BlendIf(),
                    fillOpacity = layerObj.optDouble("fillOpacity", 1.0).toFloat().coerceIn(0f, 1f),
                    blendChannels = layerObj.optInt("blendChannels", 7) and 7,
                    knockout = layerObj.optInt("knockout", 0).coerceIn(0, 2),
                    style = layerObj.optJSONObject("style")?.let { o ->
                        val d = com.example.data.model.LayerStyle()
                        fun f(k: String, v: Float) = o.optDouble(k, v.toDouble()).toFloat()
                        com.example.data.model.LayerStyle(
                            shadowOn = o.optBoolean("sh", false), shadowColor = o.optInt("shC", d.shadowColor),
                            shadowOpacity = f("shO", d.shadowOpacity), shadowAngle = f("shA", d.shadowAngle),
                            shadowDistance = f("shD", d.shadowDistance), shadowSpread = f("shS", d.shadowSpread), shadowSize = f("shZ", d.shadowSize),
                            glowOn = o.optBoolean("og", false), glowColor = o.optInt("ogC", d.glowColor), glowOpacity = f("ogO", d.glowOpacity),
                            glowSpread = f("ogS", d.glowSpread), glowSize = f("ogZ", d.glowSize),
                            innerGlowOn = o.optBoolean("ig", false), innerGlowColor = o.optInt("igC", d.innerGlowColor),
                            innerGlowOpacity = f("igO", d.innerGlowOpacity), innerGlowChoke = f("igS", d.innerGlowChoke),
                            innerGlowSize = f("igZ", d.innerGlowSize), innerGlowCenter = o.optBoolean("igM", false),
                            strokeOn = o.optBoolean("st", false), strokeColor = o.optInt("stC", d.strokeColor), strokeOpacity = f("stO", d.strokeOpacity),
                            strokeSize = f("stZ", d.strokeSize), strokePosition = o.optInt("stP", 0).coerceIn(0, 2)
                        )
                    } ?: com.example.data.model.LayerStyle(),
                    skewX = layerObj.optDouble("skewX", 0.0).toFloat(),
                    skewY = layerObj.optDouble("skewY", 0.0).toFloat(),
                    distort = layerObj.optJSONArray("distort")?.takeIf { it.length() == 8 }?.let { a ->
                        FloatArray(8) { a.optDouble(it, 0.0).toFloat() }
                    },
                    maskAnchor = layerObj.optJSONObject("maskAnchor")?.let { a ->
                        com.example.data.model.MaskAnchor(
                            a.optDouble("x", 0.0).toFloat(), a.optDouble("y", 0.0).toFloat(),
                            a.optDouble("scaleX", 1.0).toFloat(), a.optDouble("scaleY", 1.0).toFloat(),
                            a.optDouble("rotation", 0.0).toFloat()
                        )
                    }
                )
                // Projects saved before masks were linked: the mask is where it is now.
                layer.ensureMaskAnchor()
                proj.layers.add(layer)
            }
        }

        return proj
    }

    private fun shapeToJson(c: com.example.data.model.ShapeConfig): JSONObject = JSONObject().apply {
        put("kind", c.kind.name)
        put("width", c.width.toDouble()); put("height", c.height.toDouble())
        put("fillEnabled", c.fillEnabled); put("fillColor", c.fillColor)
        put("strokeEnabled", c.strokeEnabled); put("strokeColor", c.strokeColor); put("strokeWidth", c.strokeWidth.toDouble())
        put("cornerRadius", c.cornerRadius.toDouble()); put("sides", c.sides); put("innerRatio", c.innerRatio.toDouble())
        put("lineFlip", c.lineFlip); put("closed", c.closed)
        put("nodes", JSONArray().apply {
            c.nodes.forEach { n ->
                put(JSONArray().apply {
                    put(n.x.toDouble()); put(n.y.toDouble()); put(n.inX.toDouble()); put(n.inY.toDouble()); put(n.outX.toDouble()); put(n.outY.toDouble())
                })
            }
        })
    }

    private fun shapeFromJson(o: JSONObject): com.example.data.model.ShapeConfig {
        val d = com.example.data.model.ShapeConfig()
        val arr = o.optJSONArray("nodes")
        val nodes = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val a = arr.optJSONArray(i) ?: return@mapNotNull null
            if (a.length() < 6) return@mapNotNull null
            com.example.data.model.PathNode(
                a.optDouble(0).toFloat(), a.optDouble(1).toFloat(), a.optDouble(2).toFloat(),
                a.optDouble(3).toFloat(), a.optDouble(4).toFloat(), a.optDouble(5).toFloat()
            )
        }
        return com.example.data.model.ShapeConfig(
            kind = safeValueOf(o.optString("kind", ""), d.kind),
            width = o.optDouble("width", d.width.toDouble()).toFloat(),
            height = o.optDouble("height", d.height.toDouble()).toFloat(),
            fillEnabled = o.optBoolean("fillEnabled", d.fillEnabled),
            fillColor = o.optInt("fillColor", d.fillColor),
            strokeEnabled = o.optBoolean("strokeEnabled", d.strokeEnabled),
            strokeColor = o.optInt("strokeColor", d.strokeColor),
            strokeWidth = o.optDouble("strokeWidth", d.strokeWidth.toDouble()).toFloat(),
            cornerRadius = o.optDouble("cornerRadius", d.cornerRadius.toDouble()).toFloat(),
            sides = o.optInt("sides", d.sides),
            innerRatio = o.optDouble("innerRatio", d.innerRatio.toDouble()).toFloat(),
            lineFlip = o.optBoolean("lineFlip", d.lineFlip),
            nodes = nodes,
            closed = o.optBoolean("closed", d.closed)
        )
    }
}

