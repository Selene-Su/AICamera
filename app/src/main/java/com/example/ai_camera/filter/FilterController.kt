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
        state = state.copy(mode = mode, userLocked = mode != FilterMode.AUTO && state.userLocked,
            userAdjustedStrength = mode != FilterMode.AUTO && state.userAdjustedStrength)
        stabilizer.reset(clockMs(), resetResidence = true)
        if (wasLocked && !state.userLocked) FilterDiagnostics.event("filter_user_unlocked", state.recipe)
    }

    fun selectPreset(id: FilterPresetId, source: FilterSelectionSource = FilterSelectionSource.USER) {
        if (source == FilterSelectionSource.AUTO_RECOMMENDATION && (state.userLocked || state.mode != FilterMode.AUTO)) return
        val user = source == FilterSelectionSource.USER
        val recipe = if (user) state.selectionRecipe(id) else state.recipeFor(id, state.nextStrength(id))
        val carryStrength = user && state.userAdjustedStrength && id != FilterPresetId.NATURAL &&
            state.recommendations.none { it.presetId == id && it.strength != null }
        state = state.copy(recipe = recipe, selectionSource = source, userAdjustedStrength = carryStrength,
            mode = if (user) FilterMode.MANUAL else state.mode, userLocked = user || state.userLocked)
        stabilizer.reset(clockMs(), resetResidence = user)
        FilterDiagnostics.event("filter_recipe_changed", state.recipe, source)
        if (user) FilterDiagnostics.event("filter_user_locked", state.recipe, source)
    }

    fun restoreRecipe(id: FilterPresetId, intensity: Float, useColorMatrix: Boolean, version: Int = LookCatalog.RECIPE_VERSION) {
        val restored = when (version) {
            1 -> FilterCatalog.recipe(id, intensity).copy(useColorMatrix = useColorMatrix)
            LookCatalog.RECIPE_VERSION -> if (id in LookCatalog.presets) LookCatalog.recipe(id, intensity)
                else LookCatalog.recipe(FilterPresetId.NATURAL)
            else -> LookCatalog.recipe(FilterPresetId.NATURAL)
        }
        state = state.copy(recipe = restored, mode = FilterMode.MANUAL, userLocked = true,
            userAdjustedStrength = id !in LookCatalog.presets || restored.intensity != LookCatalog.definition(id).defaultStrength,
            selectionSource = FilterSelectionSource.USER)
        stabilizer.reset(clockMs(), resetResidence = true)
    }

    fun setIntensity(value: Float) {
        state = state.copy(recipe = state.recipe.copy(intensity = value), mode = FilterMode.MANUAL,
            userLocked = true, userAdjustedStrength = true, selectionSource = FilterSelectionSource.USER)
        stabilizer.reset(clockMs(), resetResidence = true)
        FilterDiagnostics.event("filter_recipe_changed", state.recipe, state.selectionSource)
        FilterDiagnostics.event("filter_user_locked", state.recipe, state.selectionSource)
    }

    fun submitRecommendations(recommendations: List<FilterRecommendation>, allowAutoSwitch: Boolean = true) {
        val now = clockMs()
        val valid = freshRecommendations(recommendations, now)
        state = state.copy(recommendations = valid, recommendationUpdatedAtMs = now)
        val accepted = stabilizer.accept(valid, state.recipe.presetId, now,
            allowAutoSwitch && state.mode == FilterMode.AUTO && !state.userLocked)
        if (accepted != null) {
            val intensity = state.nextStrength(accepted)
            state = state.copy(recipe = state.recipeFor(accepted, intensity), selectionSource = FilterSelectionSource.AUTO_RECOMMENDATION)
            FilterDiagnostics.event("filter_recommendation_accepted", state.recipe, state.selectionSource)
            FilterDiagnostics.event("filter_recipe_changed", state.recipe, state.selectionSource)
        } else if (valid.isNotEmpty()) {
            FilterDiagnostics.event("filter_recommendation_suppressed", state.recipe, state.selectionSource)
        }
    }

    /** One result for a verified, aligned view. The first card carries the exact winning strength. */
    fun publishAlignedLooks(recommendations: List<FilterRecommendation>) {
        val now = clockMs()
        val valid = freshRecommendations(recommendations, now)
        val winner = valid.firstOrNull() ?: return
        state = state.copy(recommendations = valid, recommendationUpdatedAtMs = now)
        if (state.userLocked) return
        val recipe = state.recipeFor(winner.presetId, LookCatalog.definition(winner.presetId).defaultStrength)
        if (state.recipe != recipe || state.selectionSource != FilterSelectionSource.AUTO_RECOMMENDATION) {
            state = state.copy(recipe = recipe, selectionSource = FilterSelectionSource.AUTO_RECOMMENDATION, mode = FilterMode.AUTO)
            FilterDiagnostics.event("filter_recommendation_accepted", recipe, state.selectionSource)
            FilterDiagnostics.event("filter_recipe_changed", recipe, state.selectionSource)
        }
    }

    /** Drop the automatic colour together with its scene. A user's choice belongs to the camera. */
    fun clearAlignedLooks() {
        val manual = state.userLocked
        state = state.copy(recommendations = emptyList(), recommendationUpdatedAtMs = 0L,
            recipe = if (manual) state.recipe else LookCatalog.recipe(FilterPresetId.NATURAL),
            selectionSource = if (manual) state.selectionSource else FilterSelectionSource.DEFAULT,
            mode = FilterMode.MANUAL)
        stabilizer.reset(clockMs())
    }

    private fun freshRecommendations(recommendations: List<FilterRecommendation>, now: Long) =
        recommendations.filter { it.presetId in LookCatalog.presets && it.score in 0f..1f && it.confidence in 0f..1f &&
            (it.strength == null || it.strength in 0f..1f) && it.createdAtMs in 0..now &&
            now - it.createdAtMs <= 2500L }.distinctBy { it.presetId }.take(3)

    fun setRendererState(state: String, error: String? = null) {
        val updated = this.state.copy(rendererState = state, recentError = error)
        this.state = updated.copy(recipe = updated.displayedRecipe(updated.recipe))
    }
}
