package com.example.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Frames added around the exported picture. */
enum class ExportFrame { NONE, THIN_WHITE, WHITE, BLACK, POLAROID, ROUNDED, SHADOW }

/** Where a watermark goes. */
enum class WatermarkPosition { BOTTOM_RIGHT, BOTTOM_LEFT, TOP_RIGHT, TOP_LEFT, CENTER, TILED }

/**
 * Smooth gradients without banding: in flat-ish areas, colour steps of 1–2 levels (left by
 * 8-bit editing or a JPEG) are smoothed into the gradient they came from, in floating point.
 * The result is either dithered back to 8 bits or written as 16 bits.
 */
object Deband {

    /** RGBA (0..1, not premultiplied) of [px] with banding smoothed; [strength] 0..1. */
    fun smooth(px: IntArray, w: Int, h: Int, strength: Float = 1f, checkCancel: () -> Unit = {}): FloatArray {
        val n = w * h
        val r = max(3, (min(w, h) / 120f).roundToInt())
        val ch = Array(3) { c -> FloatArray(n) { ((px[it] shr (16 - 8 * c)) and 255).toFloat() } }
        val avg = Array(3) { c -> ch[c].copyOf().also { BackgroundOps.boxBlur(it, w, h, r); BackgroundOps.boxBlur(it, w, h, r) } }
        checkCancel()
        // Local contrast: where the image only differs from its blur by tiny steps, it is a band.
        val out = FloatArray(n * 4)
        val thr = 2.5f
        for (i in 0 until n) {
            var dev = 0f
            for (c in 0..2) dev = max(dev, abs(ch[c][i] - avg[c][i]))
            val t = (strength * (1f - ((dev - thr * 0.5f) / thr).coerceIn(0f, 1f)))
            for (c in 0..2) out[i * 4 + c] = ((ch[c][i] + (avg[c][i] - ch[c][i]) * t) / 255f).coerceIn(0f, 1f)
            out[i * 4 + 3] = (px[i] ushr 24) / 255f
        }
        return out
    }

    /** Floating point RGBA → 8-bit ARGB with triangular dither (no new bands). */
    fun dither(rgba: FloatArray, n: Int, seed: Long = 7): IntArray {
        val rnd = java.util.Random(seed)
        return IntArray(n) { i ->
            fun q(v: Float) = (v * 255f + 0.5f + (rnd.nextFloat() - rnd.nextFloat()) * 0.5f).toInt().coerceIn(0, 255)
            ((rgba[i * 4 + 3] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or (q(rgba[i * 4]) shl 16) or (q(rgba[i * 4 + 1]) shl 8) or q(rgba[i * 4 + 2])
        }
    }

    /** 16-bit (half float) bitmap of [rgba], gamma-encoded sRGB; null below Android 8. */
    fun toF16(rgba: FloatArray, w: Int, h: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGBA_F16, true, ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB))
        val buf = ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.nativeOrder())
        val sb = buf.asShortBuffer()
        for (i in 0 until w * h) {
            val a = rgba[i * 4 + 3]
            // Bitmaps keep premultiplied colour.
            sb.put(android.util.Half.toHalf(rgba[i * 4] * a)); sb.put(android.util.Half.toHalf(rgba[i * 4 + 1] * a))
            sb.put(android.util.Half.toHalf(rgba[i * 4 + 2] * a)); sb.put(android.util.Half.toHalf(a))
        }
        buf.rewind()
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    /** [rgba] from an 8-bit bitmap's pixels (no smoothing). */
    fun toFloat(px: IntArray): FloatArray = FloatArray(px.size * 4) { k ->
        val p = px[k / 4]
        when (k % 4) { 0 -> ((p shr 16) and 255) / 255f; 1 -> ((p shr 8) and 255) / 255f; 2 -> (p and 255) / 255f; else -> (p ushr 24) / 255f }
    }
}

object ExportDecor {

