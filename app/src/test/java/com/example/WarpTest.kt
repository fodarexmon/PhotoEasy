package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.engine.ColorOps
import com.example.engine.WarpMesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WarpTest {

    @Test
    fun identityMeshKeepsThePicture() {
        val m = WarpMesh()
        assertTrue(m.isIdentity)
        val o = FloatArray(2)
        m.eval(0.3f, 0.8f, o)
        assertEquals(0.3f, o[0], 1e-4f); assertEquals(0.8f, o[1], 1e-4f)
        val src = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val r = WarpMesh.render(src, m)
        assertEquals(60, r.bitmap.width); assertEquals(40, r.bitmap.height)
        assertEquals(0f, r.left, 0.01f); assertEquals(0f, r.top, 0.01f)
        assertEquals(Color.RED, r.bitmap.getPixel(30, 20))
    }

    @Test
    fun presetsPassThroughTheirShape() {
        // Arc at full bend: the top middle rises by 0.45 of the height, the corners stay.
        val m = WarpMesh.preset(WarpMesh.Style.ARC, 1f)
        val o = FloatArray(2)
        m.eval(0.5f, 0f, o); assertEquals(-0.45f, o[1], 0.03f)
        m.eval(0f, 0f, o); assertEquals(0f, o[0], 1e-3f); assertEquals(0f, o[1], 1e-3f)
        m.eval(1f, 1f, o); assertEquals(1f, o[0], 1e-3f); assertEquals(1f, o[1], 1e-3f)
        // At the thirds the patch matches the shape exactly.
        m.eval(1f / 3f, 2f / 3f, o)
        val cx = 2f / 3f - 1f
        assertEquals(2f / 3f - 0.45f * (1f - cx * cx), o[1], 1e-3f)
        // Zero bend is the identity for every shape.
        WarpMesh.Style.values().forEach { s -> assertTrue("$s at 0", WarpMesh.preset(s, 0f).isIdentity) }
    }

    @Test
    fun arcGrowsTheLayerUpwardsAndMovesThePixels() {
        val src = Bitmap.createBitmap(90, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val r = WarpMesh.render(src, WarpMesh.preset(WarpMesh.Style.ARC, 1f))
        // The result reaches above the original top, by about 0.45 × 60 px.
        assertTrue("top ${r.top}", r.top < -20f)
        assertTrue(r.bitmap.height > 80)
        // The middle top is now filled above where the old top was; the top corners there are empty.
        val midTopY = (-r.top - 20f).toInt().coerceAtLeast(0)
        assertEquals(255, Color.alpha(r.bitmap.getPixel(45, midTopY)))
        assertEquals(0, Color.alpha(r.bitmap.getPixel(2, 2)))
    }

    @Test
    fun invertFlipsColoursAndKeepsAlpha() {
        val src = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(10, 200, 30)) }
        src.setPixel(0, 0, Color.TRANSPARENT)
        val out = ColorOps.inverted(src)
        val c = out.getPixel(2, 2)
        assertEquals(245, Color.red(c)); assertEquals(55, Color.green(c)); assertEquals(225, Color.blue(c))
        assertEquals(0, Color.alpha(out.getPixel(0, 0)))
        // Twice gives the original back.
        assertEquals(src.getPixel(3, 3), ColorOps.inverted(out).getPixel(3, 3))
    }

    @Test
    fun boundsFollowTheWarp() {
        val b = WarpMesh.preset(WarpMesh.Style.FLAG, 1f).bounds()
        assertTrue(b.top < -0.1f && b.bottom > 1.1f)
        assertTrue(abs(b.left) < 0.01f && abs(b.right - 1f) < 0.01f)
    }
}
