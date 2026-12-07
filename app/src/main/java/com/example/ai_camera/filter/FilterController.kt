package com.example.ai_camera.filter

import com.example.ai_camera.filter.diagnostics.FilterDiagnostics
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.filter.recommendation.RecommendationStabilizer

/** Main-thread owner of the recipe. Captures get a value snapshot, never live state. */
class FilterController(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var state = FilterUiState()
    private val stabilizer = RecommendationStabilizer()
    private var paletteOffer: FilterRecommendation? = null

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
        paletteOffer = null
        val user = source == FilterSelectionSource.USER
        val recipe = if (user) state.selectionRecipe(id) else state.recipeFor(id, state.nextStrength(id))
        val carryStrength = user && state.userAdjustedStrength && id != FilterPresetId.NATURAL &&
            state.recommendations.none { it.presetId == id && it.strength != null }
        val keepingEdits = user && state.userLocked && id == state.recipe.presetId
        state = state.copy(recipe = recipe, selectionSource = source, userAdjustedStrength = carryStrength,
            resetIntensity = when {
                keepingEdits -> state.resetIntensity
                carryStrength -> LookCatalog.definition(id).defaultStrength
                else -> recipe.intensity
            },
            naturalPaletteStrength = if (keepingEdits) state.naturalPaletteStrength else null,
            mode = if (user) FilterMode.MANUAL else state.mode, userLocked = user || state.userLocked)
        stabilizer.reset(clockMs(), resetResidence = user)
        FilterDiagnostics.event("filter_recipe_changed", state.recipe, source)
        if (user) FilterDiagnostics.event("filter_user_locked", state.recipe, source)
    }

    fun restoreRecipe(id: FilterPresetId, intensity: Float, useColorMatrix: Boolean, version: Int = LookCatalog.RECIPE_VERSION,
                      paletteX: Float = .5f, paletteY: Float = .5f, resetIntensity: Float? = null,
                      naturalPaletteStrength: Float? = null) {
        paletteOffer = null
        val restored = when (version) {
            1 -> FilterCatalog.recipe(id, intensity).copy(useColorMatrix = useColorMatrix, paletteX = paletteX, paletteY = paletteY)
            LookCatalog.RECIPE_VERSION -> if (id in LookCatalog.availablePresets) LookCatalog.recipe(id, intensity, paletteX, paletteY)
                else LookCatalog.recipe(FilterPresetId.NATURAL)
            else -> LookCatalog.recipe(FilterPresetId.NATURAL)
        }
        val defaultStrength = if (restored.presetId in LookCatalog.availablePresets) LookCatalog.definition(restored.presetId).defaultStrength
            else FilterCatalog.DEFAULT_INTENSITY
        val initialStrength = resetIntensity?.takeIf { it in 0f..1f } ?: defaultStrength
        state = state.copy(recipe = restored, mode = FilterMode.MANUAL, userLocked = true,
            recommendations = emptyList(), alignedPaletteOffers = emptyList(), paletteEdits = emptyMap(),
            resetIntensity = initialStrength,
            naturalPaletteStrength = if (restored.presetId == FilterPresetId.NATURAL)
                naturalPaletteStrength?.takeIf { it in 0f..1f } ?: restored.intensity.takeIf { restored.hasPaletteAdjustment } else null,
            userAdjustedStrength = restored.intensity != initialStrength,
            selectionSource = FilterSelectionSource.USER)
        stabilizer.reset(clockMs(), resetResidence = true)
    }

    fun setIntensity(value: Float) {
        val strength = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        edit(state.recipe.copy(intensity = strength), adjustedStrength = true,
            naturalStrength = strength.takeIf { state.recipe.presetId == FilterPresetId.NATURAL })
    }

    fun setPalette(x: Float, y: Float) {
        val current = state.recipe
        val changed = current.copy(paletteX = x, paletteY = y)
        if (changed.paletteX == current.paletteX && changed.paletteY == current.paletteY) return
        val strength = if (current.presetId == FilterPresetId.NATURAL) state.naturalPaletteStrength ?: 1f else current.intensity
        edit(changed.copy(intensity = strength), state.userAdjustedStrength,
            naturalStrength = strength.takeIf { current.presetId == FilterPresetId.NATURAL })
    }

    fun resetPalette() {
        edit(state.recipe.copy(intensity = state.resetIntensity, paletteX = .5f, paletteY = .5f),
            adjustedStrength = false, naturalStrength = null)
    }

    /** Keep the displayed recipe stable while the user edits independently of the AI comparison. */
    fun beginManualPalette() {
        paletteOffer = null
        state = state.copy(mode = FilterMode.MANUAL, userLocked = true, selectionSource = FilterSelectionSource.USER)
    }

    /** Bind an already applied look for editing without treating navigation as a filter preference. */
    fun resumePalette(offer: FilterRecommendation): Boolean {
        if (offer !in state.alignedPaletteOffers || state.recipe.presetId != offer.presetId) return false
        if (paletteOffer != offer && (state.userLocked || state.selectionSource != FilterSelectionSource.AUTO_RECOMMENDATION)) return false
        paletteOffer = offer
        return true
    }

    /** Select this comparison's recipe, including any edits made to that exact card. */
    fun beginPalette(offer: FilterRecommendation): Boolean {
        if (offer !in state.alignedPaletteOffers) return false
        val id = offer.presetId
        if (paletteOffer == offer && state.recipe.presetId == id) return true
        val initial = LookCatalog.recipe(id, offer.strength ?: LookCatalog.definition(id).defaultStrength)
        val edit = state.paletteEdits[offer]
        paletteOffer = offer
        state = state.copy(recipe = edit?.let { state.displayedRecipe(it.recipe) } ?: initial,
            resetIntensity = initial.intensity, mode = FilterMode.MANUAL,
            userLocked = true, selectionSource = FilterSelectionSource.USER, userAdjustedStrength = edit?.userAdjustedStrength ?: false,
            naturalPaletteStrength = edit?.naturalPaletteStrength)
        stabilizer.reset(clockMs(), resetResidence = true)
        return true
    }

    private fun edit(recipe: FilterRecipe, adjustedStrength: Boolean, naturalStrength: Float?) {
        state = state.copy(recipe = recipe, mode = FilterMode.MANUAL, userLocked = true,
            paletteEdits = paletteOffer?.let { state.paletteEdits + (it to PaletteEdit(recipe, adjustedStrength, naturalStrength)) } ?: state.paletteEdits,
            userAdjustedStrength = adjustedStrength, naturalPaletteStrength = naturalStrength, selectionSource = FilterSelectionSource.USER)
        stabilizer.reset(clockMs(), resetResidence = true)
        FilterDiagnostics.event("filter_recipe_changed", state.recipe, state.selectionSource)
        FilterDiagnostics.event("filter_user_locked", state.recipe, state.selectionSource)
    }

    fun submitRecommendations(recommendations: List<FilterRecommendation>, allowAutoSwitch: Boolean = true) {
        paletteOffer = null
        val now = clockMs()
        val valid = freshRecommendations(recommendations, now)
        state = state.copy(recommendations = valid, recommendationUpdatedAtMs = now, alignedPaletteOffers = emptyList(), paletteEdits = emptyMap())
        val accepted = stabilizer.accept(valid, state.recipe.presetId, now,
            allowAutoSwitch && state.mode == FilterMode.AUTO && !state.userLocked)
        if (accepted != null) {
            val intensity = state.nextStrength(accepted)
            val recipe = state.recipeFor(accepted, intensity)
            state = state.copy(recipe = recipe, resetIntensity = recipe.intensity, naturalPaletteStrength = null,
                selectionSource = FilterSelectionSource.AUTO_RECOMMENDATION)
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
        val offers = valid.filter { it.reasonCode != "cloud_original" }
        val sameBatch = offers.size == state.alignedPaletteOffers.size && offers.containsAll(state.alignedPaletteOffers)
        if (!sameBatch) paletteOffer = null
        state = state.copy(recommendations = valid, recommendationUpdatedAtMs = now, alignedPaletteOffers = offers,
            paletteEdits = if (sameBatch) state.paletteEdits else emptyMap())
    }

    /** Drop the automatic colour together with its scene. A user's choice belongs to the camera. */
    fun clearAlignedLooks() {
        paletteOffer = null
        val manual = state.userLocked
        state = state.copy(recommendations = emptyList(), alignedPaletteOffers = emptyList(), paletteEdits = emptyMap(), recommendationUpdatedAtMs = 0L,
            recipe = if (manual) state.recipe else LookCatalog.recipe(FilterPresetId.NATURAL),
            resetIntensity = if (manual) state.resetIntensity else 0f,
            naturalPaletteStrength = if (manual) state.naturalPaletteStrength else null,
            selectionSource = if (manual) state.selectionSource else FilterSelectionSource.DEFAULT,
            mode = FilterMode.MANUAL)
        stabilizer.reset(clockMs())
    }

    private fun freshRecommendations(recommendations: List<FilterRecommendation>, now: Long) =
        recommendations.filter { it.presetId in LookCatalog.availablePresets && (!it.presetId.isFilmStock || state.canPreviewFilm) && it.score in 0f..1f && it.confidence in 0f..1f &&
            (it.strength == null || it.strength in 0f..1f) && it.createdAtMs in 0..now &&
            now - it.createdAtMs <= 2500L }.distinctBy { it.presetId }.take(3)

    fun setRendererState(state: String, error: String? = null) {
        val updated = this.state.copy(rendererState = state, recentError = error)
        this.state = updated.copy(recipe = updated.displayedRecipe(updated.recipe))
    }
}
