package com.example.ai_camera.ai.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.sqrt

/**
 * ImageNet-trained MobileNetV3 image similarity features, not a person-ReID identity guarantee.
 * The caller combines appearance with class, motion and ambiguity rejection.
 * Call on the detector worker; this class never retains or owns the caller's frame Bitmap.
 */
class VisualEncoder(context: Context) : AutoCloseable {
    val modelId: String = VisionModelProfiles.APPEARANCE.modelId
    private val router = BackendRouter(context)
    private var runtime: ModelRuntime? = null
    private var thumbnail: Bitmap? = null
    private val pixels = IntArray(224 * 224)
    private val tensor = FloatArray(224 * 224 * 3)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var closed = false

    fun encode(bitmap: Bitmap, roi: RectF? = null): List<Float> {
        check(!closed && !bitmap.isRecycled)
        val bounds = roi ?: RectF(0f, 0f, 1f, 1f)
        require(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() })
        val left = (bounds.left.coerceIn(0f, 1f) * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val top = (bounds.top.coerceIn(0f, 1f) * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val right = (bounds.right.coerceIn(0f, 1f) * bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
        val bottom = (bounds.bottom.coerceIn(0f, 1f) * bitmap.height).toInt().coerceIn(top + 1, bitmap.height)
        val small = thumbnail ?: Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888).also { thumbnail = it }
        Canvas(small).drawBitmap(bitmap, Rect(left, top, right, bottom), Rect(0, 0, 224, 224), paint)
        small.getPixels(pixels, 0, 224, 0, 0, 224, 224)
        pixels.forEachIndexed { index, rgb ->
            tensor[index * 3] = ((rgb shr 16) and 255) / 255f
            tensor[index * 3 + 1] = ((rgb shr 8) and 255) / 255f
            tensor[index * 3 + 2] = (rgb and 255) / 255f
        }
        val engine = runtime ?: router.open(VisionModelProfiles.APPEARANCE).also { runtime = it }
        val embedding = engine.infer(ModelInput(tensor)).values
        val norm = sqrt(embedding.fold(0.0) { sum, value -> sum + value.toDouble() * value })
        check(norm.isFinite() && norm > 1e-12) { "Empty appearance embedding" }
        return embedding.map { (it / norm).toFloat() }
    }

    fun diagnostics(): RuntimeDiagnostics? = runtime?.diagnostics()
    override fun close() {
        if (!closed) {
            closed = true
            runtime?.close(); runtime = null
            thumbnail?.recycle(); thumbnail = null
        }
    }
}
