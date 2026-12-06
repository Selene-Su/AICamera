package com.example.ai_camera.filter.render

import android.content.Context
import android.graphics.Bitmap
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

data class CloudFilterProposal(val filterId: FilterPresetId, val strength: Float)
data class CloudFilterTrial(val candidateId: String, val recipe: FilterRecipe, val jpeg: ByteArray)
data class CloudFilterBatch(val sourceFrameSha256: String, val trials: List<CloudFilterTrial>)

/** One owned JPEG per candidate. All candidates start from one borrowed, unfiltered sRGB frame. */
class CloudFilterTrials(context: Context) : AutoCloseable {
    private val renderer = CpuLutCaptureRenderer(LutRepository(context.applicationContext.assets))

    /** Lossless candidate before upload resizing or JPEG encoding. Caller retains the input. */
    fun renderCandidate(frame: Bitmap, recipe: FilterRecipe): Bitmap = renderer.render(frame, recipe)

    fun render(frame: Bitmap, proposals: List<CloudFilterProposal>, look: PhotoLook = PhotoLook()): CloudFilterBatch {
        val normalized = SrgbMatrixFilter.normalize(frame)
        return try {
            renderNormalized(normalized, proposals, look)
        } finally { if (normalized !== frame) normalized.recycle() }
    }

    private fun renderNormalized(frame: Bitmap, proposals: List<CloudFilterProposal>, look: PhotoLook): CloudFilterBatch {
        val scale = minOf(1f, 768f / maxOf(frame.width, frame.height))
        val input = if (scale == 1f) frame else Bitmap.createScaledBitmap(frame,
            (frame.width * scale).roundToInt().coerceAtLeast(1), (frame.height * scale).roundToInt().coerceAtLeast(1), true)
        try {
            val trials = mutableListOf<CloudFilterTrial>()
            val compared = mutableListOf<IntArray>()
            for (recipe in recipes(proposals)) {
                val rendered = renderCandidate(input, recipe)
                try {
                    val styled = look.apply(rendered)
                    try {
                        val sample = samplePixels(styled)
                        if (compared.any { sameEffect(it, sample) }) continue
                        val bytes = ByteArrayOutputStream().use { out ->
                            check(styled.compress(Bitmap.CompressFormat.JPEG, 92, out))
                            out.toByteArray()
                        }
                        compared.add(sample)
                        trials.add(CloudFilterTrial("f${trials.size}", recipe, bytes))
                        if (trials.size == MAX_TRIALS) break
                    } finally { if (styled !== rendered) styled.recycle() }
                } finally { if (rendered !== input) rendered.recycle() }
            }
            return CloudFilterBatch(frameFingerprint(frame), trials)
        } finally { if (input !== frame) input.recycle() }
    }

    private fun recipes(proposals: List<CloudFilterProposal>): List<FilterRecipe> {
        val supported = proposals.filter { it.filterId in PRESETS && validStrength(it.strength) }
            .distinctBy { it.filterId }.take(3)
        // Reuse the proposed strength and compare its 55% variant on the same frame.
        // Quantize to the thousandth advertised in render_capabilities.
        val primary = supported.map { LookCatalog.recipe(it.filterId, it.strength) }
        val weaker = supported.map { proposal ->
            val strength = (proposal.strength * (if (proposal.filterId.isFilmStock) .85f else .55f) * 1000f).roundToInt().coerceAtLeast(1) / 1000f
            LookCatalog.recipe(proposal.filterId, strength)
        }
        return (listOf(originalRecipe()) + primary + weaker).distinct()
    }

    private fun samplePixels(image: Bitmap) = IntArray(16 * 12) { index ->
        val x = (index % 16 * 2 + 1) * image.width / 32
        val y = (index / 16 * 2 + 1) * image.height / 24
        image.getPixel(x, y)
    }

    /** A small pixel comparison is used only to avoid redundant uploads. */
    private fun sameEffect(left: IntArray, right: IntArray): Boolean {
        var total = 0
        for (i in left.indices) for (shift in 0..16 step 8) {
            val error = abs((left[i] ushr shift and 255) - (right[i] ushr shift and 255))
            if (error > 4) return false
            total += error
        }
        return total <= left.size * 3 * .75f
    }

    override fun close() = renderer.close()

    companion object {
        const val RENDERER_VERSION = "android-srgb-looks-v3"
        private const val MAX_TRIALS = 5
        val PRESETS = LookCatalog.availablePresets.filter { it != FilterPresetId.NATURAL }

        fun originalRecipe(): FilterRecipe = LookCatalog.recipe(FilterPresetId.NATURAL)

        fun validStrength(value: Float): Boolean = value in .001f..1f &&
            abs(value * 1000f - (value * 1000f).roundToInt()) < .001f

        internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

        private fun frameFingerprint(frame: Bitmap): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(ByteBuffer.allocate(8).putInt(frame.width).putInt(frame.height).array())
            val pixels = IntArray(frame.width)
            val row = ByteBuffer.allocate(4 * frame.width)
            for (y in 0 until frame.height) {
                frame.getPixels(pixels, 0, frame.width, 0, y, frame.width, 1)
                row.clear()
                for (value in pixels) row.putInt(value)
                digest.update(row.array())
            }
            return digest.digest().hex()
        }

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
