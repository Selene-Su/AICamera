package com.example.ai_camera.filter

import kotlin.math.pow

/** Single parameter source for both the viewfinder and encoded sRGB photograph. */
object FilterCatalog {
    val presets = listOf(FilterPresetId.NATURAL, FilterPresetId.POSITIVE_FILM, FilterPresetId.NEGATIVE_FILM,
        FilterPresetId.VIVID_LANDSCAPE, FilterPresetId.MUTED_NATURAL, FilterPresetId.MONO,
        FilterPresetId.SOFT_PORTRAIT, FilterPresetId.SOFT_FILM, FilterPresetId.CLEAR, FilterPresetId.WARM_LIGHT)
    const val DEFAULT_INTENSITY = .65f

    fun recipe(id: FilterPresetId, intensity: Float = 1f): FilterRecipe = when (id) {
        FilterPresetId.NATURAL -> FilterRecipe(id, intensity)
        FilterPresetId.CLEAR -> FilterRecipe(id, intensity, contrast = .08f, saturation = .08f)
        FilterPresetId.WARM_LIGHT -> FilterRecipe(id, intensity, contrast = -.06f, saturation = -.03f, temperature = .16f)
        FilterPresetId.SOFT_PORTRAIT -> FilterRecipe(id, intensity, exposure = .02f, contrast = -.12f, saturation = -.06f, temperature = .06f)
        FilterPresetId.VIVID_LANDSCAPE -> FilterRecipe(id, intensity, contrast = .12f, saturation = .18f)
        FilterPresetId.SOFT_FILM -> FilterRecipe(id, intensity, contrast = -.18f, saturation = -.14f, temperature = .05f, tint = .015f)
        FilterPresetId.MONO -> FilterRecipe(id, intensity, contrast = .04f, saturation = -1f)
        FilterPresetId.POSITIVE_FILM -> FilterRecipe(id, intensity, contrast = .14f, saturation = .18f, temperature = .075f)
        FilterPresetId.NEGATIVE_FILM -> FilterRecipe(id, intensity, exposure = .1f, contrast = -.1f, saturation = -.12f, temperature = .16f)
        FilterPresetId.MUTED_NATURAL -> FilterRecipe(id, intensity, exposure = .03f, contrast = -.04f, saturation = -.1f)
        else -> LookCatalog.recipe(id, intensity)
    }

    /** 4x5 Android ColorMatrix, applied to encoded sRGB values in [0,255]. */
    fun matrix(recipe: FilterRecipe): FloatArray {
        if (!recipe.hasPaletteAdjustment || recipe.intensity == 0f) return presetMatrix(recipe)
        val matrix = presetMatrix(recipe.copy(intensity = 1f))
        applyPalette(matrix, recipe.paletteX, recipe.paletteY)
        val identity = identityMatrix()
        for (i in matrix.indices) matrix[i] = identity[i] + (matrix[i] - identity[i]) * recipe.intensity
        return matrix
    }

    /** Apply saturation and brightness to the preset result, including its RGB offsets. */
    private fun applyPalette(matrix: FloatArray, x: Float, y: Float) {
        val saturation = 2f * x
        val gain = 2.0.pow(((.5f - y) * 1.8f).toDouble()).toFloat()
        for (column in 0 until 5) {
            val luma = .2126f * matrix[column] + .7152f * matrix[5 + column] + .0722f * matrix[10 + column]
            for (channel in 0..2) {
                val index = channel * 5 + column
                matrix[index] = gain * (luma + saturation * (matrix[index] - luma))
            }
        }
    }

    private fun presetMatrix(recipe: FilterRecipe): FloatArray {
        val identity = identityMatrix()
        if (recipe.presetId == FilterPresetId.NATURAL || recipe.intensity == 0f) return identity
        val saturation = 1f + recipe.saturation
        val contrast = 1f + recipe.contrast
        val exposureGain = 2.0.pow(recipe.exposure.toDouble()).toFloat()
        val gains = floatArrayOf(1f + recipe.temperature * .3f + recipe.tint * .1f,
            1f + recipe.temperature * .06f - recipe.tint * .15f, 1f - recipe.temperature * .3f + recipe.tint * .1f)
        val luma = floatArrayOf(.2126f, .7152f, .0722f)
        for (channel in 0..2) {
            val gain = contrast * exposureGain * gains[channel]
            for (input in 0..2) {
                val saturated = luma[input] * (1f - saturation) + if (channel == input) saturation else 0f
                val target = saturated * gain
                val index = channel * 5 + input
                identity[index] += (target - identity[index]) * recipe.intensity
            }
            identity[channel * 5 + 4] = (128f * (1f - contrast) * gains[channel]) * recipe.intensity
        }
        return identity
    }

    fun identityMatrix() = floatArrayOf(1f,0f,0f,0f,0f, 0f,1f,0f,0f,0f,
        0f,0f,1f,0f,0f, 0f,0f,0f,1f,0f)
}