    /** Frame thickness in pixels for an image of [w]×[h] and [sizePct] (1..20 % of the short side). */
    fun frameWidth(w: Int, h: Int, frame: ExportFrame, sizePct: Float): Int = when (frame) {
        ExportFrame.NONE, ExportFrame.ROUNDED -> 0
        ExportFrame.THIN_WHITE -> max(1, (min(w, h) * 0.015f).roundToInt())
        else -> max(1, (min(w, h) * sizePct.coerceIn(1f, 20f) / 100f).roundToInt())
    }

    /** [src] with [frame] around it (a new bitmap, or [src] itself for none). */
    fun frame(src: Bitmap, frame: ExportFrame, sizePct: Float, color: Int? = null): Bitmap {
        if (frame == ExportFrame.NONE) return src
        val w = src.width; val h = src.height
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (frame == ExportFrame.ROUNDED) {
            val r = min(w, h) * sizePct.coerceIn(1f, 20f) / 100f
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) })
            c.drawBitmap(src, 0f, 0f, paint)
            return out
        }
        val b = frameWidth(w, h, frame, sizePct)
        val bottom = if (frame == ExportFrame.POLAROID) b * 4 else b
        val out = Bitmap.createBitmap(w + 2 * b, h + b + bottom, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val bg = color ?: when (frame) { ExportFrame.BLACK -> Color.BLACK; ExportFrame.SHADOW -> Color.rgb(242, 242, 242); else -> Color.WHITE }
        c.drawColor(bg)
        if (frame == ExportFrame.SHADOW) {
            val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE; setShadowLayer(b * 0.45f, 0f, b * 0.12f, Color.argb(110, 0, 0, 0)) }
            c.drawRect(b.toFloat(), b.toFloat(), (b + w).toFloat(), (b + h).toFloat(), sp)
        }
        c.drawBitmap(src, b.toFloat(), b.toFloat(), paint)
        return out
    }

    /** Draws the watermark [text] on [bmp] (in place). [sizePct]: text height as % of the short side. */
    fun watermark(bmp: Bitmap, text: String, pos: WatermarkPosition, sizePct: Float, opacity: Float, color: Int = Color.WHITE) {
        if (text.isBlank()) return
        val w = bmp.width; val h = bmp.height
        val c = Canvas(bmp)
        val size = max(8f, min(w, h) * sizePct.coerceIn(1f, 20f) / 100f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; alpha = (opacity.coerceIn(0f, 1f) * 255).roundToInt(); textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(size * 0.08f, 0f, size * 0.04f, Color.argb((opacity * 140).roundToInt().coerceIn(0, 255), 0, 0, 0))
        }
        val tw = p.measureText(text)
        val margin = size * 0.8f
        if (pos == WatermarkPosition.TILED) {
            c.save()
            c.rotate(-30f, w / 2f, h / 2f)
            val stepX = tw + size * 3f; val stepY = size * 4f
            val diag = (w + h).toFloat()
            var y = -diag / 2f
            var row = 0
            while (y < h + diag / 2f) {
                var x = -diag / 2f + (if (row % 2 == 1) stepX / 2f else 0f)
                while (x < w + diag / 2f) { c.drawText(text, x, y, p); x += stepX }
                y += stepY; row++
            }
            c.restore()
            return
        }
        val (x, y) = when (pos) {
            WatermarkPosition.BOTTOM_RIGHT -> (w - margin - tw) to (h - margin)
            WatermarkPosition.BOTTOM_LEFT -> margin to (h - margin)
            WatermarkPosition.TOP_RIGHT -> (w - margin - tw) to (margin + size)
            WatermarkPosition.TOP_LEFT -> margin to (margin + size)
            else -> ((w - tw) / 2f) to ((h + size * 0.7f) / 2f)
        }
        c.drawText(text, x, y, p)
    }

    /** [src] converted into Display P3 (drawn into a P3 bitmap: Android converts the colours). */
    fun toDisplayP3(src: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return src
        val out = Bitmap.createBitmap(src.width, src.height, src.config ?: Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
        Canvas(out).drawBitmap(src, 0f, 0f, null)
        return out
    }
}
