package com.example.ai_camera.filter

import com.example.ai_camera.filter.recommendation.FilterRecommendation

/** The controls belonging to one card of the current comparison. */
data class PaletteEdit(val recipe: FilterRecipe, val userAdjustedStrength: Boolean, val naturalPaletteStrength: Float?)

data class FilterUiState(
    val mode: FilterMode = FilterMode.MANUAL,
    val recipe: FilterRecipe = LookCatalog.recipe(FilterPresetId.NATURAL),
    val selectionSource: FilterSelectionSource = FilterSelectionSource.DEFAULT,
    val recommendations: List<FilterRecommendation> = emptyList(),
    val userLocked: Boolean = false,
    val userAdjustedStrength: Boolean = false,
    val recommendationUpdatedAtMs: Long = 0L,
    val rendererState: String = "COLOR_MATRIX",
    val recentError: String? = null,
    val resetIntensity: Float = recipe.intensity,
    /** Remembers explicit zero or a chosen strength while an original-colour edit crosses neutral. */
    val naturalPaletteStrength: Float? = null,
    /** Verified candidates for the current aligned view, excluding the cloud's manual original fallback. */
    val alignedPaletteOffers: List<FilterRecommendation> = emptyList(),
    val paletteEdits: Map<FilterRecommendation, PaletteEdit> = emptyMap(),
) {
    val canPreviewFilm get() = android.os.Build.VERSION.SDK_INT >= 33 || rendererState.equals("gpu_lut_srgb", true)

    val liveFilmChoices: List<FilterPresetId> get() {
        val ranked = recommendations.map { it.presetId }
        val fallback = if (ranked.any { it.isFilmStock }) LookCatalog.sunnyFilms.map { it.presetId }
            else listOf(FilterPresetId.NEGATIVE_FILM, FilterPresetId.MUTED_NATURAL)
        val films = (ranked + fallback).filter { it != FilterPresetId.NATURAL }.distinct().take(2)
        val selected = recipe.presetId
        val second = if (selected != FilterPresetId.NATURAL && selected !in films) selected else films[1]
        return listOf(FilterPresetId.NATURAL, films.first(), second)
    }

    /** A card, its tap action and shot review all use this exact recipe. */
    fun selectionRecipe(id: FilterPresetId): FilterRecipe {
        val offer = recommendations.firstOrNull { it.presetId == id }
        if (id == recipe.presetId && (userLocked || offer?.strength == null)) return displayedRecipe(recipe)
        offer?.let { paletteEdits[it] }?.let { return displayedRecipe(it.recipe) }
        return recipeFor(id, nextStrength(id))
    }

    internal fun nextStrength(id: FilterPresetId): Float =
        if (recipe.presetId == FilterPresetId.NATURAL || !userAdjustedStrength) LookCatalog.definition(id).defaultStrength
        else recipe.intensity

    fun recipeFor(id: FilterPresetId, defaultIntensity: Float): FilterRecipe {
        val strength = recommendations.firstOrNull { it.presetId == id }?.strength
        return LookCatalog.recipe(id, strength ?: defaultIntensity)
    }

    /** On unverified GPU devices CameraX displays the sRGB matrix. Match that path in stored pixels. */
    internal fun displayedRecipe(value: FilterRecipe): FilterRecipe =
        if (value.presetId.isFilmStock && !canPreviewFilm) LookCatalog.recipe(FilterPresetId.NATURAL)
        else if (!value.presetId.isFilmStock && rendererState.equals("color_matrix", ignoreCase = true) && !value.useColorMatrix &&
            (value.presetId != FilterPresetId.NATURAL || value.hasPaletteAdjustment))
            value.copy(useColorMatrix = true) else value
}
