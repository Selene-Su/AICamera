package com.example.ai_camera.filter.render

import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import kotlin.math.roundToInt

/** The encoded-sRGB lookup used by preview, thumbnails and saved derivatives. */
class FilterLutResolver(private val repository: LutRepository, mixedCacheSize: Int = 8) : AutoCloseable {
    private val mixer = LutMixer(mixedCacheSize)
    private var generatedRecipe: FilterRecipe? = null
    private var generated: LutCube? = null

    @Synchronized
    fun resolve(recipe: FilterRecipe): LutCube {
        if (recipe.isNoOp) return LutCube.identity(16)
        if (recipe.presetId.isFilmStock) return mixer.mix(repository.load(checkNotNull(recipe.lutAssetPath)), recipe.intensity)
        val canonical = FilterCatalog.recipe(recipe.presetId).copy(lutAssetPath = recipe.lutAssetPath)
        val base = if (sameParameters(recipe, canonical)) {
            repository.load(recipe.lutAssetPath ?: assetPath(recipe.presetId))
        } else {
            val full = recipe.copy(intensity = 1f)
            if (generatedRecipe != full) {
                generatedRecipe = full
                generated = fromMatrix(FilterCatalog.matrix(full))
            }
            checkNotNull(generated)
        }
        return mixer.mix(base, recipe.intensity)
    }

    @Synchronized override fun close() {
        generatedRecipe = null; generated = null
        mixer.close(); repository.close()
    }

    companion object {
        fun assetPath(preset: FilterPresetId): String = if (preset.isFilmStock) checkNotNull(FilterCatalog.recipe(preset).lutAssetPath) else "filters/luts/" + when (preset) {
            FilterPresetId.NATURAL -> "identity"
            else -> preset.name.lowercase(java.util.Locale.ROOT)
        } + "_n16.png"

        private fun sameParameters(a: FilterRecipe, b: FilterRecipe) =
            a.exposure == b.exposure && a.contrast == b.contrast && a.saturation == b.saturation &&
                a.temperature == b.temperature && a.tint == b.tint

        private fun fromMatrix(m: FloatArray, size: Int = 16): LutCube {
            val pixels = IntArray(size * size * size)
            for (r in 0 until size) for (g in 0 until size) for (b in 0 until size) {
                val channels = floatArrayOf(r * 255f / (size - 1), g * 255f / (size - 1), b * 255f / (size - 1))
                var color = -0x1000000
                for (c in 0..2) {
                    val offset = c * 5
                    val value = (m[offset] * channels[0] + m[offset + 1] * channels[1] +
                        m[offset + 2] * channels[2] + m[offset + 4]).roundToInt().coerceIn(0, 255)
                    color = color or (value shl (16 - c * 8))
                }
                pixels[b + size * (g + size * r)] = color
            }
            return LutCube(size, pixels)
        }
    }
}
