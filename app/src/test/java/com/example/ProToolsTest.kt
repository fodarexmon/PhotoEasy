package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AdjustmentKind
import com.example.data.model.AdjustmentLayerParams
import com.example.data.model.ColorAdjustments
import com.example.data.model.Layer
import com.example.data.model.LayerType
import com.example.data.model.Project
import com.example.data.model.TextLayerConfig
import com.example.data.repository.ProjectRepository
import com.example.engine.AdjustmentLayerEngine
import com.example.engine.LiquifyBrush
import com.example.engine.LiquifyEngine
import com.example.engine.LiquifyTool
import com.example.engine.RetouchBrush
import com.example.engine.RetouchCanvas
import com.example.engine.RetouchTool
import com.example.engine.StickerCategory
import com.example.engine.StickerLibrary
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProToolsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun solid(w: Int, h: Int, color: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun lum(c: Int) = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)

    // --- Adjustment layer kinds -------------------------------------------------------------

    @Test
    fun `invert threshold and posterize change pixels as expected`() {
        val src = solid(4, 4, Color.rgb(10, 100, 200))
        val inv = AdjustmentLayerEngine.apply(src, AdjustmentKind.INVERT, AdjustmentLayerParams())
        assertEquals(Color.rgb(245, 155, 55), inv.getPixel(1, 1))
        val thr = AdjustmentLayerEngine.apply(src, AdjustmentKind.THRESHOLD, AdjustmentLayerParams(thresholdLevel = 200))
        assertEquals(Color.BLACK, thr.getPixel(0, 0))
        val post = AdjustmentLayerEngine.apply(solid(2, 2, Color.rgb(100, 100, 100)), AdjustmentKind.POSTERIZE, AdjustmentLayerParams(posterizeLevels = 2))
        assertEquals(0, Color.red(post.getPixel(0, 0)))
    }

    @Test
    fun `levels default is identity and black and white keeps greys grey`() {
        assertTrue(AdjustmentLayerEngine.isIdentity(AdjustmentKind.LEVELS, AdjustmentLayerParams()))
        val src = solid(2, 2, Color.rgb(90, 90, 90))
        assertTrue(AdjustmentLayerEngine.apply(src, AdjustmentKind.LEVELS, AdjustmentLayerParams()) === src)
        val bw = AdjustmentLayerEngine.apply(solid(2, 2, Color.rgb(200, 30, 30)), AdjustmentKind.BLACK_WHITE, AdjustmentLayerParams())
        val c = bw.getPixel(0, 0)
        assertEquals(Color.red(c), Color.green(c))
        assertEquals(Color.green(c), Color.blue(c))
        val grey = AdjustmentLayerEngine.apply(src, AdjustmentKind.BLACK_WHITE, AdjustmentLayerParams()).getPixel(0, 0)
        assertEquals(90, Color.red(grey))
    }

    @Test
    fun `adjustment params survive json and project save`() {
        val p = AdjustmentLayerParams(levelsGamma = 1.7f, bwWeights = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f), photoFilterColor = 0xFF123456.toInt(), posterizeLevels = 7)
        assertEquals(p, AdjustmentLayerEngine.fromJson(JSONObject(AdjustmentLayerEngine.toJson(p).toString())))
        val repo = ProjectRepository(context)
        val proj = Project(id = "adjk_proj", name = "Adj", width = 20, height = 20)
        proj.layers.add(Layer(id = "a", name = "Levels", type = LayerType.ADJUSTMENT, adjustmentKind = AdjustmentKind.LEVELS, adjustmentParams = p))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val loaded = runBlocking { repo.getProjectById("adjk_proj") }!!.layers.single()
        assertEquals(AdjustmentKind.LEVELS, loaded.adjustmentKind)
        assertEquals(p, loaded.adjustmentParams)
    }

    @Test
    fun `before images survive closing the app and go with their layer`() {
        val repo = ProjectRepository(context)
        val proj = Project(id = "before_proj", name = "B", width = 20, height = 20)
        proj.layers.add(Layer(id = "img-1", name = "Img", type = LayerType.IMAGE, bitmap = solid(20, 20, Color.BLUE), contentWidth = 20f, contentHeight = 20f))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val before = com.example.data.model.LayerBefore(solid(20, 20, Color.RED), 20f, 13.5f)
        runBlocking { assertTrue(repo.saveBeforeImage("before_proj", "img-1", before)) }
        val loaded = runBlocking { repo.loadBeforeImages("before_proj", setOf("img-1")) }
        val b = loaded["img-1"]!!
        assertEquals(Color.RED, b.bitmap.getPixel(5, 5))
        assertEquals(20f, b.contentWidth, 0f); assertEquals(13.5f, b.contentHeight, 0f)
        // Kept while undo can bring the layer back, removed once it is really gone.
        proj.layers.clear()
        runBlocking { assertTrue(repo.saveProject(proj, setOf(ProjectRepository.BEFORE_KEEP_PREFIX + "img-1"))) }
        assertEquals(1, runBlocking { repo.loadBeforeImages("before_proj", setOf("img-1")) }.size)
        runBlocking { assertTrue(repo.saveProject(proj)) }
        assertTrue(runBlocking { repo.loadBeforeImages("before_proj", setOf("img-1")) }.isEmpty())
    }

    // --- Smart Auto ---------------------------------------------------------------------------

    /** A natural-looking test scene: smooth tones over the full range, a few colours, some texture. */
    private fun scene(w: Int = 96, h: Int = 96, f: (x: Int, y: Int, base: Int) -> Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rnd = java.util.Random(11)
        for (y in 0 until h) for (x in 0 until w) {
            val base = (x * 255 / (w - 1) * 0.7 + y * 255 / (h - 1) * 0.3).toInt() + rnd.nextInt(5) - 2
            b.setPixel(x, y, f(x, y, base.coerceIn(0, 255)))
        }
        return b
    }

    private fun grey(v: Int) = Color.rgb(v.coerceIn(0, 255), v.coerceIn(0, 255), v.coerceIn(0, 255))

    private fun medianLuma(b: Bitmap): Int {
        val l = ArrayList<Int>()
        for (y in 0 until b.height) for (x in 0 until b.width) { val p = b.getPixel(x, y); l.add(com.example.engine.SmartAuto.luma(Color.red(p), Color.green(p), Color.blue(p))) }
        l.sort(); return l[l.size / 2]
    }

    private fun meanRgb(b: Bitmap, r: android.graphics.Rect = android.graphics.Rect(0, 0, b.width, b.height)): FloatArray {
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var n = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) { val p = b.getPixel(x, y); sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); n++ }
        return floatArrayOf((sr / n).toFloat(), (sg / n).toFloat(), (sb / n).toFloat())
    }

    private fun corrected(src: Bitmap, faces: List<android.graphics.RectF> = emptyList()): Pair<com.example.engine.SmartAuto.Result, Bitmap> {
        val res = com.example.engine.SmartAuto.analyze(src, ColorAdjustments(), faces, src)
        return res to com.example.engine.ImageProcessor.applyAdjustments(src, com.example.engine.ImageProcessor.combineSmartAuto(ColorAdjustments(), res.delta, 1f))
    }

    @Test
    fun `smart auto brightens an underexposed photo towards mid grey`() {
        val img = scene { _, _, v -> grey((v * 0.3).toInt()) }
        val (res, out) = corrected(img)
        assertEquals(com.example.engine.SmartAuto.Scene.NORMAL, res.scene)
        assertTrue("exposure ${res.delta.exposure}", res.delta.exposure > 15f)
        assertTrue("median ${medianLuma(out)}", medianLuma(out) > medianLuma(img) + 30)
    }

    @Test
    fun `smart auto brightens a dark photo with a bright lamp instead of darkening it`() {
        // Dark room, coloured objects, a small very bright lamp (the usual low-light phone photo).
        val img = scene { x, y, v ->
            if ((x - 75) * (x - 75) + (y - 18) * (y - 18) < 36) Color.rgb(255, 245, 220)
            else Color.rgb((10 + v * 0.22).toInt(), (8 + v * 0.18).toInt(), (6 + v * 0.14).toInt())
        }
        val (res, out) = corrected(img)
        assertTrue("brighter: ${medianLuma(out)} vs ${medianLuma(img)}", medianLuma(out) > medianLuma(img) + 35)
        assertTrue("exposure ${res.delta.exposure}", res.delta.exposure > 30f)
        assertTrue("no contrast that darkens the shadows: ${res.delta.contrast}", res.delta.contrast <= 0f)
    }

    @Test
    fun `smart auto gives a foggy picture depth but keeps it light and cool`() {
        // Bright, flat, bluish fog with a darker tree: intended mood, low contrast.
        val fog = scene { x, y, v ->
            if (x in 55..75 && y in 20..85) Color.rgb(150 + v / 20, 140 + v / 20, 128 + v / 20)
            else Color.rgb(196 + v / 25, 208 + v / 25, 218 + v / 25)
        }
        val (res, out) = corrected(fog)
        fun darkest(b: Bitmap): Int {
            var m = 255
            for (y in 0 until b.height) for (x in 0 until b.width) { val c = b.getPixel(x, y); m = minOf(m, (Color.red(c) + Color.green(c) + Color.blue(c)) / 3) }
            return m
        }
        assertTrue("tree darker: ${darkest(out)} vs ${darkest(fog)}", darkest(out) < darkest(fog) - 30)
        assertTrue("stays light: ${medianLuma(out)} vs ${medianLuma(fog)}", kotlin.math.abs(medianLuma(out) - medianLuma(fog)) <= 15)
        assertTrue("mood kept: temperature ${res.delta.temperature}", kotlin.math.abs(res.delta.temperature) <= 16f)
    }

    @Test
    fun `smart auto keeps a black and white photo neutral and keeps its brightness`() {
        // Washed-out grey portrait-like picture (mid 150, darkest 110).
        val bw = scene { x, y, v -> grey(110 + v / 3 + if (x in 40..60 && y in 30..70) -10 else 0) }
        val (res, out) = corrected(bw)
        assertEquals(0f, res.delta.temperature, 0.01f)
        assertEquals(0f, res.delta.tint, 0.01f)
        assertEquals(0f, res.delta.vibrance, 0.01f)
        assertTrue("stays light: ${medianLuma(out)} vs ${medianLuma(bw)}", kotlin.math.abs(medianLuma(out) - medianLuma(bw)) <= 8)
        var minOut = 255; var minIn = 255
        for (y in 0 until out.height) for (x in 0 until out.width) {
            minOut = minOf(minOut, Color.red(out.getPixel(x, y))); minIn = minOf(minIn, Color.red(bw.getPixel(x, y)))
            val c = out.getPixel(x, y); assertTrue(kotlin.math.abs(Color.red(c) - Color.blue(c)) <= 3)
        }
        assertTrue("deeper blacks: $minOut vs $minIn", minOut < minIn - 30)
    }

    @Test
    fun `auto tone stretches each channel like photoshop and auto contrast keeps colours`() {
        // Five near-white stripes (the test image Photoshop turns into vivid colours).
        val cols = intArrayOf(Color.rgb(254, 252, 255), Color.rgb(252, 253, 255), Color.rgb(252, 254, 253), Color.rgb(255, 254, 252), Color.rgb(255, 252, 252))
        val img = Bitmap.createBitmap(50, 20, Bitmap.Config.ARGB_8888)
        for (y in 0 until 20) for (x in 0 until 50) img.setPixel(x, y, cols[x / 10])
        val tone = com.example.engine.AutoLevels.analyze(img, ColorAdjustments(), com.example.engine.AutoLevels.Mode.TONE)
        val out = com.example.engine.ImageProcessor.applyAdjustments(img, tone)
        // Red stripe (x=45): red stays full, green and blue go to 0.
        val red = out.getPixel(45, 10)
        assertTrue("red ${Integer.toHexString(red)}", Color.red(red) > 240 && Color.green(red) < 15 && Color.blue(red) < 15)
        // Blue stripe (x=15): blue full, red 0.
        val blue = out.getPixel(15, 10)
        assertTrue("blue ${Integer.toHexString(blue)}", Color.blue(blue) > 240 && Color.red(blue) < 15)
        // Auto Contrast stretches the channels together: the stripes stay nearly white-ish greys, not saturated.
        val con = com.example.engine.AutoLevels.analyze(img, ColorAdjustments(), com.example.engine.AutoLevels.Mode.CONTRAST)
        assertEquals(ColorAdjustments().curvesRed, con.curvesRed)
        // A full-range photo is left nearly unchanged by Auto Tone.
        val full = scene { _, _, v -> grey(v) }
        val t2 = com.example.engine.AutoLevels.analyze(full, ColorAdjustments(), com.example.engine.AutoLevels.Mode.TONE)
        val o2 = com.example.engine.ImageProcessor.applyAdjustments(full, t2)
        assertEquals(Color.red(full.getPixel(40, 40)).toFloat(), Color.red(o2.getPixel(40, 40)).toFloat(), 12f)
    }

    @Test
    fun `smart auto removes a colour cast from a neutral scene`() {
        val img = scene { _, _, v -> Color.rgb((v * 0.8).toInt(), (v * 0.9).toInt(), (v * 1.0 + 25).toInt().coerceAtMost(255)) }
        val (res, out) = corrected(img)
        assertTrue("warms a blue cast: ${res.delta.temperature}", res.delta.temperature > 5f)
        val before = meanRgb(img); val after = meanRgb(out)
        assertTrue("blue - red gap shrinks", (after[2] - after[0]) < (before[2] - before[0]) * 0.8f)
    }

    @Test
    fun `smart auto leaves a balanced photo nearly alone`() {
        val img = scene { _, _, v -> grey(v) }
        val (res, _) = corrected(img)
        val d = res.delta
        assertTrue("exposure ${d.exposure}", kotlin.math.abs(d.exposure) < 10f)
        assertTrue("temperature ${d.temperature}", kotlin.math.abs(d.temperature) < 5f)
        assertTrue("tint ${d.tint}", kotlin.math.abs(d.tint) < 5f)
    }

    @Test
    fun `smart auto keeps snow bright and a night scene dark`() {
        // Snow: bright and colourless; must not be pulled down to grey.
        val snow = scene { _, _, v -> grey(180 + v / 4) }
        val (rs, outSnow) = corrected(snow)
        assertEquals(com.example.engine.SmartAuto.Scene.HIGH_KEY, rs.scene)
        assertTrue("snow not darkened: ${medianLuma(outSnow)} vs ${medianLuma(snow)}", medianLuma(outSnow) >= medianLuma(snow) - 3)
        // Night: mostly dark with bright lights; clearly lifted (the lights do not hold it dark),
        // but not turned into day.
        val night = scene { x, y, v -> if ((x / 12 + y / 12) % 7 == 0) grey(245) else grey(8 + v / 12) }
        val (rn, outNight) = corrected(night)
        assertEquals(com.example.engine.SmartAuto.Scene.NIGHT, rn.scene)
        assertTrue("night lifted: ${medianLuma(outNight)} vs ${medianLuma(night)}", medianLuma(outNight) > medianLuma(night) + 30)
        assertTrue("night stays a night picture: ${medianLuma(outNight)}", medianLuma(outNight) < 110)
    }

    @Test
    fun `smart auto keeps the warmth of a sunset`() {
        val sunset = scene { _, _, v -> Color.rgb(140 + v / 3, 60 + v / 3, 20 + v / 8) }
        val (res, _) = corrected(sunset)
        assertEquals(com.example.engine.SmartAuto.Scene.SUNSET, res.scene)
        assertTrue("not cooled much: ${res.delta.temperature}", res.delta.temperature >= -6f)
    }

    @Test
    fun `smart auto meters a backlit face`() {
        // Bright background, dark face in the middle.
        val face = android.graphics.RectF(0.3f, 0.25f, 0.7f, 0.75f)
        val img = scene { x, y, v ->
            val inFace = x in 29..67 && y in 24..72
            if (inFace) Color.rgb(70 + v / 20, 50 + v / 20, 40 + v / 20) else grey(200 + v / 5)
        }
        val (res, out) = corrected(img, listOf(face))
        assertEquals(com.example.engine.SmartAuto.Scene.BACKLIT, res.scene)
        val faceBefore = meanRgb(img, android.graphics.Rect(38, 38, 58, 60))
        val faceAfter = meanRgb(out, android.graphics.Rect(38, 38, 58, 60))
        assertTrue("face brighter: ${faceAfter[0]} vs ${faceBefore[0]}", faceAfter[0] > faceBefore[0] + 15)
    }

    @Test
    fun `smart auto adds a tone curve to a flat photo and the strength scales it`() {
        val flat = scene { _, _, v -> grey(90 + v / 4) }
        val (res, out) = corrected(flat)
        assertTrue("curve added", res.delta.hasCurves())
        fun std(b: Bitmap): Double {
            val l = ArrayList<Int>()
            for (y in 0 until b.height) for (x in 0 until b.width) l.add(Color.red(b.getPixel(x, y)))
            val m = l.average(); return kotlin.math.sqrt(l.sumOf { (it - m) * (it - m) } / l.size)
        }
        assertTrue("more contrast", std(out) > std(flat) * 1.2)
        // Strength: half the correction moves the curve points half as far, zero removes it.
        val full = com.example.engine.ImageProcessor.combineSmartAuto(ColorAdjustments(), res.delta, 1f)
        val back = com.example.engine.ImageProcessor.combineSmartAuto(full, res.delta, -1f)
        assertFalse(back.hasCurves())
        val half = com.example.engine.ImageProcessor.combineSmartAuto(ColorAdjustments(), res.delta, 0.5f)
        val i = 2
        assertEquals((full.curvesRgb[i].y - full.curvesRgb[i].x) / 2f, half.curvesRgb[i].y - half.curvesRgb[i].x, 0.01f)
    }

    @Test
    fun `smart auto does not sharpen a noisy photo`() {
        val rnd = java.util.Random(3)
        val noisy = scene { _, _, v -> grey(v + (rnd.nextGaussian() * 12).toInt()) }
        assertTrue(com.example.engine.SmartAuto.noiseSigma(noisy) > 3.2f)
        val (res, _) = corrected(noisy)
        assertTrue(res.noisy)
        assertEquals(0f, res.delta.sharpness, 0f)
        val clean = scene { _, _, v -> grey(v) }
        assertTrue(com.example.engine.SmartAuto.noiseSigma(clean) < 3.2f)
    }

    // --- Levels per channel, noise reduction, grain -------------------------------------------

    @Test
    fun `smart filters render in order with opacity and mask and are saved`() {
        // Left half black, right half white: a blur softens the edge.
        val w = 40; val h = 10
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bmp.setPixel(x, y, if (x < 20) Color.BLACK else Color.WHITE)
        val blur = com.example.data.model.SmartFilter(effect = com.example.data.model.ProFilterType.GAUSSIAN_BLUR,
            params = com.example.engine.ProEffects.defaults(com.example.data.model.ProFilterType.GAUSSIAN_BLUR).copy(p1 = 4f))
        val layer = Layer(id = "so", name = "SO", type = LayerType.IMAGE, bitmap = bmp, contentWidth = w.toFloat(), contentHeight = h.toFloat(),
            isSmartObject = true, smartFilters = listOf(blur))
        val out = runBlocking { com.example.engine.LayerRenderer.applySmartFilters(bmp, layer, 0) }
        assertTrue("blurred edge", Color.red(out.getPixel(19, 5)) > 20 && Color.red(out.getPixel(20, 5)) < 235)
        // Disabled: nothing changes.
        layer.smartFilters = listOf(blur.copy(enabled = false))
        val off = runBlocking { com.example.engine.LayerRenderer.applySmartFilters(bmp, layer, 0) }
        assertEquals(Color.BLACK, off.getPixel(19, 5))
        // Half opacity: between the two.
        layer.smartFilters = listOf(blur.copy(opacity = 0.5f))
        val half = runBlocking { com.example.engine.LayerRenderer.applySmartFilters(bmp, layer, 0) }
        assertTrue(Color.red(half.getPixel(19, 5)) in 1 until Color.red(out.getPixel(19, 5)))
        // Filter mask hiding the edge area: the original shows there.
        layer.smartFilters = listOf(blur)
        layer.smartFilterMask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val masked = runBlocking { com.example.engine.LayerRenderer.applySmartFilters(bmp, layer, 0) }
        assertEquals(Color.BLACK, masked.getPixel(19, 5))
        // Saved with the project.
        layer.smartFilterMask = null
        val repo = ProjectRepository(context)
        val proj = Project(id = "smart_proj", name = "SP", width = w, height = h)
        proj.layers.add(layer)
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val back = runBlocking { repo.getProjectById("smart_proj") }!!.layers.first { it.id == "so" }
        assertTrue(back.isSmartObject)
        assertEquals(listOf(blur), back.smartFilters)
    }

    @Test
    fun `ai colorize keeps the lightness and uses the predicted colour`() {
        val c = com.example.engine.ai.AiColorizer
        // Lab round trip of greys.
        for (v in listOf(0, 40, 128, 200, 255)) {
            val l = c.lightness(Color.rgb(v, v, v))
            val back = c.labToRgb(l, 0f, 0f)
            assertTrue("grey $v -> ${Integer.toHexString(back)}", kotlin.math.abs(((back shr 8) and 255) - v) <= 1)
        }
        // A grey photo with a "predicted" warm colour: red above blue, lightness kept.
        val src = Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888)
        for (y in 0 until 20) for (x in 0 until 30) src.setPixel(x, y, Color.rgb(60 + x * 4, 60 + x * 4, 60 + x * 4))
        var seen = 0
        val out = c.colorizeWith(src, 16, 1f) { l -> seen = l.size; FloatArray(2 * l.size) { if (it < l.size) 30f else 20f } }
        assertEquals(16 * 16, seen)
        val p = out.getPixel(15, 10)
        assertTrue(Color.red(p) > Color.blue(p) + 20)
        assertEquals(c.lightness(src.getPixel(15, 10)), c.lightness(p), 1.5f)
        // Intensity 0: back to grey.
        val grey = c.colorizeWith(src, 16, 0f) { l -> FloatArray(2 * l.size) { 30f } }.getPixel(15, 10)
        assertTrue(kotlin.math.abs(Color.red(grey) - Color.blue(grey)) <= 1)
        // Transparent pixels stay transparent.
        src.setPixel(0, 0, Color.TRANSPARENT)
        assertEquals(0, Color.alpha(c.colorizeWith(src, 16, 1f) { l -> FloatArray(2 * l.size) { 30f } }.getPixel(0, 0)))
    }

    @Test
    fun `model manifest and checksum`() {
        val m = com.example.engine.ai.ModelStore.parseManifest(
            "{\"name\":\"colorize-v1\",\"file\":\"colorize-v1.tflite\",\"size\":3,\"sha256\":\"BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD\",\"inputSize\":256,\"layout\":\"NHWC\"}")
        assertEquals(3L, m.size); assertEquals(256, m.inputSize)
        val f = java.io.File.createTempFile("model", ".bin").apply { writeText("abc") }
        assertEquals(m.sha256, com.example.engine.ai.ModelStore.sha256(f))
        // Not installed yet.
        assertNull(com.example.engine.ai.ModelStore.installed(context, "nothing-here"))
    }

    @Test
    fun `colorize gives one hue and keeps lightness`() {
        val p = AdjustmentLayerParams(colorize = true, colorizeHue = 0f, colorizeSaturation = 100f)
        val px = intArrayOf(Color.rgb(128, 128, 128), Color.rgb(20, 200, 60), Color.WHITE, Color.BLACK)
        AdjustmentLayerEngine.colorizePixels(px, p)
        // Mid grey -> pure red at the same lightness.
        assertEquals(Color.rgb(255, 1, 1), px[0].let { Color.rgb(Color.red(it), Color.green(it).coerceAtLeast(1), Color.blue(it).coerceAtLeast(1)) })
        assertTrue(Color.red(px[1]) > Color.green(px[1]) && Color.green(px[1]) == Color.blue(px[1]))
        assertEquals(Color.WHITE, px[2]); assertEquals(Color.BLACK, px[3])
        assertEquals(p, AdjustmentLayerEngine.fromJson(JSONObject(AdjustmentLayerEngine.toJson(p).toString())))
        // Rendered on a Hue/Saturation adjustment layer.
        val base = Layer(id = "b", name = "B", type = LayerType.IMAGE, bitmap = solid(4, 4, Color.rgb(128, 128, 128)), contentWidth = 4f, contentHeight = 4f)
        val adj = Layer(id = "a", name = "A", type = LayerType.ADJUSTMENT, adjustmentKind = AdjustmentKind.HUE_SATURATION,
            adjustmentParams = AdjustmentLayerParams(colorize = true, colorizeHue = 240f, colorizeSaturation = 50f))
        val out = runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, listOf(base, adj), 4, 4, includeBackground = false) }
        val c = out.getPixel(1, 1)
        assertTrue("blue: ${Integer.toHexString(c)}", Color.blue(c) > Color.red(c) + 40 && Color.red(c) == Color.green(c))
    }

    @Test
    fun `levels per channel change only their channel and survive json`() {
        val p = AdjustmentLayerParams(levelsRed = com.example.data.model.LevelsChannel(inWhite = 200f), levelsBlue = com.example.data.model.LevelsChannel(outWhite = 128f))
        assertFalse(AdjustmentLayerEngine.isIdentity(AdjustmentKind.LEVELS, p))
        val src = solid(2, 2, Color.rgb(200, 200, 200))
        val out = AdjustmentLayerEngine.apply(src, AdjustmentKind.LEVELS, p).getPixel(0, 0)
        assertEquals(255, Color.red(out))
        assertEquals(200, Color.green(out))
        assertEquals(100, Color.blue(out))
        // Channel first, then RGB.
        val both = AdjustmentLayerEngine.levelsLut(com.example.data.model.LevelsChannel(inWhite = 200f), com.example.data.model.LevelsChannel(outWhite = 100f))
        assertEquals(100, both[200])
        assertEquals(p, AdjustmentLayerEngine.fromJson(JSONObject(AdjustmentLayerEngine.toJson(p).toString())))
        assertTrue(AdjustmentLayerEngine.isIdentity(AdjustmentKind.LEVELS, AdjustmentLayerParams()))
    }

    @Test
    fun `noise reduction smooths noise but keeps edges`() {
        val w = 120; val h = 80; val rnd = java.util.Random(4)
        val px = IntArray(w * h) { i ->
            val v = if (i % w < 60) 60 else 190
            val n = (rnd.nextGaussian() * 10).toInt(); val cn = (rnd.nextGaussian() * 12).toInt()
            Color.rgb((v + n + cn).coerceIn(0, 255), (v + n).coerceIn(0, 255), (v + n - cn).coerceIn(0, 255))
        }
        fun std(a: IntArray): Double {
            val l = (10 until 70).flatMap { y -> (10 until 50).map { x -> Color.green(a[y * w + x]) } }
            val m = l.average(); return kotlin.math.sqrt(l.sumOf { (it - m) * (it - m) } / l.size)
        }
        val q = px.copyOf()
        com.example.engine.NoiseAndGrain.reduceNoise(q, w, h, 60f)
        assertTrue("less noise", std(q) < std(px) * 0.6)
        // The edge between the halves stays sharp.
        assertTrue(Color.green(q[40 * w + 57]) < 90 && Color.green(q[40 * w + 62]) > 160)
        // As an adjustment.
        assertFalse(ColorAdjustments(noiseReduction = 20f).isIdentity())
    }

    @Test
    fun `noise reduction on a preview matches the export`() {
        val fw = 400; val fh = 300; val rnd = java.util.Random(7)
        // Flat grey on the left, fine texture on the right, all with noise.
        val full = IntArray(fw * fh) { i ->
            val x = i % fw; val y = i / fw
            val base = if (x < 200) 120 else if (((x / 4) + (y / 4)) % 2 == 0) 90 else 160
            val n = (rnd.nextGaussian() * 12).toInt(); val cn = (rnd.nextGaussian() * 10).toInt()
            Color.rgb((base + n + cn).coerceIn(0, 255), (base + n).coerceIn(0, 255), (base + n - cn).coerceIn(0, 255))
        }
        fun down(a: IntArray, w: Int, h: Int): IntArray = IntArray((w / 2) * (h / 2)) { j ->
            val x = j % (w / 2); val y = j / (w / 2)
            var r = 0; var g = 0; var b = 0
            for (dy in 0..1) for (dx in 0..1) { val p = a[(y * 2 + dy) * w + x * 2 + dx]; r += Color.red(p); g += Color.green(p); b += Color.blue(p) }
            Color.rgb(r / 4, g / 4, b / 4)
        }
        fun diff(a: IntArray, b: IntArray) = a.indices.sumOf { kotlin.math.abs(Color.green(a[it]) - Color.green(b[it])).toDouble() } / a.size
        for (amount in listOf(60f, 90f)) {
            val export = full.copyOf().also { com.example.engine.NoiseAndGrain.reduceNoise(it, fw, fh, amount) }
            // Preview at half and at a quarter of the size, with and without the scale.
            var ew = fw; var eh = fh; var exp = export; var src = full
            for (scale in listOf(0.5f, 0.25f)) {
                exp = down(exp, ew, eh); src = down(src, ew, eh); ew /= 2; eh /= 2
                val old = src.copyOf().also { com.example.engine.NoiseAndGrain.reduceNoise(it, ew, eh, amount) }
                val new = src.copyOf().also { com.example.engine.NoiseAndGrain.reduceNoise(it, ew, eh, amount, {}, scale) }
                // At half size the plain result is already about as close as it gets; smaller
                // previews must get closer with the scale.
                if (scale < 0.5f) assertTrue("amount $amount scale $scale: ${diff(new, exp)} vs ${diff(old, exp)}", diff(new, exp) < diff(old, exp))
                else assertTrue("amount $amount scale $scale: ${diff(new, exp)} vs ${diff(old, exp)}", diff(new, exp) <= diff(old, exp) + 0.05)
                assertTrue("preview close to export: ${diff(new, exp)}", diff(new, exp) < 9.0)
            }
        }
    }

    private fun noisyStep(w: Int, h: Int, sigma: Double, chroma: Double, seed: Long): IntArray {
        val rnd = java.util.Random(seed)
        return IntArray(w * h) { i ->
            val v = if (i % w < w / 2) 70 else 180
            val n = (rnd.nextGaussian() * sigma).toInt(); val c = (rnd.nextGaussian() * chroma).toInt()
            Color.rgb((v + n + c).coerceIn(0, 255), (v + n).coerceIn(0, 255), (v + n - c).coerceIn(0, 255))
        }
    }

    private fun sd(a: IntArray, w: Int, x0: Int, x1: Int, f: (Int) -> Int): Double {
        val vals = a.indices.filter { it % w in x0 until x1 }.map { f(a[it]).toDouble() }
        val m = vals.average()
        return kotlin.math.sqrt(vals.sumOf { (it - m) * (it - m) } / vals.size)
    }

    @Test
    fun `denoise estimates the noise level`() {
        val w = 200; val h = 150
        val img = noisyStep(w, h, 8.0, 0.0, 3)
        val s = com.example.engine.Denoise.estimateSigma(img, w, h) { Color.green(it) / 255f } * 255f
        assertTrue("sigma about 8: $s", s in 6.5f..9.5f)
        val clean = noisyStep(w, h, 0.0, 0.0, 3)
        val s0 = com.example.engine.Denoise.estimateSigma(clean, w, h) { Color.green(it) / 255f } * 255f
        assertTrue("clean image has no noise: $s0", s0 < 1f)
    }

    @Test
    fun `denoise removes luminance and colour noise and keeps the edge and the mean`() {
        val w = 160; val h = 120
        val img = noisyStep(w, h, 10.0, 12.0, 5)
        val out = com.example.engine.Denoise.apply(img, w, h, com.example.engine.DenoiseOptions(luminance = 60f, color = 60f))
        val g = { p: Int -> Color.green(p) }
        val c = { p: Int -> Color.red(p) - Color.blue(p) }
        assertTrue("luminance noise", sd(out, w, 10, 70, g) < sd(img, w, 10, 70, g) * 0.5)
        assertTrue("colour noise", sd(out, w, 10, 70, c) < sd(img, w, 10, 70, c) * 0.4)
        val meanIn = img.sumOf { Color.green(it) } / img.size.toDouble()
        val meanOut = out.sumOf { Color.green(it) } / out.size.toDouble()
        assertEquals(meanIn, meanOut, 2.0)
        val row = 60 * w
        assertTrue("dark side stays dark", Color.green(out[row + w / 2 - 3]) < 100)
        assertTrue("bright side stays bright", Color.green(out[row + w / 2 + 2]) > 150)
    }

    @Test
    fun `denoise leaves a clean gradient alone and does nothing at zero`() {
        val w = 128; val h = 64
        val grad = IntArray(w * h) { i -> val v = 30 + (i % w) * 190 / w; Color.rgb(v, (v * 0.8).toInt(), 255 - v) }
        val out = com.example.engine.Denoise.apply(grad, w, h, com.example.engine.DenoiseOptions(luminance = 80f, color = 80f))
        val maxDiff = grad.indices.maxOf { kotlin.math.abs(Color.green(grad[it]) - Color.green(out[it])) }
        assertTrue("gradient untouched: $maxDiff", maxDiff <= 3)
        val img = noisyStep(w, h, 10.0, 10.0, 9)
        val none = com.example.engine.Denoise.apply(img, w, h, com.example.engine.DenoiseOptions(luminance = 0f, color = 0f))
        assertTrue(none.contentEquals(img))
    }

    @Test
    fun `denoise detail and extras change the result`() {
        val w = 128; val h = 96
        val img = noisyStep(w, h, 12.0, 6.0, 11)
        val base = com.example.engine.DenoiseOptions(luminance = 70f, color = 40f)
        val a = com.example.engine.Denoise.apply(img, w, h, base)
        val g = { p: Int -> Color.green(p) }
        val moreDetail = com.example.engine.Denoise.apply(img, w, h, base.copy(detail = 100f))
        assertTrue("more detail keeps more grain", sd(moreDetail, w, 5, 60, g) > sd(a, w, 5, 60, g))
        val blue = com.example.engine.Denoise.apply(img, w, h, base.copy(blue = 100f))
        assertTrue("blue slider changes blue", !blue.contentEquals(a))
        val jpeg = com.example.engine.Denoise.apply(img, w, h, base.copy(jpeg = true))
        assertTrue("jpeg option runs", jpeg.size == img.size)
        val sharp = com.example.engine.Denoise.apply(img, w, h, base.copy(sharpen = 100f))
        assertTrue("sharpen changes the result", !sharp.contentEquals(a))
    }

    private fun docScene(
        w: Int, h: Int, q: FloatArray, bg: (Int, Int) -> Int, paper: Int, seed: Long = 1,
        noise: Double = 4.0, text: Boolean = true, finger: Boolean = false
    ): IntArray {
        val rnd = java.util.Random(seed)
        fun inQuad(x: Float, y: Float): Boolean {
            var sign = 0
            for (k in 0..3) {
                val j = (k + 1) % 4
                val cr = (q[2 * j] - q[2 * k]) * (y - q[2 * k + 1]) - (q[2 * j + 1] - q[2 * k + 1]) * (x - q[2 * k])
                val s = if (cr > 0) 1 else -1
                if (sign == 0) sign = s else if (s != sign) return false
            }
            return true
        }
        val top = (q[1] + q[3]) / 2; val bottom = (q[5] + q[7]) / 2
        val left = (q[0] + q[6]) / 2; val right = (q[2] + q[4]) / 2
        return IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val fx = x + 0.5f; val fy = y + 0.5f
            var c = bg(x, y)
            if (inQuad(fx, fy)) {
                c = paper
                val u = (fx - left) / (right - left); val v = (fy - top) / (bottom - top)
                // Text: short words on lines.
                if (text && u in 0.12f..0.88f && v in 0.1f..0.9f && (v * 40).toInt() % 2 == 0 && (u * 30).toInt() % 3 != 0) c = Color.rgb(40, 40, 45)
            }
            if (finger) { val dx = fx - q[4]; val dy = fy - q[5]; if (dx * dx / 900f + dy * dy / 4900f < 1f && fy > q[5] - 40) c = Color.rgb(205, 150, 120) }
            val n = { (rnd.nextGaussian() * noise).toInt() }
            Color.rgb((Color.red(c) + n()).coerceIn(0, 255), (Color.green(c) + n()).coerceIn(0, 255), (Color.blue(c) + n()).coerceIn(0, 255))
        }
    }

    private fun docError(found: FloatArray, truth: FloatArray): Float {
        val t = com.example.engine.DocumentDetector.order(truth)
        return (0..3).maxOf { kotlin.math.hypot(found[2 * it] - t[2 * it], found[2 * it + 1] - t[2 * it + 1]) }
    }

    private val wood: (Int, Int) -> Int = { _, y -> Color.rgb(120 + (20 * kotlin.math.sin(y / 9.0)).toInt(), 80, 50) }

    @Test
    fun `document detection finds a tilted page accurately`() {
        val w = 800; val h = 600
        val q = floatArrayOf(200f, 125f, 625f, 150f, 600f, 500f, 175f, 475f)
        val r = com.example.engine.DocumentDetector.detect(docScene(w, h, q, wood, Color.rgb(245, 245, 240)), w, h)
        assertTrue("found", r.isNotEmpty())
        assertTrue("accurate: ${docError(r[0].points, q)}", docError(r[0].points, q) < 2.5f)
        assertTrue("confident", r[0].isConfident)
        // TL, TR, BR, BL order.
        val p = r[0].points
        assertTrue(p[0] < p[2] && p[1] < p[5] && p[6] < p[4])
    }

    @Test
    fun `document detection handles white on light, 45 degrees and a finger on a corner`() {
        val w = 800; val h = 600
        val light: (Int, Int) -> Int = { _, _ -> Color.rgb(220, 218, 212) }
        val q1 = floatArrayOf(190f, 100f, 590f, 120f, 610f, 525f, 165f, 500f)
        val r1 = com.example.engine.DocumentDetector.detect(docScene(w, h, q1, light, Color.rgb(250, 250, 250)), w, h)
        assertTrue("white on light: ${r1.firstOrNull()?.let { docError(it.points, q1) }}", r1.isNotEmpty() && docError(r1[0].points, q1) < 3f)
        val a = Math.toRadians(45.0)
        val q2 = FloatArray(8)
        listOf(-190f to -150f, 190f to -150f, 190f to 150f, -190f to 150f).forEachIndexed { i, (x, y) ->
            q2[2 * i] = 400f + x * kotlin.math.cos(a).toFloat() - y * kotlin.math.sin(a).toFloat()
            q2[2 * i + 1] = 300f + x * kotlin.math.sin(a).toFloat() + y * kotlin.math.cos(a).toFloat()
        }
        val r2 = com.example.engine.DocumentDetector.detect(docScene(w, h, q2, wood, Color.rgb(245, 245, 240)), w, h)
        assertTrue("45 degrees", r2.isNotEmpty() && docError(r2[0].points, q2) < 3f)
        val q3 = floatArrayOf(200f, 125f, 625f, 150f, 600f, 500f, 175f, 475f)
        val r3 = com.example.engine.DocumentDetector.detect(docScene(w, h, q3, wood, Color.rgb(245, 245, 240), finger = true), w, h)
        assertTrue("finger: ${r3.firstOrNull()?.let { docError(it.points, q3) }}", r3.isNotEmpty() && docError(r3[0].points, q3) < 3f)
    }

    @Test
    fun `document detection finds nothing in a plain photo and offers alternatives`() {
        val w = 640; val h = 480
        val rnd = java.util.Random(3)
        val sky = IntArray(w * h) { i -> val y = i / w; Color.rgb((90 + y / 5 + rnd.nextGaussian() * 4).toInt().coerceIn(0, 255), 140 + y / 6, 220 - y / 10) }
        assertTrue("no document in the sky", com.example.engine.DocumentDetector.detect(sky, w, h).isEmpty())
        // Two pages: both offered.
        val bg: (Int, Int) -> Int = { _, _ -> Color.rgb(60, 70, 80) }
        val q1 = floatArrayOf(40f, 60f, 290f, 60f, 290f, 420f, 40f, 420f)
        val q2 = floatArrayOf(350f, 80f, 600f, 80f, 600f, 400f, 350f, 400f)
        val a = docScene(w, h, q1, bg, Color.rgb(240, 240, 235), text = false)
        val b = docScene(w, h, q2, bg, Color.rgb(240, 240, 235), seed = 2, text = false)
        val both = IntArray(w * h) { i -> if (i % w < 320) a[i] else b[i] }
        val r = com.example.engine.DocumentDetector.detect(both, w, h)
        assertTrue("two suggestions: ${r.size}", r.size >= 2)
        assertTrue("both pages offered", r.any { docError(it.points, q1) < 3f } && r.any { docError(it.points, q2) < 3f })
    }

    @Test
    fun `document detection places a cut-off corner outside the photo`() {
        val w = 800; val h = 600
        // Top-left corner outside the frame; both of its sides partly visible.
        val q = floatArrayOf(-40f, 75f, 625f, 30f, 600f, 500f, 150f, 475f)
        val r = com.example.engine.DocumentDetector.detect(docScene(w, h, q, wood, Color.rgb(245, 245, 240)), w, h)
        assertTrue("found", r.isNotEmpty())
        assertTrue("real corner: ${r[0].points.joinToString()}", docError(r[0].points, q) < 3f)
        assertTrue("outside the photo", r[0].points[0] < 0f)
    }

    @Test
    fun `document detection checks the network's outline`() {
        val w = 800; val h = 600
        val q = floatArrayOf(200f, 125f, 625f, 150f, 600f, 500f, 175f, 475f)
        val img = docScene(w, h, q, wood, Color.rgb(245, 245, 240))
        // A confident but wrong outline loses to the real page.
        val wrong = floatArrayOf(20f, 20f, 300f, 30f, 290f, 250f, 30f, 240f)
        val r1 = com.example.engine.DocumentDetector.detect(img, w, h, hint = wrong, hintProb = 0.99f)
        assertTrue("real page first", r1.isNotEmpty() && docError(r1[0].points, q) < 2.5f)
        // A slightly-off outline is refined onto the page.
        val near = floatArrayOf(206f, 119f, 619f, 156f, 594f, 506f, 181f, 469f)
        val r2 = com.example.engine.DocumentDetector.detect(img, w, h, hint = near, hintProb = 0.99f)
        assertTrue("refined", r2.isNotEmpty() && docError(r2[0].points, q) < 2.5f)
        // No visible edges: offered only as an unsure suggestion.
        val flat = IntArray(w * h) { Color.rgb(128, 128, 128) }
        val r3 = com.example.engine.DocumentDetector.detect(flat, w, h, hint = near, hintProb = 0.95f)
        assertTrue("offered", r3.isNotEmpty())
        assertFalse("but unsure", r3[0].isConfident)
        assertTrue("unsure network ignored", com.example.engine.DocumentDetector.detect(flat, w, h, hint = near, hintProb = 0.5f).isEmpty())
    }

    @Test
    fun `perspective crop fills the parts outside the photo`() {
        val src = solid(100, 100, Color.RED)
        // The chosen quad reaches 50 px left of the photo: output 150×100.
        val quadToRect = android.graphics.Matrix().apply {
            setPolyToPoly(floatArrayOf(-50f, 0f, 100f, 0f, 100f, 100f, -50f, 100f), 0, floatArrayOf(0f, 0f, 150f, 0f, 150f, 100f, 0f, 100f), 0, 4)
        }
        fun warp(fill: Int) = com.example.engine.ImageProcessor.warpWithFill(src, quadToRect, 150, 100, quadToRect, 100, 100, fill)
        val t = warp(0); val wh = warp(1); val e = warp(2)
        assertEquals("transparent outside", 0, Color.alpha(t.getPixel(20, 50)))
        assertEquals("white outside", Color.WHITE, wh.getPixel(20, 50))
        assertEquals("edges extended", Color.RED, e.getPixel(20, 50))
        for (b in listOf(t, wh, e)) assertEquals("photo kept", Color.RED, b.getPixel(110, 50))
    }

    // ---------------------------------------------------------------- lens correction

    @Test
    fun `lens correction straightens barrel distortion and auto scale leaves no gaps`() {
        val w = 200; val h = 150
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f; val nn = cx * cx + cy * cy
        val grid = IntArray(w * h) { i -> if (i % w % 20 < 2 || i / w % 20 < 2) Color.BLACK else Color.rgb(230, 230, 230) }
        // Barrel-distort the grid (k = distortion 50 of the model), then correct it.
        val k = 0.35f * 0.5f
        val dist = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val dx = x - cx; val dy = y - cy
            val rd = kotlin.math.sqrt((dx * dx + dy * dy) / nn); var ru = rd
            repeat(20) { ru = rd / (1 - k * ru * ru) }
            val s = if (rd > 0) ru / rd else 1f
            val ux = kotlin.math.round(cx + dx * s).toInt(); val uy = kotlin.math.round(cy + dy * s).toInt()
            dist[y * w + x] = if (ux in 0 until w && uy in 0 until h) grid[uy * w + ux] else Color.rgb(230, 230, 230)
        }
        val fixed = com.example.engine.LensCorrection.apply(dist, w, h, com.example.engine.LensOptions(distortion = 50f, autoScale = false))
        fun misses(img: IntArray) = grid.indices.count { Color.green(grid[it]) < 100 && Color.green(img[it]) >= 100 }
        assertTrue("straighter: ${misses(dist)} -> ${misses(fixed)}", misses(fixed) < misses(dist) / 2)
        val pin = com.example.engine.LensCorrection.apply(grid, w, h, com.example.engine.LensOptions(distortion = -60f, autoScale = true))
        assertTrue("no empty pixels", pin.all { Color.alpha(it) == 255 })
        val noScale = com.example.engine.LensCorrection.apply(grid, w, h, com.example.engine.LensOptions(distortion = -60f, autoScale = false))
        assertEquals(0, Color.alpha(noScale[0]))
        assertTrue(com.example.engine.LensCorrection.apply(grid, w, h, com.example.engine.LensOptions()).contentEquals(grid))
    }

    @Test
    fun `lens correction aligns colour fringes, removes purple fringes and fixes vignetting`() {
        val w = 2000; val h = 40; val cx = (w - 1) / 2f
        // Red magnified by 0.5% about the centre (lateral chromatic aberration).
        val ca = IntArray(w * h) { i ->
            val x = i % w
            val red = if (cx + (x - cx) / 1.005f >= 1900f) 20 else 230
            val g = if (x >= 1900) 20 else 230
            Color.rgb(red, g, g)
        }
        val caFix = com.example.engine.LensCorrection.apply(ca, w, h, com.example.engine.LensOptions(redCyan = 83f))
        fun misalign(img: IntArray) = (10 until 30).sumOf { y -> (1880 until 1920).sumOf { x -> val p = img[y * w + x]; kotlin.math.abs(Color.red(p) - Color.green(p)) } }
        assertTrue("aligned: ${misalign(ca)} -> ${misalign(caFix)}", misalign(caFix) < misalign(ca) * 0.3)
        val fw = 120; val fh = 60
        val fr = IntArray(fw * fh) { i -> val x = i % fw; when { x < 60 -> Color.rgb(250, 250, 250); x < 63 -> Color.rgb(170, 60, 200); else -> Color.rgb(20, 20, 25) } }
        val frFix = com.example.engine.LensCorrection.apply(fr, fw, fh, com.example.engine.LensOptions(purpleFringe = 100f))
        val p = frFix[30 * fw + 61]
        assertTrue("fringe neutral", maxOf(Color.red(p), Color.green(p), Color.blue(p)) - minOf(Color.red(p), Color.green(p), Color.blue(p)) < 30)
        val flat = IntArray(fw * fh) { Color.rgb(170, 60, 200) }
        assertTrue("purple away from edges kept", com.example.engine.LensCorrection.apply(flat, fw, fh, com.example.engine.LensOptions(purpleFringe = 100f)).contentEquals(flat))
        val grey = IntArray(fw * fh) { Color.rgb(120, 120, 120) }
        val v = com.example.engine.LensCorrection.apply(grey, fw, fh, com.example.engine.LensOptions(vignette = 60f))
        assertTrue("corners brighter", Color.green(v[0]) > 140)
        assertEquals(120, Color.green(v[30 * fw + 60]))
    }

    // ---------------------------------------------------------------- red eye

    @Test
    fun `red eye darkens red pupils only`() {
        val w = 60; val h = 60
        val c = canvasOf(w, h, Color.rgb(220, 160, 130)) // skin
        for (y in 20..40) for (x in 20..40) if ((x - 30) * (x - 30) + (y - 30) * (y - 30) <= 100) c.pix[y * w + x] = Color.rgb(200, 40, 45)
        c.pix[27 * w + 27] = Color.WHITE // catch-light
        c.beginStroke(RetouchTool.RED_EYE, RetouchBrush(hardness = 1f, strength = 0.7f))
        c.stroke(floatArrayOf(30f, 30f), 16f)
        val pupil = c.pix[30 * w + 32]
        assertTrue("pupil no longer red: ${Integer.toHexString(pupil)}", Color.red(pupil) < 60 && kotlin.math.abs(Color.red(pupil) - Color.green(pupil)) < 15)
        assertEquals("catch-light kept", Color.WHITE, c.pix[27 * w + 27])
        assertEquals("skin kept", Color.rgb(220, 160, 130), c.pix[30 * w + 44])
        // Going over it again does not darken it more.
        c.stroke(floatArrayOf(30f, 30f), 16f)
        assertEquals(pupil, c.pix[30 * w + 32])
    }

    // ---------------------------------------------------------------- background & sky

    @Test
    fun `blur behind the subject keeps its colours out of the background`() {
        val w = 120; val h = 80
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 40..80 && y in 20..60) Color.rgb(230, 30, 30) else Color.rgb(30, 60, 200) }
        val subject = ByteArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 40..80 && y in 20..60) 255.toByte() else 0 }
        val out = com.example.engine.BackgroundOps.blurBehind(px, w, h, subject, 10f)
        for (i in listOf(40 * w + 60, 40 * w + 38, 10 * w + 10)) {
            val p = out[i]
            assertTrue("background colour only at $i: ${Integer.toHexString(p)}", Color.red(p) < 60 && Color.blue(p) > 170 && Color.alpha(p) == 255)
        }
        val r = com.example.engine.BackgroundOps.coverRect(400, 200, 100, 100)
        assertEquals(100f, r[0], 0.5f); assertEquals(300f, r[2], 0.5f); assertEquals(0f, r[1], 0.5f); assertEquals(200f, r[3], 0.5f)
    }

    @Test
    fun `sky is found above a skyline and new skies are drawn`() {
        val w = 320; val h = 200
        val rnd = java.util.Random(2)
        val truth = BooleanArray(w * h)
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val ground = y > 130 + 15 * kotlin.math.sin(x / 35.0) || (x in 190..230 && y > 75)
            truth[i] = !ground
            if (!ground) { val t = y / 140.0; Color.rgb((60 + 120 * t).toInt(), (120 + 90 * t).toInt(), (220 + 25 * t).toInt()) }
            else { val v = rnd.nextInt(50); Color.rgb(80 + v, 100 + v, 50 + v / 2) }
        }
        val m = com.example.engine.SkyEngine.skyMask(px, w, h)
        assertNotNull(m)
        var inter = 0; var uni = 0
        for (i in 0 until w * h) { val a = m!![i] > 0.5f; if (a && truth[i]) inter++; if (a || truth[i]) uni++ }
        assertTrue("IoU ${inter.toFloat() / uni}", inter.toFloat() / uni > 0.95f)
        val noisy = IntArray(w * h) { Color.rgb(100 + rnd.nextInt(80), 90 + rnd.nextInt(60), 80 + rnd.nextInt(50)) }
        assertNull("no sky in texture", com.example.engine.SkyEngine.skyMask(noisy, w, h))
        for (p in com.example.engine.SkyPreset.values()) {
            val s = com.example.engine.SkyEngine.render(p, 64, 40, 0.7f)
            assertTrue(p.name, s.size == 64 * 40 && s.all { Color.alpha(it) == 255 })
        }
        // Sunset is warmer near the horizon than at the top.
        val sunset = com.example.engine.SkyEngine.render(com.example.engine.SkyPreset.SUNSET, 64, 40, 1f)
        assertTrue(Color.red(sunset[38 * 64 + 5]) > Color.red(sunset[1 * 64 + 5]))
    }

    // ---------------------------------------------------------------- vector shapes

    @Test
    fun `vector shapes fill their box and draw crisply`() {
        val kinds = com.example.data.model.ShapeKind.values().filter {
            it != com.example.data.model.ShapeKind.LINE && it != com.example.data.model.ShapeKind.ARROW && it != com.example.data.model.ShapeKind.PATH && it != com.example.data.model.ShapeKind.HEART
        }
        for (k in kinds) {
            val b = android.graphics.RectF()
            com.example.engine.ShapeRenderer.outline(com.example.data.model.ShapeConfig(kind = k, width = 200f, height = 100f, sides = 6)).computeBounds(b, true)
            assertEquals("$k left", 0f, b.left, 0.5f); assertEquals("$k right", 200f, b.right, 0.5f)
            assertEquals("$k top", 0f, b.top, 0.5f); assertEquals("$k bottom", 100f, b.bottom, 0.5f)
        }
        val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        com.example.engine.ShapeRenderer.draw(cv, com.example.data.model.ShapeConfig(kind = com.example.data.model.ShapeKind.ELLIPSE, width = 100f, height = 100f, fillColor = Color.RED, strokeEnabled = true, strokeColor = Color.BLUE, strokeWidth = 6f))
        assertEquals(Color.RED, bmp.getPixel(50, 50))
        assertEquals(0, Color.alpha(bmp.getPixel(2, 2)))
        assertTrue("stroke on the edge", Color.blue(bmp.getPixel(50, 1)) > 150)
        bmp.eraseColor(Color.TRANSPARENT)
        com.example.engine.ShapeRenderer.draw(cv, com.example.data.model.ShapeConfig(kind = com.example.data.model.ShapeKind.ARROW, width = 100f, height = 100f, lineFlip = true, strokeEnabled = true, strokeColor = Color.GREEN, strokeWidth = 4f))
        assertTrue("arrow from bottom-left", Color.green(bmp.getPixel(10, 90)) > 150)
        assertTrue("towards top-right", Color.green(bmp.getPixel(92, 8)) > 150)
        assertEquals(0, Color.alpha(bmp.getPixel(10, 10)))
    }

    @Test
    fun `pen path becomes a shape box and is saved with the project`() {
        val nodes = listOf(
            com.example.data.model.PathNode(100f, 100f), com.example.data.model.PathNode(300f, 120f),
            com.example.data.model.PathNode(200f, 260f)
        )
        val (cfg, tl) = com.example.engine.ShapeRenderer.fromPen(nodes, true, com.example.data.model.ShapeConfig())
        assertEquals(com.example.data.model.ShapeKind.PATH, cfg.kind)
        assertEquals(100f, tl[0], 0.01f); assertEquals(100f, tl[1], 0.01f)
        assertEquals(200f, cfg.width, 0.01f); assertEquals(160f, cfg.height, 0.01f)
        assertEquals(0f, cfg.nodes[0].x, 0.01f); assertEquals(160f, cfg.nodes[2].y, 0.01f)
        val repo = ProjectRepository(context)
        val layer = Layer(id = "shape-1", name = "Shape", type = LayerType.SHAPE, shapeConfig = cfg.copy(strokeEnabled = true, strokeWidth = 12f))
        val proj = Project(id = "shape_proj", name = "s", width = 400, height = 300).apply { layers.add(layer) }
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val loaded = runBlocking { repo.getProjectById("shape_proj") }!!.layers.single()
        assertEquals(LayerType.SHAPE, loaded.type)
        assertEquals(cfg.copy(strokeEnabled = true, strokeWidth = 12f), loaded.shapeConfig)
    }

    // ---------------------------------------------------------------- RAW (DNG)

    /** Minimal little-endian DNG: one 16-bit RGGB raw image, uncompressed or lossless JPEG. */
    private fun dng(raw: IntArray, w: Int, h: Int, lj92: Boolean, neutral: FloatArray): ByteArray {
        val data: ByteArray = if (lj92) {
            val o = java.io.ByteArrayOutputStream()
            fun w8(v: Int) { o.write(v and 255) }
            fun w16(v: Int) { w8(v shr 8); w8(v) }
            w8(0xFF); w8(0xD8)
            w8(0xFF); w8(0xC3); w16(11); w8(16); w16(h); w16(w); w8(1); w8(1); w8(0x11); w8(0)
            w8(0xFF); w8(0xC4); w16(2 + 1 + 16 + 17); w8(0); for (l in 1..16) w8(if (l == 5) 17 else 0); for (sym in 0..16) w8(sym)
            w8(0xFF); w8(0xDA); w16(8); w8(1); w8(1); w8(0); w8(1); w8(0); w8(0)
            var acc = 0; var n = 0
            fun put(v: Int, bits: Int) {
                for (k in bits - 1 downTo 0) {
                    acc = (acc shl 1) or ((v shr k) and 1); n++
                    if (n == 8) { o.write(acc and 255); if (acc and 255 == 0xFF) o.write(0); acc = 0; n = 0 }
                }
            }
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val pred = if (x == 0 && y == 0) 1 shl 15 else if (y == 0) raw[i - 1] else if (x == 0) raw[i - w] else raw[i - 1]
                val d = raw[i] - pred
                val sz = if (d == 0) 0 else 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(d))
                put(sz, 5)
                if (sz > 0) put(if (d < 0) d + (1 shl sz) - 1 else d, sz)
            }
            if (n > 0) put(0x7F, 8 - n)
            w8(0xFF); w8(0xD9)
            o.toByteArray()
        } else ByteArray(w * h * 2).also { b -> for (i in raw.indices) { b[2 * i] = raw[i].toByte(); b[2 * i + 1] = (raw[i] shr 8).toByte() } }
        // (tag, type, values); rationals as numerator, denominator pairs.
        val e = listOf(
            Triple(254, 4, intArrayOf(0)), Triple(256, 4, intArrayOf(w)), Triple(257, 4, intArrayOf(h)), Triple(258, 3, intArrayOf(16)),
            Triple(259, 3, intArrayOf(if (lj92) 7 else 1)), Triple(262, 3, intArrayOf(32803)), Triple(273, 4, intArrayOf(8)),
            Triple(277, 3, intArrayOf(1)), Triple(278, 4, intArrayOf(h)), Triple(279, 4, intArrayOf(data.size)),
            Triple(33421, 3, intArrayOf(2, 2)), Triple(33422, 1, intArrayOf(0, 1, 1, 2)), Triple(50706, 1, intArrayOf(1, 4, 0, 0)),
            Triple(50714, 4, intArrayOf(64)), Triple(50717, 4, intArrayOf(4095)),
            Triple(50728, 5, neutral.flatMap { listOf((it * 10000).toInt(), 10000) }.toIntArray())
        )
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        fun u32(v: Int) { u16(v and 0xFFFF); u16((v ushr 16) and 0xFFFF) }
        val pad = data.size and 1
        val ifd = 8 + data.size + pad
        out.write('I'.code); out.write('I'.code); u16(42); u32(ifd)
        out.write(data); if (pad == 1) out.write(0)
        val extra = java.io.ByteArrayOutputStream()
        val extraStart = ifd + 2 + e.size * 12 + 4
        u16(e.size)
        for ((tag, type, v) in e) {
            val size = when (type) { 3 -> 2; 4, 5 -> 4; else -> 1 }
            val count = if (type == 5) v.size / 2 else v.size
            u16(tag); u16(type); u32(count)
            val bytes = java.io.ByteArrayOutputStream()
            v.forEach { x -> for (k in 0 until size) bytes.write((x shr (8 * k)) and 255) }
            val bb = bytes.toByteArray()
            if (bb.size <= 4) { out.write(bb); repeat(4 - bb.size) { out.write(0) } } else { u32(extraStart + extra.size()); extra.write(bb) }
        }
        u32(0); out.write(extra.toByteArray())
        return out.toByteArray()
    }

    @Test
    fun `dng raw photos are decoded and developed with the right colours`() {
        val w = 64; val h = 48
        val neutral = floatArrayOf(0.5f, 1f, 0.7f)
        val raw = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val rgb = if (x < w / 2) floatArrayOf(0.6f, 0.05f, 0.05f) else floatArrayOf(0.3f, 0.3f, 0.3f)
            val c = when { y % 2 == 0 && x % 2 == 0 -> 0; y % 2 == 1 && x % 2 == 1 -> 2; else -> 1 }
            (64 + rgb[c] * neutral[c] * (4095 - 64)).toInt()
        }
        val plain = dng(raw, w, h, false, neutral); val packed = dng(raw, w, h, true, neutral)
        assertTrue(com.example.engine.RawDecoder.isDng(plain) && com.example.engine.RawDecoder.isDng(packed))
        assertFalse(com.example.engine.RawDecoder.isDng(ByteArray(64)))
        val a = com.example.engine.RawDecoder.decode(plain); val b = com.example.engine.RawDecoder.decode(packed)
        assertTrue("lossless JPEG decodes exactly", a.data.contentEquals(b.data))
        for (half in listOf(false, true)) {
            val (px, ow, oh) = com.example.engine.RawDecoder.develop(a, com.example.engine.RawDevelopOptions(highlights = 0f, shadows = 0f, contrast = 0f, saturation = 0f, halfSize = half))
            val red = px[oh / 2 * ow + ow / 4]; val grey = px[oh / 2 * ow + ow * 3 / 4]
            assertTrue("red ($half)", Color.red(red) > 3 * Color.green(red) && Color.red(red) > 150)
            assertTrue("grey is neutral ($half)", kotlin.math.abs(Color.red(grey) - Color.green(grey)) < 6 && kotlin.math.abs(Color.blue(grey) - Color.green(grey)) < 6)
        }
        val (o6, w6, h6) = com.example.engine.RawDecoder.orient(Triple(IntArray(6) { it }, 3, 2), 6)
        assertEquals(2, w6); assertEquals(3, h6); assertEquals(listOf(3, 0, 4, 1, 5, 2), o6.toList())
    }

    // ---------------------------------------------------------------- content-aware scale, puppet

    @Test
    fun `content aware scale keeps an object's shape and puppet pins hold`() {
        val w = 600; val h = 300
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w; val dx = x - 200; val dy = y - 150
            if (dx * dx + dy * dy < 3600) Color.rgb(220, 30, 30) else Color.rgb(60 + x / 6, 90 + y / 5, 160)
        }
        fun redWidth(img: IntArray, ww: Int) = (0 until ww).count { x -> val p = img[150 * ww + x]; Color.red(p) > 180 && Color.green(p) < 80 }
        val narrow = com.example.engine.ContentAwareScale.scale(px, w, h, 420, h, null)
        assertTrue("circle kept: ${redWidth(narrow, 420)}", kotlin.math.abs(redWidth(narrow, 420) - redWidth(px, w)) <= 6)
        val wide = com.example.engine.ContentAwareScale.scale(px, w, h, 780, h, null)
        assertTrue("enlarged: ${redWidth(wide, 780)}", kotlin.math.abs(redWidth(wide, 780) - redWidth(px, w)) <= 6)
        val o = FloatArray(2)
        val pins = listOf(com.example.engine.PuppetWarp.Pin(100f, 100f, 100f, 100f), com.example.engine.PuppetWarp.Pin(300f, 100f, 300f, 160f))
        com.example.engine.PuppetWarp.map(300f, 100f, pins, true, out = o)
        assertEquals(160f, o[1], 0.01f)
        com.example.engine.PuppetWarp.map(105f, 100f, pins, true, out = o)
        assertTrue("near the fixed pin stays: ${o[1]}", kotlin.math.abs(o[1] - 100f) < 6f)
    }

    // ---------------------------------------------------------------- export extras, guides, collage

    @Test
    fun `deband smooths stepped gradients and frames and watermarks are drawn`() {
        val w = 256; val h = 64
        // A gradient quantised to steps of 4 levels (banding).
        val px = IntArray(w * h) { i -> val v = 60 + ((i % w) / 8) * 4 / 4 * 1; val q = (v / 4) * 4; Color.rgb(q, q, q) }
        val rgba = com.example.engine.Deband.smooth(px, w, h)
        fun maxStep(f: (Int) -> Float) = (1 until w).maxOf { x -> kotlin.math.abs(f(32 * w + x) - f(32 * w + x - 1)) }
        val before = maxStep { Color.green(px[it]).toFloat() }
        val after = maxStep { rgba[it * 4 + 1] * 255f }
        assertTrue("steps smaller: $before -> $after", after < before * 0.6f)
        val img = Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val framed = com.example.engine.ExportDecor.frame(img, com.example.engine.ExportFrame.POLAROID, 5f)
        assertEquals(108, framed.width); assertEquals(100, framed.height) // 4 px frame (5% of 80), polaroid bottom 4×
        assertEquals(Color.WHITE, framed.getPixel(1, 1)); assertEquals(Color.RED, framed.getPixel(50, 40))
        val marked = img.copy(Bitmap.Config.ARGB_8888, true)
        com.example.engine.ExportDecor.watermark(marked, "PhotoEasy", com.example.engine.WatermarkPosition.CENTER, 15f, 1f)
        assertTrue("watermark drawn", (0 until 100).any { x -> marked.getPixel(x, 42) != Color.RED })
        val settings = com.example.engine.ExportSettings(displayP3 = true, deband = true, frame = com.example.engine.ExportFrame.WHITE, watermarkText = "x")
        assertEquals(settings, com.example.engine.ExportSettings.fromJson(settings.toJson()).copy(fileName = settings.fileName))
    }

    @Test
    fun `guides are saved with the project and collage cells keep equal gaps`() {
        val repo = ProjectRepository(context)
        val proj = Project(id = "guides_proj", name = "g", width = 400, height = 300, guidesX = listOf(100f, 250f), guidesY = listOf(75f))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val loaded = runBlocking { repo.getProjectById("guides_proj") }!!
        assertEquals(listOf(100f, 250f), loaded.guidesX); assertEquals(listOf(75f), loaded.guidesY)
        for (n in 1..9) assertTrue("templates for $n", com.example.engine.CollageTemplates.forCount(n).all { it.size == n.coerceAtLeast(1) })
        val cells = com.example.engine.CollageTemplates.grid(2, 2)
        val a = com.example.engine.CollageTemplates.cellRect(cells[0], 1000, 500, 0.02f)
        val b = com.example.engine.CollageTemplates.cellRect(cells[1], 1000, 500, 0.02f)
        assertEquals(10f, a[0], 0.01f); assertEquals(10f, b[2] - b[2] + (1000f - b[2]), 0.01f)
        assertEquals("gap between = outer gap", 10f, b[0] - a[2], 0.01f)
    }

    @Test
    fun `grain adds a fixed pattern that scales with the image`() {
        fun grained(size: Int): IntArray {
            val a = IntArray(size * size) { Color.rgb(128, 128, 128) }
            com.example.engine.NoiseAndGrain.addGrain(a, size, size, 60f, 40f, 50f)
            return a
        }
        val a = grained(200); val b = grained(200)
        assertTrue("same every time", a.contentEquals(b))
        val vals = a.map { Color.red(it) }
        val m = vals.average(); val sd = kotlin.math.sqrt(vals.sumOf { (it - m) * (it - m) } / vals.size)
        assertTrue("visible grain: $sd", sd > 4)
        assertTrue("monochrome", a.all { Color.red(it) == Color.green(it) && Color.green(it) == Color.blue(it) })
        // Half the resolution: the same pattern at half the size (compare a pixel and its double).
        val big = grained(1000); val small = grained(500)
        var close = 0; var total = 0
        for (y in 0 until 500 step 23) for (x in 0 until 500 step 23) {
            total++
            if (kotlin.math.abs(Color.red(small[y * 500 + x]) - Color.red(big[(y * 2) * 1000 + x * 2])) <= 3) close++
        }
        assertTrue("pattern lines up across resolutions: $close / $total", close >= total * 0.9)
        assertFalse(ColorAdjustments(grainAmount = 10f).isIdentity())
        // Saved with the adjustments.
        val adj = ColorAdjustments(noiseReduction = 35f, grainAmount = 20f, grainSize = 60f, grainRoughness = 10f)
        assertEquals(adj, com.example.engine.AdjustmentsJson.fromJson(JSONObject(com.example.engine.AdjustmentsJson.toJson(adj).toString())))
    }

    // --- Blend If -----------------------------------------------------------------------------

    @Test
    fun `blend if weights hard and split handles`() {
        val e = com.example.engine.BlendIfEngine
        // Hard low handle at 100: below hidden, from it on shown.
        assertEquals(0f, e.weight(99f, 100f, 100f, 255f, 255f), 0f)
        assertEquals(1f, e.weight(100f, 100f, 100f, 255f, 255f), 0f)
        // Split 50/150: halfway at 100.
        assertEquals(0.5f, e.weight(100f, 50f, 150f, 255f, 255f), 0.001f)
        // Split high 200/240.
        assertEquals(1f, e.weight(200f, 0f, 0f, 200f, 240f), 0f)
        assertEquals(0.5f, e.weight(220f, 0f, 0f, 200f, 240f), 0.001f)
        assertEquals(0f, e.weight(241f, 0f, 0f, 200f, 240f), 0f)
        assertTrue(com.example.data.model.BlendIf().isIdentity())
    }

    @Test
    fun `blend if hides a layer by its own tones and by the tones under it`() {
        // Under: left half black, right half white. Layer: red everywhere, dark grey bottom row.
        val w = 20; val h = 10
        val under = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) under.setPixel(x, y, if (x < 10) Color.BLACK else Color.WHITE)
        val layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) layer.setPixel(x, y, if (y == h - 1) Color.rgb(20, 20, 20) else Color.RED)
        // Show only over the light part of the image under it.
        val onLight = com.example.engine.BlendIfEngine.apply(layer.copy(Bitmap.Config.ARGB_8888, true), under,
            com.example.data.model.BlendIf(underLow0 = 128f, underLow1 = 128f))
        assertEquals(0, Color.alpha(onLight.getPixel(3, 3)))
        assertEquals(255, Color.alpha(onLight.getPixel(15, 3)))
        assertEquals(Color.RED, onLight.getPixel(15, 3))
        // Hide the layer's own darks.
        val noDarks = com.example.engine.BlendIfEngine.apply(layer.copy(Bitmap.Config.ARGB_8888, true), under,
            com.example.data.model.BlendIf(thisLow0 = 50f, thisLow1 = 50f))
        assertEquals(0, Color.alpha(noDarks.getPixel(5, h - 1)))
        assertEquals(255, Color.alpha(noDarks.getPixel(5, 2)))
        // Through the renderer and saved with the project.
        val repo = ProjectRepository(context)
        val proj = Project(id = "blendif_proj", name = "BI", width = w, height = h)
        proj.layers.add(Layer(id = "u", name = "U", type = LayerType.IMAGE, bitmap = under, contentWidth = w.toFloat(), contentHeight = h.toFloat()))
        val top = Layer(id = "t", name = "T", type = LayerType.IMAGE, bitmap = layer, contentWidth = w.toFloat(), contentHeight = h.toFloat(),
            blendIf = com.example.data.model.BlendIf(channel = 0, underLow0 = 100f, underLow1 = 140f))
        proj.layers.add(top)
        val out = runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, proj.layers, w, h, includeBackground = false) }
        assertEquals(Color.BLACK, out.getPixel(3, 3))
        assertEquals(Color.RED, out.getPixel(15, 3))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val loaded = runBlocking { repo.getProjectById("blendif_proj") }!!.layers.first { it.id == "t" }.blendIf
        assertEquals(top.blendIf, loaded)
    }

    // --- Blend modes, Fill, channels, knockout, Pass Through ---------------------------------

    @Test
    fun `photoshop blend mode formulas`() {
        val m = com.example.engine.BlendMath
        val o = FloatArray(3)
        fun one(mode: com.example.data.model.BlendModeType, d: Float, s: Float, fill: Float = 1f): Float {
            m.blend(mode, floatArrayOf(d, d, d), floatArrayOf(s, s, s), o, fill); return o[0]
        }
        assertEquals(0.2f, one(com.example.data.model.BlendModeType.LINEAR_BURN, 0.5f, 0.7f), 1e-4f)
        assertEquals(0f, one(com.example.data.model.BlendModeType.LINEAR_BURN, 0.2f, 0.3f), 1e-4f)
        assertEquals(0.3f, one(com.example.data.model.BlendModeType.SUBTRACT, 0.5f, 0.2f), 1e-4f)
        assertEquals(1f, one(com.example.data.model.BlendModeType.DIVIDE, 0.6f, 0.3f), 1e-4f)
        assertEquals(0.5f, one(com.example.data.model.BlendModeType.DIVIDE, 0.25f, 0.5f), 1e-4f)
        assertEquals(0.4f, one(com.example.data.model.BlendModeType.PIN_LIGHT, 0.8f, 0.2f), 1e-4f)   // min(0.8, 0.4)
        assertEquals(0.6f, one(com.example.data.model.BlendModeType.PIN_LIGHT, 0.2f, 0.8f), 1e-4f)   // max(0.2, 0.6)
        assertEquals(1f, one(com.example.data.model.BlendModeType.HARD_MIX, 0.6f, 0.5f), 0f)
        assertEquals(0f, one(com.example.data.model.BlendModeType.HARD_MIX, 0.4f, 0.5f), 0f)
        // Vivid Light: burn below half, dodge above.
        assertEquals(0f, one(com.example.data.model.BlendModeType.VIVID_LIGHT, 0.4f, 0.2f), 1e-4f)    // burn(0.4, 0.4) = 1 - 0.6/0.4 -> 0
        assertEquals(0.8f, one(com.example.data.model.BlendModeType.VIVID_LIGHT, 0.4f, 0.75f), 1e-4f) // dodge(0.4, 0.5) = 0.8
        // Darker / Lighter Color pick a whole colour by luminosity.
        m.blend(com.example.data.model.BlendModeType.DARKER_COLOR, floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 0f, 1f), o)
        assertEquals(listOf(0f, 0f, 1f), o.toList())
        m.blend(com.example.data.model.BlendModeType.LIGHTER_COLOR, floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 0f, 1f), o)
        assertEquals(listOf(1f, 0f, 0f), o.toList())
        // Every mode is offered on every Android version, groups also get Pass Through.
        assertTrue(com.example.data.model.BlendModeType.getAvailableModes().containsAll(listOf(com.example.data.model.BlendModeType.SOFT_LIGHT, com.example.data.model.BlendModeType.DISSOLVE, com.example.data.model.BlendModeType.HARD_MIX, com.example.data.model.BlendModeType.DIVIDE)))
        assertFalse(com.example.data.model.BlendModeType.PASS_THROUGH in com.example.data.model.BlendModeType.getAvailableModes())
        assertEquals(com.example.data.model.BlendModeType.PASS_THROUGH, com.example.data.model.BlendModeType.getAvailableModes(group = true).first())
    }

    @Test
    fun `fill differs from opacity for the special eight and channels limit the blend`() {
        val m = com.example.engine.BlendMath
        val back = Color.rgb(100, 100, 100)
        val lay = solid(2, 2, Color.rgb(100, 100, 100))
        // Normal: Fill works like opacity.
        val t1 = solid(2, 2, Color.BLACK)
        m.compose(t1, solid(2, 2, Color.WHITE), com.example.data.model.BlendModeType.NORMAL, 1f, fill = 0.5f)
        assertEquals(128f, (Color.red(t1.getPixel(0, 0))).toFloat(), 1f)
        // Linear Dodge (Add): Fill 50% fades the layer to black (its neutral), not to transparent.
        val byFill = solid(2, 2, back); m.compose(byFill, lay, com.example.data.model.BlendModeType.ADD, 1f, fill = 0.5f)
        val byOpacity = solid(2, 2, back); m.compose(byOpacity, lay, com.example.data.model.BlendModeType.ADD, 0.5f)
        assertEquals(150f, (Color.red(byFill.getPixel(0, 0))).toFloat(), 1f)     // 100 + 100*0.5
        assertEquals(150f, (Color.red(byOpacity.getPixel(0, 0))).toFloat(), 1f)  // same for Add
        // Color Burn: opacity 50% mixes the burned result back, Fill 50% burns with a lighter layer.
        val cbFill = solid(2, 2, back); m.compose(cbFill, lay, com.example.data.model.BlendModeType.COLOR_BURN, 1f, fill = 0.5f)
        val cbOpacity = solid(2, 2, back); m.compose(cbOpacity, lay, com.example.data.model.BlendModeType.COLOR_BURN, 0.5f)
        assertNotEquals(Color.red(cbFill.getPixel(0, 0)), Color.red(cbOpacity.getPixel(0, 0)))
        // Fill 0 in Normal: nothing changes.
        val none = solid(2, 2, back); m.compose(none, solid(2, 2, Color.RED), com.example.data.model.BlendModeType.NORMAL, 1f, fill = 0f)
        assertEquals(back, none.getPixel(0, 0))
        // Channels G and B only: red keeps the backdrop.
        val ch = solid(2, 2, Color.rgb(10, 10, 10)); m.compose(ch, solid(2, 2, Color.WHITE), com.example.data.model.BlendModeType.NORMAL, 1f, channels = 0b110)
        assertEquals(Color.rgb(10, 255, 255), ch.getPixel(0, 0))
        // Dissolve: pixels are either fully the layer or the backdrop.
        val dis = solid(20, 20, Color.BLACK); m.compose(dis, solid(20, 20, Color.WHITE), com.example.data.model.BlendModeType.DISSOLVE, 0.5f)
        var white = 0
        for (y in 0 until 20) for (x in 0 until 20) {
            val r = Color.red(dis.getPixel(x, y)); assertTrue(r == 0 || r == 255); if (r == 255) white++
        }
        assertTrue(white in 120..280)
    }

    @Test
    fun `blend if keeps a separate range for each channel`() {
        val b0 = com.example.data.model.BlendIf()
        val red = com.example.data.model.BlendIfRange(thisHigh0 = 200f, thisHigh1 = 200f)
        val grey = com.example.data.model.BlendIfRange(thisLow0 = 30f, thisLow1 = 30f)
        val b = b0.withRange(1, red).withRange(0, grey)
        assertEquals(red, b.rangeFor(1))
        assertEquals(grey, b.rangeFor(0))
        assertEquals(0, b.channel)
        // Switching the edited channel keeps both ranges.
        assertEquals(red, b.editing(2).rangeFor(1))
        // Red 255 pixel: hidden by the red range; dark pixel: hidden by the grey range; mid grey shows.
        val px = intArrayOf(Color.RED, Color.rgb(10, 10, 10), Color.rgb(120, 120, 120))
        com.example.engine.BlendIfEngine.applyPixels(px, null, b)
        assertEquals(0, Color.alpha(px[0]))
        assertEquals(0, Color.alpha(px[1]))
        assertEquals(255, Color.alpha(px[2]))
    }

    @Test
    fun `pass through groups blend their members into the image below`() {
        val w = 4; val h = 4
        fun img(id: String, c: Int, parent: String? = null, mode: com.example.data.model.BlendModeType = com.example.data.model.BlendModeType.NORMAL) =
            Layer(id = id, name = id, type = LayerType.IMAGE, bitmap = solid(w, h, c), contentWidth = w.toFloat(), contentHeight = h.toFloat(),
                parentId = parent, blendMode = mode)
        fun render(groupMode: com.example.data.model.BlendModeType): Int {
            val layers = mutableListOf(
                img("bg", Color.rgb(200, 200, 200)),
                img("m", Color.rgb(128, 128, 128), parent = "g", mode = com.example.data.model.BlendModeType.MULTIPLY),
                Layer(id = "g", name = "g", type = LayerType.GROUP, blendMode = groupMode)
            )
            return runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, layers, w, h, includeBackground = false) }.getPixel(1, 1)
        }
        // Pass Through: the member multiplies the background (200 * 128 / 255 ~ 100).
        assertEquals(100f, (Color.red(render(com.example.data.model.BlendModeType.PASS_THROUGH))).toFloat(), 2f)
        // Normal group: the member is blended inside the group alone, so it shows as it is.
        assertEquals(128f, (Color.red(render(com.example.data.model.BlendModeType.NORMAL))).toFloat(), 2f)
    }

    @Test
    fun `deep knockout with zero fill reveals the bottom layer and options persist`() {
        val w = 4; val h = 4
        val bg = Layer(id = "bg", name = "bg", type = LayerType.IMAGE, bitmap = solid(w, h, Color.BLUE), contentWidth = 4f, contentHeight = 4f)
        val mid = Layer(id = "mid", name = "mid", type = LayerType.IMAGE, bitmap = solid(w, h, Color.GREEN), contentWidth = 4f, contentHeight = 4f)
        val hole = Layer(id = "hole", name = "hole", type = LayerType.IMAGE, bitmap = solid(w, h, Color.RED), contentWidth = 4f, contentHeight = 4f,
            fillOpacity = 0f, knockout = com.example.data.model.Knockout.DEEP, blendChannels = 7)
        val out = runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, listOf(bg, mid, hole), w, h, includeBackground = false) }
        assertEquals(Color.BLUE, out.getPixel(1, 1))
        // No knockout and Fill 0: the green layer stays.
        hole.knockout = 0
        val out2 = runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, listOf(bg, mid, hole), w, h, includeBackground = false) }
        assertEquals(Color.GREEN, out2.getPixel(1, 1))
        // Saved with the project.
        hole.knockout = com.example.data.model.Knockout.SHALLOW
        hole.blendChannels = 0b101
        hole.blendIf = com.example.data.model.BlendIf().withRange(3, com.example.data.model.BlendIfRange(underLow0 = 40f, underLow1 = 90f))
        val repo = ProjectRepository(context)
        val proj = Project(id = "blendopts_proj", name = "BO", width = w, height = h)
        proj.layers.addAll(listOf(bg, mid, hole))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        val l = runBlocking { repo.getProjectById("blendopts_proj") }!!.layers.first { it.id == "hole" }
        assertEquals(0f, l.fillOpacity, 0.001f)
        assertEquals(0b101, l.blendChannels)
        assertEquals(com.example.data.model.Knockout.SHALLOW, l.knockout)
        assertEquals(hole.blendIf, l.blendIf)
    }

    // --- Magic wand: Photoshop tolerance, big samples, Similar / Grow; Quick Selection spacing ----

    @Test
    fun `wand photoshop tolerance compares each rgb channel within 0-255 levels`() {
        val bmp = Bitmap.createBitmap(40, 10, Bitmap.Config.ARGB_8888)
        for (y in 0 until 10) for (x in 0 until 40) bmp.setPixel(x, y, if (x < 20) Color.rgb(100, 100, 100) else Color.rgb(120, 100, 100))
        val src = com.example.engine.MagicWandEngine.buildSource(bmp, 40, 10, rgb = true)
        val opts = com.example.engine.WandOptions(sampleSize = 1, cleanNoise = false, softEdges = false, photoshopTolerance = true)
        fun sel(tol: Int) = com.example.engine.MagicWandEngine.computeMask(src, 5.5f, 5.5f, tol, true, opts, null)!!
        assertEquals(0, sel(19)[5 * 40 + 30].toInt())
        assertEquals(255, sel(20)[5 * 40 + 30].toInt() and 0xFF)
        assertEquals(0, sel(0)[5 * 40 + 30].toInt())
        assertEquals(255, sel(0)[5 * 40 + 10].toInt() and 0xFF)
        // A 101 x 101 sample averages a big area (allowed, no crash).
        val big = com.example.engine.MagicWandEngine.computeMask(src, 5.5f, 5.5f, 10, true, opts.copy(sampleSize = 101), null)
        assertTrue(big != null)
    }

    @Test
    fun `select similar adds same colours anywhere and grow only touching ones`() {
        val w = 60; val h = 20
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        for (y in 5 until 15) { for (x in 5 until 15) bmp.setPixel(x, y, Color.RED); for (x in 40 until 50) bmp.setPixel(x, y, Color.RED) }
        // Red next to the first square, touching it: grow reaches it.
        for (y in 5 until 15) for (x in 15 until 18) bmp.setPixel(x, y, Color.rgb(240, 10, 10))
        val src = com.example.engine.MagicWandEngine.buildSource(bmp, w, h)
        fun startMask(): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8).also {
            android.graphics.Canvas(it).drawRect(6f, 6f, 13f, 13f, android.graphics.Paint().apply { color = Color.BLACK })
        }
        val opts = com.example.engine.WandOptions(cleanNoise = false, softEdges = false)
        fun a(m: Bitmap, x: Int, y: Int) = m.copy(Bitmap.Config.ARGB_8888, false).getPixel(x, y) ushr 24
        val similar = startMask()
        assertTrue(com.example.engine.MagicWandEngine.extendByColour(src, similar, 20, contiguous = false, options = opts))
        assertTrue(a(similar, 45, 10) > 200)   // the far square
        assertTrue(a(similar, 16, 10) > 200)   // the touching strip
        assertTrue(a(similar, 30, 10) < 50)    // white stays out
        val grow = startMask()
        assertTrue(com.example.engine.MagicWandEngine.extendByColour(src, grow, 20, contiguous = true, options = opts))
        assertTrue(a(grow, 16, 10) > 200)
        assertTrue(a(grow, 45, 10) < 50)
    }

    @Test
    fun `quick selection spacing thins the stroke dabs`() {
        val pts = (0..100).map { android.graphics.PointF(it.toFloat(), 0f) }
        val spaced = com.example.engine.QuickSelectEngine.spaced(pts, 10f)
        assertEquals(11, spaced.size) // 0, 10, ..., 90 and the last point (100)
        assertEquals(pts.size, com.example.engine.QuickSelectEngine.spaced(pts, 0.5f).size)
    }

    // --- Smart Sharpen -----------------------------------------------------------------------

    private fun bars(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until h) for (x in 0 until w) setPixel(x, y, if ((x / 6) % 2 == 0) Color.rgb(60, 60, 60) else Color.rgb(190, 190, 190))
    }

    private fun boxBlurH(b: Bitmap, len: Int): Bitmap {
        val out = b.copy(Bitmap.Config.ARGB_8888, true)
        for (y in 0 until b.height) for (x in 0 until b.width) {
            var s = 0
            for (k in -(len / 2)..(len / 2)) s += Color.red(b.getPixel((x + k).coerceIn(0, b.width - 1), y))
            val v = s / len
            out.setPixel(x, y, Color.rgb(v, v, v))
        }
        return out
    }

    private fun err(a: Bitmap, b: Bitmap): Double {
        var e = 0.0
        for (y in 4 until a.height - 4) for (x in 8 until a.width - 8) e += kotlin.math.abs(Color.red(a.getPixel(x, y)) - Color.red(b.getPixel(x, y)))
        return e
    }

    @Test
    fun `smart sharpen motion deconvolution brings back detail`() {
        val sharp = bars(72, 16)
        val blurred = boxBlurH(sharp, 5)
        val p = com.example.engine.ProEffectParams(100f, 2.5f, 0f, mode = 2, angle = 0f)
        val fixed = com.example.engine.ProEffects.apply(blurred, com.example.data.model.ProFilterType.SHARPEN, p)
        assertTrue("error ${err(fixed, sharp)} vs ${err(blurred, sharp)}", err(fixed, sharp) < err(blurred, sharp) * 0.9)
    }

    @Test
    fun `smart sharpen lens deconvolution brings back detail`() {
        val sharp = bars(72, 72)
        val blurred = com.example.engine.ProEffects.gaussian(sharp, 1.2f)
        val p = com.example.engine.ProEffectParams(100f, 2f, 0f, mode = 1)
        val fixed = com.example.engine.ProEffects.apply(blurred, com.example.data.model.ProFilterType.SHARPEN, p)
        assertTrue("error ${err(fixed, sharp)} vs ${err(blurred, sharp)}", err(fixed, sharp) < err(blurred, sharp))
    }

    @Test
    fun `smart sharpen without halos does not overshoot an edge`() {
        val edge = Bitmap.createBitmap(40, 8, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 8) for (x in 0 until 40) setPixel(x, y, if (x < 20) Color.rgb(80, 80, 80) else Color.rgb(160, 160, 160))
        }
        fun maxRed(b: Bitmap): Int { var m = 0; for (x in 0 until 40) m = maxOf(m, Color.red(b.getPixel(x, 4))); return m }
        val usm = com.example.engine.ProEffects.apply(edge, com.example.data.model.ProFilterType.SHARPEN, com.example.engine.ProEffectParams(400f, 3f, 0f))
        val clean = com.example.engine.ProEffects.apply(edge, com.example.data.model.ProFilterType.SHARPEN, com.example.engine.ProEffectParams(400f, 3f, 0f, halo = true))
        assertTrue("plain USM has a halo: ${maxRed(usm)}", maxRed(usm) > 200)
        assertTrue("limited: ${maxRed(clean)}", maxRed(clean) <= 172)
    }

    // --- Layer Style (fx) ------------------------------------------------------------------

    @Test
    fun `layer style draws stroke, drop shadow and inner glow on any layer and is saved`() {
        val w = 40; val h = 40
        fun square(): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            for (y in 10 until 30) for (x in 10 until 30) setPixel(x, y, Color.RED)
        }
        val bg = Layer(id = "bg", name = "bg", type = LayerType.IMAGE, bitmap = solid(w, h, Color.WHITE), contentWidth = 40f, contentHeight = 40f)
        val sq = Layer(id = "sq", name = "sq", type = LayerType.IMAGE, bitmap = square(), contentWidth = 40f, contentHeight = 40f)
        fun render() = runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, listOf(bg, sq), w, h, includeBackground = false) }
        // Outside stroke.
        sq.style = com.example.data.model.LayerStyle(strokeOn = true, strokeSize = 3f, strokeColor = Color.BLACK)
        var out = render()
        assertEquals(Color.BLACK, out.getPixel(8, 20))
        assertEquals(Color.RED, out.getPixel(20, 20))
        assertEquals(Color.WHITE, out.getPixel(4, 20))
        // Fill 0: the layer is hollow, the stroke stays.
        sq.fillOpacity = 0f
        out = render()
        assertEquals(Color.WHITE, out.getPixel(20, 20))
        assertEquals(Color.BLACK, out.getPixel(8, 20))
        sq.fillOpacity = 1f
        // Drop shadow, light from above: the shadow falls below the square only.
        sq.style = com.example.data.model.LayerStyle(shadowOn = true, shadowAngle = 90f, shadowDistance = 5f, shadowSize = 0f, shadowOpacity = 1f)
        out = render()
        assertEquals(Color.BLACK, out.getPixel(20, 33))
        assertEquals(Color.WHITE, out.getPixel(20, 7))
        assertEquals(Color.RED, out.getPixel(20, 20))
        // Inner glow (edge): the edges get lighter than the middle.
        sq.style = com.example.data.model.LayerStyle(innerGlowOn = true, innerGlowColor = Color.WHITE, innerGlowSize = 6f, innerGlowOpacity = 1f)
        out = render()
        assertTrue(Color.green(out.getPixel(10, 20)) > Color.green(out.getPixel(20, 20)) + 30)
        // Saved with the project.
        sq.style = com.example.data.model.LayerStyle(shadowOn = true, shadowAngle = 45f, strokeOn = true, strokeSize = 7f,
            strokePosition = com.example.data.model.StrokePosition.CENTER, glowOn = true, glowColor = Color.CYAN, innerGlowCenter = true)
        val repo = ProjectRepository(context)
        val proj = Project(id = "fx_proj", name = "FX", width = w, height = h)
        proj.layers.addAll(listOf(bg, sq))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        assertEquals(sq.style, runBlocking { repo.getProjectById("fx_proj") }!!.layers.first { it.id == "sq" }.style)
    }

    @Test
    fun `distance transform is exact`() {
        val w = 30; val h = 20
        val t = BooleanArray(w * h); t[5 * w + 7] = true; t[15 * w + 25] = true
        val d = com.example.engine.LayerStyles.distance(t, w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val e = minOf(kotlin.math.hypot((x - 7).toDouble(), (y - 5).toDouble()), kotlin.math.hypot((x - 25).toDouble(), (y - 15).toDouble()))
            assertEquals(e.toFloat(), d[y * w + x], 1e-3f)
        }
    }

    // --- Text effects -----------------------------------------------------------------------

    @Test
    fun `text effect switches persist and older projects turn effects on from their size`() {
        val repo = ProjectRepository(context)
        val proj = Project(id = "text_fx", name = "T", width = 40, height = 40)
        proj.layers.add(Layer(id = "t", name = "T", type = LayerType.TEXT, textConfig = TextLayerConfig(shadowRadiusDp = 5f, shadowEnabled = false, glowEnabled = true, outerGlowRadiusDp = 3f)))
        runBlocking { assertTrue(repo.saveProject(proj)) }
        var cfg = runBlocking { repo.getProjectById("text_fx") }!!.layers.single().textConfig
        assertFalse("a switched-off shadow stays off even with a size", cfg.shadowEnabled)
        assertTrue(cfg.glowEnabled)
        // Older file without the switches.
        val manifest = File(File(context.filesDir, "projects/text_fx"), "project.json")
        val json = JSONObject(manifest.readText())
        val tc = json.getJSONArray("layers").getJSONObject(0).getJSONObject("textConfig")
        tc.remove("shadowEnabled"); tc.remove("glowEnabled"); tc.remove("strokeEnabled")
        manifest.writeText(json.toString())
        cfg = runBlocking { repo.getProjectById("text_fx") }!!.layers.single().textConfig
        assertTrue(cfg.shadowEnabled)
        assertTrue(cfg.glowEnabled)
        assertFalse(cfg.strokeEnabled)
    }

    // --- Liquify ----------------------------------------------------------------------------

    @Test
    fun `liquify forward warp moves content and restore all brings it back`() {
        val src = solid(80, 80, Color.WHITE)
        for (y in 30..50) for (x in 30..50) src.setPixel(x, y, Color.BLACK)
        val e = LiquifyEngine(src)
        assertFalse(e.hasChanges)
        e.beginStroke()
        repeat(6) { e.dab(LiquifyTool.FORWARD_WARP, 40f + it * 2, 40f, 2f, 0f, LiquifyBrush(size = 40f, pressure = 100f, density = 50f)) }
        assertTrue(e.hasChanges)
        // Black content was pushed to the right.
        assertTrue(lum(e.output[40 * 80 + 53]) < lum(src.getPixel(53, 40)))
        val full = e.applyFull(Bitmap.createScaledBitmap(src, 160, 160, false))
        assertEquals(160, full.width)
        e.restoreAll()
        assertEquals(src.getPixel(53, 40), e.output[40 * 80 + 53])
        assertTrue(e.canUndo)
    }

    @Test
    fun `liquify bloat and pucker keep transparent pixels without dark fringes`() {
        val src = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        for (y in 10..30) for (x in 10..30) src.setPixel(x, y, Color.rgb(255, 0, 0))
        val e = LiquifyEngine(src)
        e.beginStroke()
        repeat(5) { e.dab(LiquifyTool.BLOAT, 20f, 20f, 0f, 0f, LiquifyBrush(size = 30f, pressure = 100f, rate = 100f)) }
        for (i in e.output.indices) {
            val c = e.output[i]
            if (Color.alpha(c) > 0) assertEquals("colour of a partly covered pixel", 255, Color.red(c))
        }
    }

    // --- Retouch ----------------------------------------------------------------------------

    private fun canvasOf(w: Int, h: Int, color: Int) = RetouchCanvas(w, h, IntArray(w * h) { color })

    @Test
    fun `dodge brightens burn darkens and neither builds up inside one stroke`() {
        val grey = Color.rgb(120, 120, 120)
        val c = canvasOf(60, 60, grey)
        c.beginStroke(RetouchTool.DODGE, RetouchBrush(hardness = 1f, strength = 0.5f))
        c.stroke(floatArrayOf(30f, 30f), 10f)
        val once = c.pix[30 * 60 + 30]
        assertTrue(lum(once) > lum(grey))
        c.stroke(floatArrayOf(40f, 30f, 20f, 30f), 10f)
        assertEquals("same stroke over the same spot: no build-up", once, c.pix[30 * 60 + 30])
        c.endStroke()
        val b = canvasOf(60, 60, grey)
        b.beginStroke(RetouchTool.BURN, RetouchBrush(hardness = 1f, strength = 0.5f))
        b.stroke(floatArrayOf(30f, 30f), 10f)
        assertTrue(lum(b.pix[30 * 60 + 30]) < lum(grey))
    }

    @Test
    fun `clone stamp copies from the source offset`() {
        val c = canvasOf(80, 40, Color.WHITE)
        for (y in 0 until 40) for (x in 0 until 20) c.pix[y * 80 + x] = Color.RED
        c.beginStroke(RetouchTool.CLONE, RetouchBrush(hardness = 1f, strength = 1f), cloneOffsetX = -50f, cloneOffsetY = 0f)
        c.stroke(floatArrayOf(60f, 20f), 6f)
        assertEquals(Color.RED, c.pix[20 * 80 + 60])
        assertEquals(Color.WHITE, c.pix[20 * 80 + 75])
    }

    @Test
    fun `blur softens an edge and smudge drags colour`() {
        val c = canvasOf(40, 40, Color.WHITE)
        for (y in 0 until 40) for (x in 0 until 20) c.pix[y * 40 + x] = Color.BLACK
        c.beginStroke(RetouchTool.BLUR, RetouchBrush(hardness = 1f, strength = 1f))
        c.stroke(floatArrayOf(20f, 20f), 12f)
        val v = lum(c.pix[20 * 40 + 20])
        assertTrue("edge pixel becomes grey: $v", v > 5 && v < 250)
        val s = canvasOf(60, 20, Color.WHITE)
        for (y in 0 until 20) for (x in 0 until 10) s.pix[y * 60 + x] = Color.BLUE
        s.beginStroke(RetouchTool.SMUDGE, RetouchBrush(hardness = 1f, strength = 0.9f))
        s.stroke(floatArrayOf(5f, 10f, 30f, 10f), 5f)
        assertTrue(Color.blue(s.pix[10 * 60 + 15]) > Color.red(s.pix[10 * 60 + 15]))
    }

    @Test
    fun `patch fills the selection from the source and matches the surrounding colour`() {
        // Gradient background with a dark blob to remove.
        val w = 100; val h = 60
        val c = RetouchCanvas(w, h, IntArray(w * h) { i -> val x = i % w; Color.rgb(100 + x, 120, 140) })
        for (y in 25..35) for (x in 20..30) c.pix[y * w + x] = Color.BLACK
        val mask = ByteArray(w * h)
        for (y in 22..38) for (x in 17..33) mask[y * w + x] = 255.toByte()
        val changed = c.patch(mask, w, 40, 0)
        assertNotNull(changed)
        val p = c.pix[30 * w + 25]
        // The blob is gone and the colour follows the local gradient (red ~125 there), not the source (~165).
        assertTrue("red ${Color.red(p)}", Color.red(p) in 110..140)
        assertEquals(120.0, Color.green(p).toDouble(), 6.0)
    }

    @Test
    fun `clone stamp transforms the source, builds with flow, blends and samples another image`() {
        val w = 100; val h = 60
        // Left half: a horizontal ramp (red rises to the right). Right half: grey.
        fun scene() = RetouchCanvas(w, h, IntArray(w * h) { i -> val x = i % w; if (x < 50) Color.rgb(50 + x * 4, 80, 80) else Color.rgb(128, 128, 128) })
        // Flipped horizontally: around the brush start (x 75) the copy runs the other way.
        val c = scene()
        // Brush position -> source: x' = 25 - (x - 75), y' = y.
        c.beginStroke(RetouchTool.CLONE, RetouchBrush(hardness = 1f, strength = 1f), cloneTransform = floatArrayOf(-1f, 0f, 100f, 0f, 1f, 0f))
        c.stroke(floatArrayOf(65f, 30f, 85f, 30f), 6f); c.endStroke()
        assertTrue("flipped: red falls to the right", Color.red(c.pix[30 * w + 70]) > Color.red(c.pix[30 * w + 80]) + 20)
        // Scaled 2x: one step at the brush is half a step at the source.
        val s2 = scene()
        s2.beginStroke(RetouchTool.CLONE, RetouchBrush(hardness = 1f, strength = 1f), cloneTransform = floatArrayOf(0.5f, 0f, -12.5f, 0f, 0.5f, 15f))
        s2.stroke(floatArrayOf(65f, 30f, 85f, 30f), 6f); s2.endStroke()
        val step = Color.red(s2.pix[30 * w + 76]) - Color.red(s2.pix[30 * w + 74])
        assertTrue("scaled: about 2 per px, got $step", step in 2..6)
        // Flow 20 %: one pass covers only part of the way.
        val f = scene()
        f.beginStroke(RetouchTool.CLONE, RetouchBrush(hardness = 1f, strength = 1f, clone = com.example.engine.CloneOptions(flow = 0.2f)), cloneOffsetX = -50f)
        f.stroke(floatArrayOf(75f, 30f, 75.5f, 30f), 6f); f.endStroke()
        val once = Color.red(f.pix[30 * w + 75])
        assertTrue("flow builds gradually: $once", once in 130..200 && once != 128)
        // Darken: the light source never brightens the grey.
        val d = RetouchCanvas(w, h, IntArray(w * h) { i -> if (i % w < 50) Color.WHITE else Color.rgb(128, 128, 128) })
        d.beginStroke(RetouchTool.CLONE, RetouchBrush(hardness = 1f, strength = 1f, clone = com.example.engine.CloneOptions(mode = com.example.engine.HealBlend.DARKEN)), cloneOffsetX = -50f)
        d.stroke(floatArrayOf(70f, 30f, 80f, 30f), 6f); d.endStroke()
        assertEquals(128, Color.red(d.pix[30 * w + 75]))
        // Sample another image (merged layers) into an empty layer.
        val ref = IntArray(w * h) { Color.rgb(10, 200, 30) }
        val e = RetouchCanvas(w, h, IntArray(w * h))
        e.beginStroke(RetouchTool.CLONE, RetouchBrush(hardness = 1f, strength = 1f), cloneOffsetX = -20f, cloneSource = ref)
        e.stroke(floatArrayOf(60f, 30f, 61f, 30f), 6f); e.endStroke()
        assertEquals(Color.rgb(10, 200, 30), e.pix[30 * w + 60])
        assertEquals(0, Color.alpha(e.pix[5 * w + 5]))
    }

    @Test
    fun `spot healing removes a spot with every type and keeps the grain with create texture`() {
        val w = 120; val h = 80
        val rnd = java.util.Random(7)
        fun scene() = RetouchCanvas(w, h, IntArray(w * h) { val n = rnd.nextInt(21) - 10; Color.rgb(170 + n, 140 + n, 120 + n) }).also { c ->
            for (y in 36..44) for (x in 56..64) c.pix[y * w + x] = Color.rgb(60, 30, 30)
        }
        for (type in com.example.engine.HealType.values()) {
            val c = scene()
            assertNotNull("$type", c.heal(floatArrayOf(60f, 40f, 60.5f, 40f), 9f, opts = com.example.engine.HealOptions(type = type)))
            val p = c.pix[40 * w + 60]
            assertTrue("$type removed the spot: ${Integer.toHexString(p)}", Color.red(p) > 130)
        }
        // Create Texture keeps grain (not a flat fill).
        val c = scene()
        c.heal(floatArrayOf(60f, 40f, 60.5f, 40f), 9f, opts = com.example.engine.HealOptions(type = com.example.engine.HealType.CREATE_TEXTURE))
        val vals = (56..64).map { Color.red(c.pix[40 * w + it]) }
        assertTrue("grain kept: $vals", vals.max() - vals.min() >= 4)
    }

    @Test
    fun `spot healing blend modes and long strokes`() {
        val w = 160; val h = 60
        val grey = Color.rgb(150, 150, 150)
        // Darken never makes a pixel lighter than it was.
        val c = RetouchCanvas(w, h, IntArray(w * h) { grey })
        for (y in 25..35) for (x in 75..85) c.pix[y * w + x] = Color.rgb(90, 90, 90)
        c.heal(floatArrayOf(80f, 30f, 80.5f, 30f), 8f, opts = com.example.engine.HealOptions(type = com.example.engine.HealType.PROXIMITY, mode = com.example.engine.HealBlend.DARKEN))
        assertTrue(Color.red(c.pix[30 * w + 80]) <= 90)
        val l = RetouchCanvas(w, h, IntArray(w * h) { grey })
        for (y in 25..35) for (x in 75..85) l.pix[y * w + x] = Color.rgb(90, 90, 90)
        l.heal(floatArrayOf(80f, 30f, 80.5f, 30f), 8f, opts = com.example.engine.HealOptions(type = com.example.engine.HealType.PROXIMITY, mode = com.example.engine.HealBlend.LIGHTEN))
        assertTrue(Color.red(l.pix[30 * w + 80]) > 130)
        // A long dark line across a background that changes from left to right.
        val bg = { x: Int -> Color.rgb(60 + x, 120, 200 - x) }
        val s = RetouchCanvas(w, h, IntArray(w * h) { i -> bg(i % w) })
        for (x in 10..150) for (y in 29..31) s.pix[y * w + x] = Color.BLACK
        assertNotNull(s.heal(floatArrayOf(10f, 30f, 80f, 30f, 150f, 30f), 4f, opts = com.example.engine.HealOptions(type = com.example.engine.HealType.PROXIMITY)))
        listOf(30, 80, 130).forEach { x ->
            val p = s.pix[30 * w + x]; val want = bg(x)
            assertTrue("x=$x ${Integer.toHexString(p)} want ${Integer.toHexString(want)}",
                kotlin.math.abs(Color.red(p) - Color.red(want)) < 20 && kotlin.math.abs(Color.blue(p) - Color.blue(want)) < 20)
        }
    }

    @Test
    fun `large patch matches the gradient in its middle too`() {
        // A big selection: the colour correction must reach its centre (no flat average there).
        val w = 600; val h = 300
        // Curved gradient: the edge differences vary along the selection.
        val c = RetouchCanvas(w, h, IntArray(w * h) { i -> val x = i % w; Color.rgb(40 + 200 * x * x / (w * w), 100, 100) })
        val mask = ByteArray(w * h)
        for (y in 20..280) for (x in 40..300) mask[y * w + x] = 255.toByte()
        for (y in 100..200) for (x in 120..220) c.pix[y * w + x] = Color.BLACK
        assertNotNull(c.patch(mask, w, 260, 0))
        // Expected red at x along the gradient.
        listOf(60, 170, 280).forEach { x ->
            val want = 40 + 200 * x * x / (w * w)
            val got = Color.red(c.pix[150 * w + x])
            assertTrue("x=$x red $got, want ~$want", kotlin.math.abs(got - want) <= 12)
        }
    }

    @Test
    fun `patch destination copies the selection and transparent keeps the tones`() {
        val w = 120; val h = 60
        val grey = Color.rgb(120, 120, 120)
        // Stripes in the selected area (x 10..30) on flat grey.
        val c = RetouchCanvas(w, h, IntArray(w * h) { grey })
        for (y in 10..50) for (x in 10..30) c.pix[y * w + x] = if (x % 4 < 2) Color.rgb(200, 200, 200) else Color.rgb(40, 40, 40)
        val mask = ByteArray(w * h)
        for (y in 10..50) for (x in 10..30) mask[y * w + x] = 255.toByte()
        assertNotNull(c.patch(mask, w, 60, 0, opts = com.example.engine.PatchOptions(destination = true)))
        fun spread(x0: Int) = (x0..x0 + 8).map { Color.red(c.pix[30 * w + it]) }.let { it.max() - it.min() }
        assertTrue("stripes copied to the destination: ${spread(74)}", spread(74) > 60)
        assertTrue("source kept: ${spread(14)}", spread(14) > 60)
        // Transparent: dark destination keeps its darkness, gets the texture.
        val d = RetouchCanvas(w, h, IntArray(w * h) { i -> if (i % w < 60) Color.rgb(40, 40, 40) else Color.rgb(200, 200, 200) })
        for (y in 0 until h) for (x in 60 until w) d.pix[y * w + x] = if (x % 4 < 2) Color.rgb(230, 230, 230) else Color.rgb(170, 170, 170)
        val m2 = ByteArray(w * h)
        for (y in 15..45) for (x in 15..45) m2[y * w + x] = 255.toByte()
        assertNotNull(d.patch(m2, w, 60, 0, opts = com.example.engine.PatchOptions(transparent = true)))
        val mid = (26..34).map { Color.red(d.pix[30 * w + it]) }
        assertTrue("tone kept dark: ${mid.average()}", mid.average() < 90)
        assertTrue("texture added: $mid", mid.max() - mid.min() > 15)
    }

    @Test
    fun `patch samples all layers into an empty layer and warns at the edge`() {
        val w = 80; val h = 40
        val ref = IntArray(w * h) { i -> Color.rgb(50 + (i % w), 90, 130) }
        val empty = IntArray(w * h)
        val c = RetouchCanvas(w, h, empty)
        val mask = ByteArray(w * h)
        for (y in 10..30) for (x in 10..25) mask[y * w + x] = 255.toByte()
        assertNotNull(c.patch(mask, w, 30, 0, ref = ref))
        val p = empty[20 * w + 18]
        assertEquals(255, Color.alpha(p))
        assertEquals(90.0, Color.green(p).toDouble(), 6.0)
        assertEquals(0, Color.alpha(empty[2 * w + 2]))
        assertTrue(!c.lastPatchClipped)
        c.patch(mask, w, 70, 0, ref = ref)
        assertTrue("source past the right edge", c.lastPatchClipped)
    }

    @Test
    fun `content aware patch removes the blob`() {
        val w = 120; val h = 80
        val c = RetouchCanvas(w, h, IntArray(w * h) { i -> val x = i % w; val y = i / w; if ((x / 6 + y / 6) % 2 == 0) Color.rgb(150, 160, 170) else Color.rgb(130, 140, 150) })
        for (y in 30..45) for (x in 20..35) c.pix[y * w + x] = Color.RED
        val mask = ByteArray(w * h)
        for (y in 26..49) for (x in 16..39) mask[y * w + x] = 255.toByte()
        assertNotNull(c.patch(mask, w, 60, 0, opts = com.example.engine.PatchOptions(contentAware = true)))
        val p = c.pix[38 * w + 28]
        assertTrue("red gone: ${Integer.toHexString(p)}", Color.red(p) < 200 && Color.green(p) > 100)
    }

    // --- Fill (paint bucket) ------------------------------------------------------------------

    @Test
    fun `fill paints the connected area only and respects tolerance and selection`() {
        val w = 40; val h = 20
        // Left half white, a black wall at x = 20, right half white.
        val px = IntArray(w * h) { i -> if (i % w == 20) Color.BLACK else Color.WHITE }
        val c = com.example.engine.RetouchCanvas(w, h, px)
        val red = Color.RED
        assertNotNull(c.fill(5, 5, red, 1f, 32, contiguous = true, antiAlias = false))
        assertEquals(red, px[5 * w + 0]); assertEquals(red, px[19 * w + 19])
        assertEquals(Color.BLACK, px[3 * w + 20]); assertEquals(Color.WHITE, px[3 * w + 30])
        // Not contiguous: every white pixel.
        val px2 = IntArray(w * h) { i -> if (i % w == 20) Color.BLACK else Color.WHITE }
        com.example.engine.RetouchCanvas(w, h, px2).fill(5, 5, red, 1f, 32, contiguous = false, antiAlias = false)
        assertEquals(red, px2[3 * w + 30])
        // Selection: only selected pixels change, a tap outside it fills nothing.
        val px3 = IntArray(w * h) { Color.WHITE }
        val mask = ByteArray(w * h) { i -> if (i % w < 10) 255.toByte() else 0 }
        val c3 = com.example.engine.RetouchCanvas(w, h, px3)
        assertNull(c3.fill(30, 5, red, 1f, 32, true, false, mask, w))
        assertNotNull(c3.fill(2, 5, red, 1f, 32, true, false, mask, w))
        assertEquals(red, px3[5 * w + 9]); assertEquals(Color.WHITE, px3[5 * w + 10])
        // Half opacity over transparent pixels gives the colour at half alpha.
        val px4 = IntArray(w * h)
        com.example.engine.RetouchCanvas(w, h, px4).fill(1, 1, Color.BLUE, 0.5f, 0, true, false)
        assertTrue(kotlin.math.abs((px4[0] ushr 24) - 128) <= 1)
        assertEquals(255, px4[0] and 255)
    }

    @Test
    fun `brushes and healing stay inside the selection`() {
        val grey = Color.rgb(120, 120, 120)
        // Left half selected.
        val sel = ByteArray(60 * 60) { i -> if (i % 60 < 30) 255.toByte() else 0 }
        for (tool in listOf(RetouchTool.DODGE, RetouchTool.BURN, RetouchTool.BRUSH, RetouchTool.ERASER)) {
            val c = canvasOf(60, 60, grey)
            c.beginStroke(tool, RetouchBrush(hardness = 1f, strength = 1f, fillColor = Color.RED), selection = sel, selectionStride = 60)
            c.stroke(floatArrayOf(10f, 30f, 50f, 30f), 12f)
            c.endStroke()
            assertNotEquals("$tool inside", grey, c.pix[30 * 60 + 15])
            assertEquals("$tool outside", grey, c.pix[30 * 60 + 45])
        }
        // A stroke after the selected one paints everywhere again.
        val c = canvasOf(60, 60, grey)
        c.beginStroke(RetouchTool.BRUSH, RetouchBrush(hardness = 1f, fillColor = Color.RED), selection = sel, selectionStride = 60)
        c.stroke(floatArrayOf(45f, 30f), 6f); c.endStroke()
        assertEquals(grey, c.pix[30 * 60 + 45])
        c.beginStroke(RetouchTool.BRUSH, RetouchBrush(hardness = 1f, fillColor = Color.RED))
        c.stroke(floatArrayOf(45f, 30f), 6f); c.endStroke()
        assertNotEquals(grey, c.pix[30 * 60 + 45])
        // Healing entirely outside the selection does nothing.
        val h = canvasOf(60, 60, grey)
        h.pix[30 * 60 + 45] = Color.BLACK
        assertNull(h.heal(floatArrayOf(45f, 30f), 4f, sel, 60))
        assertEquals(Color.BLACK, h.pix[30 * 60 + 45])
    }

    @Test
    fun `selection delete fill and stroke`() {
        val w = 40; val h = 30
        val sel = ByteArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 10..29 && y in 8..21) 255.toByte() else 0 }
        val px = IntArray(w * h) { Color.WHITE }
        com.example.engine.SelectionOps.erase(px, w, h, sel, w)
        assertEquals(0, px[15 * w + 15] ushr 24); assertEquals(Color.WHITE, px[0])
        val f = IntArray(w * h) { Color.WHITE }
        com.example.engine.SelectionOps.fill(f, w, h, sel, w, Color.RED, 1f)
        assertEquals(Color.RED, f[15 * w + 15]); assertEquals(Color.WHITE, f[15 * w + 5])
        // A 3 px stroke inside the edge: the border rows are covered, the middle and outside not.
        val st = IntArray(w * h) { Color.WHITE }
        com.example.engine.SelectionOps.stroke(st, w, h, sel, w, Color.BLUE, 3f, com.example.engine.StrokePosition.INSIDE, 1f)
        assertEquals(Color.BLUE, st[15 * w + 10]); assertEquals(Color.BLUE, st[15 * w + 12])
        assertEquals(Color.WHITE, st[15 * w + 13]); assertEquals(Color.WHITE, st[15 * w + 9]); assertEquals(Color.WHITE, st[15 * w + 20])
        val out = IntArray(w * h) { Color.WHITE }
        com.example.engine.SelectionOps.stroke(out, w, h, sel, w, Color.BLUE, 3f, com.example.engine.StrokePosition.OUTSIDE, 1f)
        assertEquals(Color.BLUE, out[15 * w + 7]); assertEquals(Color.BLUE, out[15 * w + 9]); assertEquals(Color.WHITE, out[15 * w + 10])
    }

    @Test
    fun `liquify does not move what is outside the selection`() {
        val src = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        for (y in 0 until 80) for (x in 0 until 80) src.setPixel(x, y, if ((x / 4 + y / 4) % 2 == 0) Color.BLACK else Color.WHITE)
        val e = LiquifyEngine(src)
        // Only the left half is selected.
        e.freezeOutside(ByteArray(80 * 80) { i -> if (i % 80 < 40) 255.toByte() else 0 }, 80)
        e.beginStroke()
        repeat(6) { e.dab(LiquifyTool.FORWARD_WARP, 30f + it * 3, 40f, 3f, 0f, LiquifyBrush(size = 60f, pressure = 100f, density = 50f)) }
        assertTrue(e.hasChanges)
        for (y in 0 until 80) for (x in 42 until 80) assertEquals("($x,$y)", src.getPixel(x, y), e.output[y * 80 + x])
    }

    @Test
    fun `a new fill on the previous fill replaces it`() {
        val w = 40; val h = 20
        val px = IntArray(w * h) { i -> if (i % w == 20) Color.BLACK else Color.WHITE }
        val c = com.example.engine.RetouchCanvas(w, h, px)
        // A pattern of red stripes with transparent gaps.
        val stripes: (Int, Int) -> Int = { x, _ -> if (x % 4 < 2) Color.RED else 0 }
        assertNotNull(c.fill(5, 5, stripes, 1f, 32, true, false))
        assertEquals(Color.WHITE, px[5 * w + 2])
        // Clicking a red stripe with another pattern: the whole first fill is replaced.
        val blueDots: (Int, Int) -> Int = { x, y -> if ((x + y) % 2 == 0) Color.BLUE else 0 }
        assertNotNull(c.fill(1, 5, blueDots, 1f, 32, true, false))
        for (y in 0 until h) for (x in 0 until 20) {
            val expect = if ((x + y) % 2 == 0) Color.BLUE else Color.WHITE
            assertEquals("($x,$y)", expect, px[y * w + x])
        }
        assertEquals(Color.BLACK, px[5 * w + 20]); assertEquals(Color.WHITE, px[5 * w + 30])
        // A solid colour then replaces the pattern everywhere.
        assertNotNull(c.fill(3, 3, Color.GREEN, 1f, 0, true, false))
        assertTrue((0 until 20).all { px[7 * w + it] == Color.GREEN })
        // Once something else changes the area, a fill works on the pixels as they are.
        px[2 * w + 2] = Color.YELLOW
        assertNotNull(c.fill(10, 10, Color.CYAN, 1f, 0, true, false))
        assertEquals(Color.YELLOW, px[2 * w + 2]); assertEquals(Color.CYAN, px[10 * w + 10])
    }

    @Test
    fun `cropped layers are decoded at the layer size not the canvas size`() {
        val layer = Layer(id = "p", name = "Photo", type = LayerType.IMAGE, contentWidth = 1440f, contentHeight = 3200f)
        assertEquals(3200, com.example.engine.LayerRenderer.sourcePixelsNeeded(layer, 1f))
        assertEquals(1600, com.example.engine.LayerRenderer.sourcePixelsNeeded(layer, 0.5f))
        layer.scaleX = 3f; layer.scaleY = 3f
        assertEquals(4096, com.example.engine.LayerRenderer.sourcePixelsNeeded(layer, 1f))
    }

    // --- Brush, eraser, gradient and pattern fills -----------------------------------------

    @Test
    fun `brush opacity caps a stroke and the eraser clears`() {
        val w = 60; val h = 40
        val px = IntArray(w * h) { Color.WHITE }
        val c = com.example.engine.RetouchCanvas(w, h, px)
        c.beginStroke(com.example.engine.RetouchTool.BRUSH, com.example.engine.RetouchBrush(hardness = 1f, fillColor = Color.BLUE, brushOpacity = 0.5f, brushSmoothing = 0f))
        c.stroke(floatArrayOf(10f, 20f, 50f, 20f, 10f, 20f), 5f); c.endStroke()
        val mid = px[20 * w + 30]
        assertEquals(255, mid and 255)
        assertTrue(((mid shr 16) and 255) in 120..135)
        assertEquals(Color.WHITE, px[2 * w + 2])
        c.beginStroke(com.example.engine.RetouchTool.ERASER, com.example.engine.RetouchBrush(hardness = 1f, brushSmoothing = 0f))
        c.stroke(floatArrayOf(30f, 5f, 30f, 35f), 3f); c.endStroke()
        assertEquals(0, px[20 * w + 30] ushr 24)
    }

    @Test
    fun `gradient and pattern fills`() {
        val w = 60; val h = 40
        val b = com.example.engine.RetouchBrush(fillColor = Color.RED, fillColor2 = Color.BLUE)
        val g = IntArray(w * h) { Color.WHITE }
        com.example.engine.RetouchCanvas(w, h, g).fill(5, 5, { x, y -> com.example.engine.RetouchCanvas.gradientAt(b, 0f, 0f, w.toFloat(), 0f, x, y) }, 1f, 10, true, false)
        assertTrue(Color.red(g[10 * w + 1]) > 240 && Color.blue(g[10 * w + 58]) > 230)
        val gt = IntArray(w * h) { Color.GREEN }
        val bt = b.copy(gradientToTransparent = true)
        com.example.engine.RetouchCanvas(w, h, gt).fill(5, 5, { x, y -> com.example.engine.RetouchCanvas.gradientAt(bt, 0f, 0f, w.toFloat(), 0f, x, y) }, 1f, 10, true, false)
        assertEquals(255, gt[10 * w + 59] ushr 24)
        assertTrue(Color.green(gt[10 * w + 59]) > 230)
        for (p in com.example.engine.FillPattern.values()) {
            val vals = HashSet<Int>()
            for (y in 0 until 200 step 3) for (x in 0 until 200 step 3) vals.add(com.example.engine.RetouchCanvas.patternAt(b.copy(pattern = p), 200, x, y))
            assertTrue("$p", vals.size >= 2)
        }
    }

    @Test
    fun `skin retouch removes a blemish and keeps clean skin`() {
        val w = 400; val h = 400
        val skinColor = Color.rgb(210, 160, 140)
        val g = face()
        val fix = com.example.engine.FaceSkin.fixer(listOf(g to com.example.engine.FaceAdjust(blemishes = 100f)))!!
        // Geometry of face() is in a 200 px image: scale 2 for this 400 px one.
        val px2 = IntArray(w * h) { skinColor }
        for (y in 206..214) for (x in 146..154) px2[y * w + x] = Color.rgb(122, 74, 64)
        fix(px2, w, h, 2f)
        assertTrue(lum(px2[210 * w + 150]) > lum(Color.rgb(122, 74, 64)) + 40)
        assertTrue(kotlin.math.abs(lum(px2[260 * w + 150]) - lum(skinColor)) < 6)
        assertNull(com.example.engine.FaceSkin.fixer(listOf(g to com.example.engine.FaceAdjust())))
        // Liquify carries the skin fix to the full-resolution result.
        val src = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(skinColor) }
        for (y in 103..107) for (x in 73..77) src.setPixel(x, y, Color.rgb(122, 74, 64))
        val e = LiquifyEngine(src)
        e.setSkinFix(fix)
        assertTrue(e.hasChanges)
        assertTrue(lum(e.output[105 * 200 + 75]) > lum(Color.rgb(122, 74, 64)) + 30)
    }

    // --- Refine Edge Brush and AI assist -----------------------------------------------------

    @Test
    fun `refine edge brush mattes painted areas far from the selection edge`() {
        val w = 80; val h = 40
        val red = Color.rgb(220, 30, 30); val blue = Color.rgb(30, 30, 220); val mixed = Color.rgb(125, 30, 125)
        val img = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) img.setPixel(x, y, when { x < 30 -> red; x in 50..53 -> mixed; else -> blue })
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        android.graphics.Canvas(mask).drawRect(0f, 0f, 30f, h.toFloat(), android.graphics.Paint().apply { color = Color.BLACK })
        val cfg = com.example.engine.RefineEdgeConfig(radiusPx = 3, smartRadius = false)
        val plain = com.example.engine.RefineEdgeEngine.refineEdges(img, mask, cfg).refinedMask
        assertTrue(Color.alpha(plain.getPixel(51, 20)) < 20)
        val area = ByteArray(w * h) { i -> if (i % w in 44..60) 255.toByte() else 0 }
        val brushed = com.example.engine.RefineEdgeEngine.refineEdges(img, mask, cfg, area).refinedMask
        val a = Color.alpha(brushed.getPixel(51, 20))
        assertTrue("strand alpha $a", a in 60..200)
        assertTrue(Color.alpha(brushed.getPixel(58, 20)) < 40)
        // Where colours cannot separate (same colour both sides), the AI confidence decides.
        val flat = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(red) }
        val ai = ByteArray(w * h) { i -> if (i % w < 45) 255.toByte() else 0 }
        val withAi = com.example.engine.RefineEdgeEngine.refineEdges(flat, mask, cfg, area, ai).refinedMask
        assertTrue(Color.alpha(withAi.getPixel(52, 20)) < 40)
    }

    @Test
    fun `refine brush on a large image keeps far strands like the preview`() {
        // Strand 300 px from the subject: beyond the full-resolution sample search, within reach
        // at preview scale. Without the preview-scale reference it was lost (alpha 0) on apply.
        val w = 3000; val h = 120
        val red = Color.rgb(220, 30, 30); val blue = Color.rgb(30, 30, 220); val mixed = Color.rgb(125, 30, 125)
        val img = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w) { x -> when { x < 1000 -> red; x in 1296..1311 -> mixed; else -> blue } }
        for (y in 0 until h) img.setPixels(row, 0, w, 0, y, w, 1)
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        android.graphics.Canvas(mask).drawRect(0f, 0f, 1000f, h.toFloat(), android.graphics.Paint().apply { color = Color.BLACK })
        val cfg = com.example.engine.RefineEdgeConfig(radiusPx = 3, smartRadius = false)
        val area = ByteArray(w * h) { i -> if (i % w in 990..1500) 255.toByte() else 0 }
        val res = com.example.engine.RefineEdgeEngine.refineEdges(img, mask, cfg, area).refinedMask
        val a = Color.alpha(res.getPixel(1303, 60))
        assertTrue("far strand alpha $a", a in 50..220)
        assertTrue(Color.alpha(res.getPixel(1450, 60)) < 50)
        assertTrue(Color.alpha(res.getPixel(500, 60)) > 240)
    }

    @Test
    fun `spot healing removes a spot and keeps the skin texture`() {
        val w = 300; val h = 300
        val rnd = java.util.Random(5)
        val px = IntArray(w * h) { val v = rnd.nextInt(17) - 8; Color.rgb(210 + v, 160 + v, 140 + v) }
        val orig = px.copyOf()
        for (y in 140..152) for (x in 140..152) if ((x - 146) * (x - 146) + (y - 146) * (y - 146) <= 36) px[y * w + x] = Color.rgb(120, 60, 55)
        val c = com.example.engine.RetouchCanvas(w, h, px)
        assertNotNull(c.heal(floatArrayOf(146f, 146f, 147f, 146f), 9f))
        assertTrue(lum(px[146 * w + 146]) > 160)
        fun std(a: IntArray, x0: Int, y0: Int, x1: Int, y1: Int): Double {
            var s = 0.0; var q = 0.0; var n = 0
            for (y in y0..y1) for (x in x0..x1) { val l = lum(a[y * w + x]); s += l; q += l * l; n++ }
            val m = s / n; return kotlin.math.sqrt(q / n - m * m)
        }
        assertTrue("texture kept", std(px, 143, 143, 149, 149) > 0.5 * std(orig, 50, 50, 56, 56))
        assertEquals(orig[20 * w + 20], px[20 * w + 20])
    }

    @Test
    fun `clipping groups find their base and count`() {
        fun l(id: String, clipped: Boolean) = Layer(id = id, name = id, type = LayerType.IMAGE, isClipped = clipped)
        // Bottom to top: photo, curves (clipped), text (clipped), sticker.
        val layers = listOf(l("photo", false), l("curves", true), l("text", true), l("sticker", false))
        assertEquals(0, com.example.ui.components.clipBaseIndex(layers, 1))
        assertEquals(0, com.example.ui.components.clipBaseIndex(layers, 2))
        assertNull(com.example.ui.components.clipBaseIndex(layers, 3))
        assertEquals(2, com.example.ui.components.clippedCountAbove(layers, 0))
        assertEquals(0, com.example.ui.components.clippedCountAbove(layers, 3))
        assertEquals(0, com.example.ui.components.clippedCountAbove(layers, 1))
    }

    // --- Colour decontamination --------------------------------------------------------------

    @Test
    fun `decontamination restores strand colours and cleans the tinted rim`() {
        val w = 120; val h = 60
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val alpha = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val a = when { x < 50 -> 1f; x >= 60 -> 0f; else -> 1f - (x - 49) / 11f }
            alpha[y * w + x] = (a * 255).toInt().coerceIn(0, 255).toByte()
            val fr = 200 + (y % 5) * 6
            var r = (a * fr + (1 - a) * 30).toInt(); val g = (a * 40 + (1 - a) * 60).toInt(); var b = (a * 30 + (1 - a) * 220).toInt()
            if (x in 46..49) { r -= 40; b += 60 }
            bmp.setPixel(x, y, Color.argb(255, r, g, b.coerceAtMost(255)))
        }
        val out = com.example.engine.ColorDecontaminator.decontaminate(bmp, alpha, 1f)!!
        assertTrue(Color.red(out.getPixel(58, 30)) > 150 && Color.blue(out.getPixel(58, 30)) < 90)
        assertTrue(Color.red(out.getPixel(52, 30)) > 170 && Color.blue(out.getPixel(52, 30)) < 80)
        assertTrue(Color.blue(out.getPixel(49, 30)) < Color.blue(bmp.getPixel(49, 30)) - 15)
        assertEquals(bmp.getPixel(10, 30), out.getPixel(10, 30))
        assertEquals(bmp.getPixel(100, 30), out.getPixel(100, 30))
        assertTrue((25..34).map { Color.red(out.getPixel(53, it)) }.toSet().size > 1)
        // Amount 0 or no soft pixels: nothing to do.
        assertNull(com.example.engine.ColorDecontaminator.decontaminate(bmp, alpha, 0f))
        assertNull(com.example.engine.ColorDecontaminator.decontaminate(bmp, ByteArray(w * h) { 255.toByte() }, 1f))
    }

    // --- Frequency separation ---------------------------------------------------------------

    @Test
    fun `low plus high in linear light rebuilds the image`() {
        val rnd = java.util.Random(3)
        val img = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        for (y in 0 until 32) for (x in 0 until 48) img.setPixel(x, y, Color.rgb(60 + x * 3 + rnd.nextInt(30), 90 + rnd.nextInt(60), 200 - y * 2))
        val (low, high) = com.example.engine.FrequencySeparation.split(img, 3f)
        // Texture sits around mid grey; low is smoother than the image.
        val rebuilt = low.copy(Bitmap.Config.ARGB_8888, true)
        com.example.engine.FrequencySeparation.linearLight(rebuilt, high, 1f)
        for (y in 0 until 32) for (x in 0 until 48) {
            val a = img.getPixel(x, y); val b = rebuilt.getPixel(x, y)
            assertTrue("($x,$y)", kotlin.math.abs(Color.red(a) - Color.red(b)) <= 1 && kotlin.math.abs(Color.green(a) - Color.green(b)) <= 1 && kotlin.math.abs(Color.blue(a) - Color.blue(b)) <= 1)
        }
    }

    private fun fsImage(): Bitmap {
        val rnd = java.util.Random(5)
        val img = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
        for (y in 0 until 30) for (x in 0 until 40) {
            // A hard edge (for Surface / Median) plus noise.
            val base = if (x < 20) 70 else 190
            img.setPixel(x, y, Color.rgb(base + rnd.nextInt(30), 100 + rnd.nextInt(40), 220 - y * 3))
        }
        return img
    }

    private fun maxDiff(a: Bitmap, b: Bitmap): Int {
        var m = 0
        for (y in 0 until a.height) for (x in 0 until a.width) {
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            m = maxOf(m, kotlin.math.abs(Color.red(p) - Color.red(q)), kotlin.math.abs(Color.green(p) - Color.green(q)), kotlin.math.abs(Color.blue(p) - Color.blue(q)))
        }
        return m
    }

    @Test
    fun `every low pass method rebuilds the image exactly`() {
        val img = fsImage()
        for (m in com.example.engine.LowPassMethod.values()) {
            val (low, high) = com.example.engine.FrequencySeparation.split(img, 3f, m, 20f)
            val rebuilt = low.copy(Bitmap.Config.ARGB_8888, true)
            com.example.engine.FrequencySeparation.linearLight(rebuilt, high, 1f)
            assertTrue("$m: ${maxDiff(img, rebuilt)}", maxDiff(img, rebuilt) <= 1)
        }
        // Median and Surface keep the hard edge in Low far better than Gaussian.
        fun edgeStep(m: com.example.engine.LowPassMethod): Int {
            val low = com.example.engine.FrequencySeparation.lowPass(img, 3f, m, 20f)
            return Color.red(low.getPixel(21, 15)) - Color.red(low.getPixel(18, 15))
        }
        assertTrue(edgeStep(com.example.engine.LowPassMethod.MEDIAN) > edgeStep(com.example.engine.LowPassMethod.GAUSSIAN))
    }

    @Test
    fun `three band separation rebuilds the image`() {
        val img = fsImage()
        val (low, mid, high) = com.example.engine.FrequencySeparation.split3(img, 5f, 1.2f, com.example.engine.LowPassMethod.GAUSSIAN, 20f)
        val rebuilt = low.copy(Bitmap.Config.ARGB_8888, true)
        com.example.engine.FrequencySeparation.linearLight(rebuilt, mid, 1f)
        com.example.engine.FrequencySeparation.linearLight(rebuilt, high, 1f)
        assertTrue("diff ${maxDiff(img, rebuilt)}", maxDiff(img, rebuilt) <= 2)
        // Mid carries detail: not flat grey.
        val greys = (0 until 40).map { Color.red(mid.getPixel(it, 15)) }.toSet()
        assertTrue(greys.size > 3)
    }

    @Test
    fun `renderer composes a clipped linear light layer like the original`() {
        val img = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
        for (y in 0 until 30) for (x in 0 until 40) img.setPixel(x, y, Color.rgb((x * 6) % 256, (y * 8) % 256, ((x + y) * 5) % 256))
        val (low, high) = com.example.engine.FrequencySeparation.split(img, 2f)
        val layers = listOf(
            Layer(id = "low", name = "Low", type = LayerType.IMAGE, bitmap = low, contentWidth = 40f, contentHeight = 30f),
            Layer(id = "high", name = "High", type = LayerType.IMAGE, bitmap = high, contentWidth = 40f, contentHeight = 30f,
                isClipped = true, blendMode = com.example.data.model.BlendModeType.LINEAR_LIGHT)
        )
        val out = runBlocking { com.example.engine.LayerRenderer.renderCompositeCanvas(context, layers, 40, 30, includeBackground = false) }
        var maxDiff = 0
        for (y in 2 until 28) for (x in 2 until 38) {
            val a = img.getPixel(x, y); val b = out.getPixel(x, y)
            maxDiff = maxOf(maxDiff, kotlin.math.abs(Color.red(a) - Color.red(b)), kotlin.math.abs(Color.green(a) - Color.green(b)), kotlin.math.abs(Color.blue(a) - Color.blue(b)))
        }
        assertTrue("max difference $maxDiff", maxDiff <= 3)
    }

    // --- Face-Aware Liquify ------------------------------------------------------------------

    private fun face(): com.example.engine.FaceGeometry {
        fun p(x: Float, y: Float) = android.graphics.PointF(x, y)
        return com.example.engine.FaceGeometry(
            box = android.graphics.RectF(60f, 40f, 140f, 150f), center = p(100f, 95f), width = 80f, height = 110f,
            ax = p(1f, 0f), ay = p(0f, 1f), eye1 = p(82f, 80f), eye2 = p(118f, 80f), eyeW = 16f, eyeH = 7f,
            noseBase = p(100f, 105f), noseW = 18f, noseLen = 25f, mouthLeft = p(88f, 122f), mouthRight = p(112f, 122f),
            mouthCenter = p(100f, 123f), mouthH = 9f, chin = p(100f, 148f), forehead = p(100f, 52f)
        )
    }

    @Test
    fun `face warps enlarge eyes and narrow the nose in the right direction`() {
        val g = face()
        assertNull(com.example.engine.FaceWarp.field(listOf(g to com.example.engine.FaceAdjust()), 200, 200))
        val (dx, _) = com.example.engine.FaceWarp.field(listOf(g to com.example.engine.FaceAdjust(eyeSize = 100f)), 200, 200)!!
        // Right of the right eye's centre the output samples closer to the centre (bigger eye).
        assertTrue(dx[80 * 200 + 124] < 0f)
        assertTrue(dx[80 * 200 + 112] > 0f)
        val (nx, _) = com.example.engine.FaceWarp.field(listOf(g to com.example.engine.FaceAdjust(noseWidth = -100f)), 200, 200)!!
        // Narrower nose: right of the nose samples further out.
        assertTrue(nx[102 * 200 + 108] > 0f)
        // Far from the face nothing moves.
        assertEquals(0f, nx[5 * 200 + 5], 0f)
    }

    @Test
    fun `unlinked eyes change one eye only and the jaw follows the real outline`() {
        val g0 = face()
        // Only the image-right eye is enlarged when the eyes are unlinked.
        val a = com.example.engine.FaceAdjust().unlinked().copy(eye2Size = 100f)
        val (dx, _) = com.example.engine.FaceWarp.field(listOf(g0 to a), 200, 200)!!
        assertTrue(dx[80 * 200 + 124] < 0f)
        assertEquals(0f, dx[80 * 200 + 76], 1e-4f)
        // Outline (an ellipse) known: face width moves the outline outwards on both sides.
        val oval = (0 until 36).map { i ->
            val t = i * 2 * Math.PI / 36
            android.graphics.PointF((100 + 40 * kotlin.math.cos(t)).toFloat(), (95 + 55 * kotlin.math.sin(t)).toFloat())
        }
        val g = g0.copy(oval = oval)
        val (wx, _) = com.example.engine.FaceWarp.field(listOf(g to com.example.engine.FaceAdjust(faceWidth = 100f)), 200, 200)!!
        // Right edge at mouth level: samples further in (content moved out) -> negative dx.
        assertTrue(wx[120 * 200 + 140] < 0f)
        assertTrue(wx[120 * 200 + 60] > 0f)
        // Far from the face nothing moves.
        assertEquals(0f, wx[5 * 200 + 5], 0f)
        val (jx, _) = com.example.engine.FaceWarp.field(listOf(g to com.example.engine.FaceAdjust(jawline = -100f)), 200, 200)!!
        // Narrower jaw: below the mouth the right side samples further out (content moved in).
        assertTrue(jx[135 * 200 + 132] > 0f)
        // Above the eyes the jaw setting does nothing.
        assertEquals(0f, jx[55 * 200 + 140], 1e-3f)
    }

    @Test
    fun `eye brightness lifts the eyes only and liquify applies the face field`() {
        val g = face()
        val bright = com.example.engine.FaceWarp.eyeBrightener(listOf(g to com.example.engine.FaceAdjust(eyeBrightness = 100f)))!!
        val grey = Color.rgb(90, 90, 90)
        assertTrue(Color.red(bright(118f, 80f, grey)) > 90)
        assertEquals(grey, bright(100f, 140f, grey))
        val src = solid(200, 200, Color.WHITE)
        for (y in 76..84) for (x in 112..124) src.setPixel(x, y, Color.BLACK)
        val e = LiquifyEngine(src)
        val adj = listOf(g to com.example.engine.FaceAdjust(eyeSize = 100f))
        val f = com.example.engine.FaceWarp.field(adj, 200, 200)!!
        e.setFaceField(f.first, f.second, null)
        assertTrue(e.hasChanges)
        // The enlarged dark eye now reaches pixels that were white.
        assertTrue(lum(e.output[80 * 200 + 125]) < 250)
        assertTrue(lum(e.output[80 * 200 + 190]) > 254.0)
        assertEquals(400, e.applyFull(Bitmap.createScaledBitmap(src, 400, 400, false)).width)
    }

    // --- Stickers ---------------------------------------------------------------------------

    @Test
    fun `every vector sticker renders visible pixels with border and colour`() {
        StickerLibrary.all.filter { it.category != StickerCategory.EMOJI }.forEach { def ->
            val bmp = StickerLibrary.render(context, def, 160, com.example.engine.StickerStyle(color = Color.MAGENTA, outline = true, shadow = true))
            var opaque = 0
            for (y in 0 until bmp.height step 2) for (x in 0 until bmp.width step 2) if (Color.alpha(bmp.getPixel(x, y)) > 128) opaque++
            assertTrue("${def.id} drew nothing", opaque > 10)
        }
        assertTrue(StickerLibrary.byCategory(StickerCategory.EMOJI).size > 100)
    }
}
