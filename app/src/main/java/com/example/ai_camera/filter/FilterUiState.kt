package com.example.ai_camera.filter

import com.example.ai_camera.filter.recommendation.FilterRecommendation

data class FilterUiState(
    val mode: FilterMode = FilterMode.MANUAL,
    val recipe: FilterRecipe = FilterCatalog.recipe(FilterPresetId.NATURAL),
    val selectionSource: FilterSelectionSource = FilterSelectionSource.DEFAULT,
    val recommendations: List<FilterRecommendation> = emptyList(),
    val userLocked: Boolean = false,
    val recommendationUpdatedAtMs: Long = 0L,
    val rendererState: String = "COLOR_MATRIX",
    val recentError: String? = null,
) {
    /** A card, its tap action and shot review all use this exact recipe. */
    fun selectionRecipe(id: FilterPresetId): FilterRecipe {
        val fixedStrength = recommendations.firstOrNull { it.presetId == id }?.strength
        if (id == recipe.presetId && fixedStrength == null) return displayedRecipe(recipe)
        val intensity = if (recipe.presetId == FilterPresetId.NATURAL) 1f else recipe.intensity
        return recipeFor(id, intensity)
    }

    fun recipeFor(id: FilterPresetId, defaultIntensity: Float): FilterRecipe {
        val strength = recommendations.firstOrNull { it.presetId == id }?.strength
        return displayedRecipe(FilterCatalog.recipe(id, strength ?: defaultIntensity).copy(useColorMatrix = strength != null))
    }

    /** On unverified GPU devices CameraX displays the sRGB matrix. Match that path in stored pixels. */
    internal fun displayedRecipe(value: FilterRecipe): FilterRecipe =
        if (rendererState.equals("color_matrix", ignoreCase = true) && !value.useColorMatrix && value.presetId != FilterPresetId.NATURAL)
            value.copy(useColorMatrix = true) else value
}
