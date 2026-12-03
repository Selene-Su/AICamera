package com.example.ai_camera.filter

import com.example.ai_camera.filter.diagnostics.FilterDiagnostics
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.filter.recommendation.RecommendationStabilizer

/** Main-thread owner of the recipe. Captures get a value snapshot, never live state. */
class FilterController(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var state = FilterUiState()
    private val stabilizer = RecommendationStabilizer()

    fun currentState(): FilterUiState = state.copy(recommendations = state.recommendations.toList())
    fun freezeForCapture(): FilterRecipe = state.displayedRecipe(state.recipe).copy()

    fun setMode(mode: FilterMode) {
        val wasLocked = state.userLocked
        state = state.copy(mode = mode, userLocked = if (mode == FilterMode.AUTO) false else state.userLocked)
        stabilizer.reset(clockMs(), resetResidence = true)
        if (wasLocked && !state.userLocked) FilterDiagnostics.event("filter_user_unlocked", state.recipe)
    }

    fun selectPreset(id: FilterPresetId, source: FilterSelectionSource = FilterSelectionSource.USER) {
        if (source == FilterSelectionSource.AUTO_RECOMMENDATION && (state.userLocked || state.mode != FilterMode.AUTO)) return
        val user = source == FilterSelectionSource.USER
        val recipe = if (user) state.selectionRecipe(id) else state.recipeFor(id,
            if (state.recipe.presetId == FilterPresetId.NATURAL) FilterCatalog.DEFAULT_INTENSITY else state.recipe.intensity)
        state = state.copy(recipe = recipe, selectionSource = source,
            mode = if (user) FilterMode.MANUAL else state.mode, userLocked = user || state.userLocked)
        stabilizer.reset(clockMs(), resetResidence = user)
        FilterDiagnostics.event("filter_recipe_changed", state.recipe, source)
        if (user) FilterDiagnostics.event("filter_user_locked", state.recipe, source)
    }

    fun restoreRecipe(id: FilterPresetId, intensity: Float, useColorMatrix: Boolean) {
        selectPreset(id)
        setIntensity(intensity)
        state = state.copy(recipe = state.recipe.copy(useColorMatrix = useColorMatrix))
    }

    fun setIntensity(value: Float) {
        state = state.copy(recipe = state.recipe.copy(intensity = value), mode = FilterMode.MANUAL,
            userLocked = true, selectionSource = FilterSelectionSource.USER)
        stabilizer.reset(clockMs(), resetResidence = true)
        FilterDiagnostics.event("filter_recipe_changed", state.recipe, state.selectionSource)
        FilterDiagnostics.event("filter_user_locked", state.recipe, state.selectionSource)
    }

    fun submitRecommendations(recommendations: List<FilterRecommendation>, allowAutoSwitch: Boolean = true) {
        val now = clockMs()
        val valid = recommendations.filter { it.score.isFinite() && it.confidence.isFinite() &&
            it.score in 0f..1f && it.confidence in 0f..1f && (it.strength == null || it.strength in 0f..1f) && it.createdAtMs >= 0 &&
            it.createdAtMs <= now && now - it.createdAtMs <= 2500L }.distinctBy { it.presetId }.take(3).toList()
        state = state.copy(recommendations = valid, recommendationUpdatedAtMs = now)
        val accepted = stabilizer.accept(valid, state.recipe.presetId, now,
            allowAutoSwitch && state.mode == FilterMode.AUTO && !state.userLocked)
        if (accepted != null) {
            val intensity = if (state.recipe.presetId == FilterPresetId.NATURAL) FilterCatalog.DEFAULT_INTENSITY else state.recipe.intensity
            state = state.copy(recipe = state.recipeFor(accepted, intensity), selectionSource = FilterSelectionSource.AUTO_RECOMMENDATION)
            FilterDiagnostics.event("filter_recommendation_accepted", state.recipe, state.selectionSource)
            FilterDiagnostics.event("filter_recipe_changed", state.recipe, state.selectionSource)
        } else if (valid.isNotEmpty()) {
            FilterDiagnostics.event("filter_recommendation_suppressed", state.recipe, state.selectionSource)
        }
    }

    fun setRendererState(state: String, error: String? = null) {
        val updated = this.state.copy(rendererState = state, recentError = error)
        this.state = updated.copy(recipe = updated.displayedRecipe(updated.recipe))
    }
}
