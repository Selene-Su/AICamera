package com.example.ai_camera.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.example.ai_camera.ai.runtime.BackendRouter
import com.example.ai_camera.ai.runtime.ComputeBackend
import com.example.ai_camera.ai.runtime.ModelInput
import com.example.ai_camera.ai.runtime.ModelProfile
import com.example.ai_camera.guidance.DetectedObject
import org.json.JSONObject

/** Offline YOLO26s detection; create, call and close on the same sequential camera worker. */
class YoloObjectDetector(context: Context) : AutoCloseable {
    private val decoder: YoloDetections
    init {
        val manifest = context.assets.open("model-manifest.json").bufferedReader().use { JSONObject(it.readText()) }
        val names = manifest.getJSONArray("classNames")
        decoder = YoloDetections(List(names.length()) { names.getString(it) })
    }
    private val pixels = IntArray(SIZE * SIZE)
    private val input = ModelInput(FloatArray(pixels.size * 3))
    private val letterboxed = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(letterboxed)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val runtime = BackendRouter(context).open(PROFILE, requested = ComputeBackend.GPU, allowFallback = true)
    /** Accelerator selected for the loaded model, including runtime fallback after a failure. */
    val backendName: String get() = runtime.diagnostics().loadedBackend?.name ?: "unavailable"

    fun detect(bitmap: Bitmap): List<DetectedObject> {
        val mapping = YoloLetterbox(bitmap.width, bitmap.height, SIZE)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val content = Rect(mapping.left, mapping.top, mapping.left + mapping.contentWidth,
            mapping.top + mapping.contentHeight)
        canvas.drawBitmap(bitmap, null, content, paint)
        letterboxed.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        val tensor = input.values
        val plane = pixels.size
        for (index in pixels.indices) {
            val rgb = pixels[index]
            tensor[index] = ((rgb ushr 16) and 255) * INV_255
            tensor[plane + index] = ((rgb ushr 8) and 255) * INV_255
            tensor[2 * plane + index] = (rgb and 255) * INV_255
        }
        return decoder.decode(runtime.infer(input).values, mapping)
    }

    override fun close() {
        try {
            runtime.close()
        } finally {
            letterboxed.recycle()
        }
    }

    companion object {
        const val MODEL_ASSET = "models/yolo26s_w8a32.tflite"
        const val SCORE_THRESHOLD = YoloDetections.SCORE_THRESHOLD
        const val MAX_RESULTS = YoloDetections.MAX_RESULTS
        private const val SIZE = 640
        private const val INV_255 = 1f / 255f
        private val PROFILE = ModelProfile(
            modelId = "yolo26s_coco_w8a32_v070", assetPath = MODEL_ASSET,
            sha256 = "ad2b2332f130c12470191835865d49b1a0d474570a964eef798bf7387e4ae510",
            inputShape = listOf(1, 3, SIZE, SIZE), outputElements = YoloDetections.ELEMENTS,
            inputName = "serving_default_args_0", outputName = "serving_default_output_0_output",
            precision = "w8a32", operatorCount = 414,
        )
    }
}
