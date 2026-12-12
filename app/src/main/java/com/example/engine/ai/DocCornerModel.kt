package com.example.engine.ai

import android.content.Context
import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/**
 * Document corner network (DocCornerNet, MobileNetV2 α0.35, SimCC head; MIT licence, see
 * assets/models/doccorner_LICENSE.txt), bundled in the app (~1 MB, fp16 weights).
 * It looks at a 224×224 copy of the photo and returns the page's four corners and how sure it
 * is that there is a page. [com.example.engine.DocumentDetector] treats its answer as one more
 * candidate: scored like the others and refined on the full image.
 */
object DocCornerModel {
    private const val ASSET = "models/doccorner_mnv2_224.tflite"
    private const val SIZE = 224
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private var interpreter: org.tensorflow.lite.Interpreter? = null
    private var failed = false

    @Synchronized
    private fun get(context: Context): org.tensorflow.lite.Interpreter? {
        interpreter?.let { return it }
        if (failed) return null
        return try {
            val bytes = context.assets.open(ASSET).use { it.readBytes() }
            val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
            org.tensorflow.lite.Interpreter(
                buf,
                org.tensorflow.lite.Interpreter.Options().setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            ).also { interpreter = it }
        } catch (t: Throwable) {
            failed = true
            null
        }
    }

    /** ImageNet-normalised NHWC input of [src] stretched to 224×224. */
    internal fun input(src: Bitmap): ByteBuffer {
        val small = Bitmap.createScaledBitmap(src, SIZE, SIZE, true)
        val px = IntArray(SIZE * SIZE)
        small.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        if (small !== src) small.recycle()
        val buf = ByteBuffer.allocateDirect(4 * 3 * SIZE * SIZE).order(ByteOrder.nativeOrder())
        for (p in px) {
            buf.putFloat((((p shr 16) and 0xFF) / 255f - MEAN[0]) / STD[0])
            buf.putFloat((((p shr 8) and 0xFF) / 255f - MEAN[1]) / STD[1])
            buf.putFloat(((p and 0xFF) / 255f - MEAN[2]) / STD[2])
        }
        buf.rewind()
        return buf
    }

    /**
     * Corners TL, TR, BR, BL (x0, y0 … x3, y3 in [src] pixels) and the page probability, or null
     * when the model is unavailable or fails. Runs on the calling thread.
     */
    @Synchronized
    fun predict(context: Context, src: Bitmap): Pair<FloatArray, Float>? {
        val it = get(context) ?: return null
        return try {
            val outputs = HashMap<Int, Any>()
            var coordsIdx = -1; var scoreIdx = -1
            for (i in 0 until it.outputTensorCount) {
                val shape = it.getOutputTensor(i).shape()
                val n = shape.fold(1) { a, b -> a * b }
                if (n == 8) coordsIdx = i else if (n == 1) scoreIdx = i
                outputs[i] = ByteBuffer.allocateDirect(4 * n).order(ByteOrder.nativeOrder())
            }
            if (coordsIdx < 0) return null
            it.runForMultipleInputsOutputs(arrayOf<Any>(input(src)), outputs)
            val cb = (outputs[coordsIdx] as ByteBuffer).apply { rewind() }.asFloatBuffer()
            val c = FloatArray(8) { k -> cb.get(k) * if (k % 2 == 0) src.width else src.height }
            val prob = if (scoreIdx >= 0) {
                val logit = (outputs[scoreIdx] as ByteBuffer).apply { rewind() }.asFloatBuffer().get(0)
                (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat()
            } else 1f
            if (c.any { v -> !v.isFinite() }) null else c to prob
        } catch (t: Throwable) {
            null
        }
    }
}
