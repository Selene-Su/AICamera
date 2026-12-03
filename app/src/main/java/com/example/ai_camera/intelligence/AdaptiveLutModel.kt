package com.example.ai_camera.intelligence

import android.content.Context
import android.graphics.Bitmap
import com.example.ai_camera.ai.runtime.BackendRouter
import com.example.ai_camera.ai.runtime.ModelInput
import com.example.ai_camera.ai.runtime.ModelProfile
import com.example.ai_camera.ai.runtime.ModelRuntime
import com.example.ai_camera.ai.runtime.RuntimeDiagnostics
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.LutCube
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** These are distances to learned enhancement, not calibrated aesthetic or preference probabilities. */
data class AdaptiveLutPrediction(
    val weights: List<Float>,
    val lut: LutCube,
    val presetDistances: Map<FilterPresetId, Float>,
    val presetScores: Map<FilterPresetId, Float>,
    val clippedChannelRatio: Float,
    val numericallyValid: Boolean,
)

/**
 * Pinned Image-Adaptive-3DLUT author sRGB weights: one CNN predicts three unrestricted basis
 * coefficients. Basis values remain float until AFTER mixing; no softmax or per-basis clipping.
 * Own and close on one photography worker, through the same backend policy as other visual models.
 */
class AdaptiveLutModel(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val router = BackendRouter(app)
    private val presetMatrices = LookCatalog.presets.associateWith { FilterCatalog.matrix(LookCatalog.recipe(it)) }
    private var runtime: ModelRuntime? = null
    private var bases: FloatArray? = null
    private var closed = false

    fun predict(bitmap: Bitmap): AdaptiveLutPrediction {
        check(!closed && !bitmap.isRecycled)
        val resized = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val tensor = try {
            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            resized.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            FloatArray(pixels.size * 3).also { output ->
                pixels.forEachIndexed { i, color ->
                    output[i * 3] = ((color ushr 16) and 255) / 255f
                    output[i * 3 + 1] = ((color ushr 8) and 255) / 255f
                    output[i * 3 + 2] = (color and 255) / 255f
                }
            }
        } finally { if (resized !== bitmap) resized.recycle() }
        val model = runtime ?: router.open(PROFILE).also { runtime = it }
        val weights = model.infer(ModelInput(tensor)).values
        return compose(weights)
    }

    /** Also used to validate basis layout independently of inference on a deterministic fixture. */
    fun compose(weights: FloatArray): AdaptiveLutPrediction {
        check(!closed)
        require(weights.size == 3 && weights.all { it.isFinite() && kotlin.math.abs(it) <= 1000f })
        val basis = bases ?: loadBases().also { bases = it }
        val nodeCount = LUT_SIZE * LUT_SIZE * LUT_SIZE
        val valuesPerBasis = nodeCount * 3
        val colors = IntArray(nodeCount)
        var clipped = 0
        for (node in 0 until nodeCount) {
            var color = -0x1000000
            for (channel in 0..2) {
                val offset = node * 3 + channel
                val value = weights[0] * basis[offset] + weights[1] * basis[valuesPerBasis + offset] +
                    weights[2] * basis[2 * valuesPerBasis + offset]
                check(value.isFinite()) { "Adaptive LUT overflow" }
                if (value < 0f || value > 1f) clipped++
                color = color or ((value.coerceIn(0f, 1f) * 255f).roundToInt() shl (16 - channel * 8))
            }
            colors[node] = color
        }
        val target = LutCube(LUT_SIZE, colors)
        val distances = presetMatrices.mapValues { (_, matrix) -> distance(target, matrix) }
        val scores = distances.mapValues { (_, value) -> exp((-value / DISTANCE_SCALE).toDouble()).toFloat() }
        return AdaptiveLutPrediction(weights.toList(), target, distances, scores,
            clipped.toFloat() / valuesPerBasis, numericallyValid = true)
    }

    private fun loadBases(): FloatArray {
        val bytes = app.assets.open(BASIS_ASSET).use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == BASIS_SHA256) { "Adaptive LUT basis SHA256 mismatch" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        check(buffer.int == 0x54554c41 && buffer.int == 1 && buffer.int == 3 &&
            buffer.int == LUT_SIZE && buffer.int == 3) { "Unexpected adaptive LUT basis format" }
        val count = 3 * LUT_SIZE * LUT_SIZE * LUT_SIZE * 3
        check(buffer.remaining() == count * 4)
        return FloatArray(count).also {
            buffer.asFloatBuffer().get(it)
            check(it.all { value -> value.isFinite() }) { "Invalid adaptive LUT basis" }
        }
    }

    private fun distance(target: LutCube, matrix: FloatArray): Float {
        var squared = 0.0
        val grid = 9
        for (r in 0 until grid) for (g in 0 until grid) for (blue in 0 until grid) {
            val red8 = (r * 255f / (grid - 1)).roundToInt()
            val green8 = (g * 255f / (grid - 1)).roundToInt()
            val blue8 = (blue * 255f / (grid - 1)).roundToInt()
            val targetRgb = target.sample(-0x1000000 or (red8 shl 16) or (green8 shl 8) or blue8)
            for (channel in 0..2) {
                val row = channel * 5
                val styled = (matrix[row] * red8 + matrix[row + 1] * green8 +
                    matrix[row + 2] * blue8 + matrix[row + 4]).roundToInt().coerceIn(0, 255)
                val d = ((targetRgb ushr (16 - channel * 8)) and 255) - styled
                squared += d.toDouble() * d
            }
        }
        return sqrt(squared / (grid * grid * grid * 3) / (255.0 * 255.0)).toFloat()
    }

    fun diagnostics(): RuntimeDiagnostics? = runtime?.diagnostics()
    override fun close() {
        if (closed) return
        closed = true
        runtime?.close(); runtime = null; bases = null
    }

    companion object {
        const val INPUT_SIZE = 256
        const val LUT_SIZE = 33
        const val BASIS_ASSET = "models/adaptive_lut/basis_rgb33.f32"
        private const val DISTANCE_SCALE = .08f
        private const val BASIS_SHA256 = "56bea1d629377fd8313bb993ee6a74a31d6d552a9d27ada6f350053432a8bd68"
        val PROFILE = ModelProfile(
            "adaptive_3dlut_fivek_srgb_v1", "models/adaptive_lut/classifier_fp32.tflite",
            "cc015e871ee8927a134cc57eaf5ad7c2105cf7ca31be8bd0ffc190ab97b8274f", listOf(1, INPUT_SIZE, INPUT_SIZE, 3), 3,
            "serving_default_rgb:0", "PartitionedCall:0",
            precision = "float32", operatorCount = 53,
        )
    }
}
