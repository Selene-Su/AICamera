package com.example.ai_camera.filter

import com.example.ai_camera.filter.recommendation.FilterRecommendation
import org.junit.Assert.*
import org.junit.Test

class FilterControllerTest {
    private var now = 0L
    private fun recommendations(id: FilterPresetId = FilterPresetId.CLEAR) = listOf(
        FilterRecommendation(id, .9f, .9f, "CLEAR_BASELINE", createdAtMs = now),
        FilterRecommendation(FilterPresetId.NATURAL, .4f, .9f, "NATURAL_BASELINE", createdAtMs = now),
    )

    @Test fun publishingAlignedTrialsLeavesTheOriginalSelectedUntilTapped() {
        val controller = FilterController { now }
        val trial = recommendations().first().copy(strength = .43f)
        controller.publishAlignedLooks(listOf(trial))
        assertEquals(listOf(trial), controller.currentState().recommendations)
        assertTrue(controller.freezeForCapture().isNoOp)
        assertFalse(controller.currentState().userLocked)
        controller.selectPreset(trial.presetId)
        assertEquals(LookCatalog.recipe(FilterPresetId.CLEAR, .43f), controller.freezeForCapture())
        controller.publishAlignedLooks(listOf(trial.copy(presetId = FilterPresetId.WARM_LIGHT)))
        assertEquals(trial.presetId, controller.freezeForCapture().presetId)
        assertEquals(listOf(FilterPresetId.NATURAL, FilterPresetId.WARM_LIGHT, FilterPresetId.CLEAR),
            controller.currentState().liveFilmChoices)
        controller.selectPreset(FilterPresetId.NATURAL)
        assertTrue(controller.freezeForCapture().isNoOp)
    }

    @Test fun acceptedTrialNeverOverridesTappedOriginalOrManualStrength() {
        val controller = FilterController { now }
        val trial = recommendations().first().copy(strength = .70f)
        controller.publishAlignedLooks(listOf(trial))
        controller.selectPreset(FilterPresetId.NATURAL)
        controller.publishAlignedLooks(listOf(trial))
        assertTrue(controller.freezeForCapture().isNoOp)
        assertTrue(controller.currentState().userLocked)
        controller.selectPreset(FilterPresetId.CLEAR)
        controller.setIntensity(.22f)
        controller.clearAlignedLooks()
        controller.publishAlignedLooks(listOf(trial.copy(strength = .94f)))
        assertEquals(.22f, controller.freezeForCapture().intensity, 0f)
        assertEquals(.94f, controller.currentState().recommendations.single().strength!!, 0f)
    }

    @Test fun selectionAndShutterUseTheActualTrialStrength() {
        val controller = FilterController { now }
        val trial = recommendations().first().copy(strength = .65f)
        controller.selectPreset(FilterPresetId.MONO)
        controller.setIntensity(.23f)
        controller.submitRecommendations(listOf(trial), allowAutoSwitch = false)
        val card = controller.currentState().recipeFor(trial.presetId, .23f)
        controller.selectPreset(trial.presetId)
        val frozen = controller.freezeForCapture()
        assertEquals(card, frozen)
        assertEquals(.65f, frozen.intensity, 0f)
        assertTrue(frozen.useColorMatrix)
        controller.setIntensity(.34f)
        assertTrue(controller.freezeForCapture().useColorMatrix)
        assertEquals(.65f, frozen.intensity, 0f)
        val restored = FilterController { now }
        restored.restoreRecipe(frozen.presetId, frozen.intensity, frozen.useColorMatrix)
        assertEquals(frozen, restored.freezeForCapture())
    }

    @Test fun lateSamePresetSuggestionDoesNotResetAnAdjustedCardOrCapture() {
        val controller = FilterController { now }
        controller.selectPreset(FilterPresetId.CLEAR)
        controller.setIntensity(.28f)
        controller.submitRecommendations(listOf(recommendations().first().copy(strength = .91f)), false)
        assertEquals(.28f, controller.currentState().selectionRecipe(FilterPresetId.CLEAR).intensity, 0f)
        assertEquals(.28f, controller.freezeForCapture().intensity, 0f)
    }

    @Test fun legacyProcessStatePreservesTheOldRenderContract() {
        val controller = FilterController { now }
        controller.setRendererState("gpu_lut_srgb")
        controller.restoreRecipe(FilterPresetId.NEGATIVE_FILM, .45f, useColorMatrix = false, version = 1)
        assertEquals(FilterCatalog.recipe(FilterPresetId.NEGATIVE_FILM, .45f), controller.freezeForCapture())
        controller.selectPreset(FilterPresetId.CLEAR)
        assertEquals(LookCatalog.RECIPE_VERSION, controller.freezeForCapture().version)
    }

    @Test fun startsManualAndNatural() {
        val controller = FilterController { now }
        assertEquals(FilterMode.MANUAL, controller.currentState().mode)
        assertEquals(FilterPresetId.NATURAL, controller.currentState().recipe.presetId)
        assertFalse(controller.currentState().userLocked)
    }

    @Test fun deviceCardMatchesTappedRecipeFromOriginalAndFromAdjustedLook() {
        val controller = FilterController { now }
        controller.submitRecommendations(recommendations(), allowAutoSwitch = false)
        val fromOriginal = controller.currentState().selectionRecipe(FilterPresetId.CLEAR)
        controller.selectPreset(FilterPresetId.CLEAR)
        assertEquals(fromOriginal, controller.freezeForCapture())
        controller.setIntensity(.34f)
        val adjusted = controller.currentState().selectionRecipe(FilterPresetId.CLEAR)
        assertEquals(.34f, adjusted.intensity, 0f)
        val anotherCard = controller.currentState().selectionRecipe(FilterPresetId.MONO)
        controller.selectPreset(FilterPresetId.MONO)
        assertEquals(anotherCard, controller.freezeForCapture())
        assertEquals(.34f, anotherCard.intensity, 0f)
    }

    @Test fun cameraRendererFallbackPreservesManualStrengthAndMatchesShutter() {
        val controller = FilterController { now }
        controller.setRendererState("gpu_lut_srgb")
        controller.selectPreset(FilterPresetId.MONO)
        controller.setIntensity(.33f)
        assertTrue(controller.freezeForCapture().useColorMatrix)
        controller.setRendererState("color_matrix", "gpu unavailable")
        val recipe = controller.freezeForCapture()
        assertTrue(recipe.useColorMatrix)
        assertEquals(.33f, recipe.intensity, 0f)
        assertEquals(recipe, controller.currentState().selectionRecipe(FilterPresetId.MONO))
        assertTrue(controller.currentState().selectionRecipe(FilterPresetId.WARM_LIGHT).useColorMatrix)
        controller.selectPreset(FilterPresetId.NATURAL)
        assertTrue(controller.freezeForCapture().isNoOp)
    }

    @Test fun manualSelectionCannotBeOverriddenByRecommendations() {
        val controller = FilterController { now }
        controller.setMode(FilterMode.AUTO)
        controller.selectPreset(FilterPresetId.MONO)
        repeat(20) { now += 1000; controller.submitRecommendations(recommendations()) }
        assertTrue(controller.currentState().userLocked)
        assertEquals(FilterPresetId.MONO, controller.currentState().recipe.presetId)
        assertEquals(2, controller.currentState().recommendations.size)
        assertEquals(FilterSelectionSource.USER, controller.currentState().selectionSource)
    }

    @Test fun explicitAutoUnlocksAndStableRecommendationsCanChangeRecipe() {
        val controller = FilterController { now }
        controller.selectPreset(FilterPresetId.MONO)
        controller.setMode(FilterMode.AUTO)
        assertFalse(controller.currentState().userLocked)
        repeat(5) { now += 1000; controller.submitRecommendations(recommendations()) }
        assertEquals(FilterPresetId.CLEAR, controller.currentState().recipe.presetId)
        assertEquals(FilterSelectionSource.AUTO_RECOMMENDATION, controller.currentState().selectionSource)
    }

    @Test fun shutterSnapshotSurvivesSelectionIntensityAndRecommendationChanges() {
        val controller = FilterController { now }
        controller.selectPreset(FilterPresetId.WARM_LIGHT)
        controller.setIntensity(.3f)
        val frozen = controller.freezeForCapture()
        controller.selectPreset(FilterPresetId.MONO)
        controller.setIntensity(1f)
        controller.setMode(FilterMode.AUTO)
        repeat(10) { now += 1000; controller.submitRecommendations(recommendations()) }
        assertEquals(FilterPresetId.WARM_LIGHT, frozen.presetId)
        assertEquals(.3f, frozen.intensity, 0f)
    }

    @Test fun blockedUpdatesStillRefreshCandidatesButNeedThreeFreshWinsAfterUnblock() {
        val controller = FilterController { now }
        controller.setMode(FilterMode.AUTO)
        repeat(10) { now += 1000; controller.submitRecommendations(recommendations(), false) }
        assertEquals(FilterPresetId.NATURAL, controller.currentState().recipe.presetId)
        assertEquals(FilterPresetId.CLEAR, controller.currentState().recommendations.first().presetId)
        repeat(2) { now += 1000; controller.submitRecommendations(recommendations()) }
        assertEquals(FilterPresetId.NATURAL, controller.currentState().recipe.presetId)
        now += 1000; controller.submitRecommendations(recommendations())
        assertEquals(FilterPresetId.CLEAR, controller.currentState().recipe.presetId)
    }

    @Test fun intensityAdjustmentEntersUserLockAndIgnoresInvalidCandidates() {
        val controller = FilterController { now }
        controller.setMode(FilterMode.AUTO)
        controller.setIntensity(.6f)
        assertTrue(controller.currentState().userLocked)
        val invalid = FilterRecommendation(FilterPresetId.CLEAR, Float.NaN, 1f, "invalid", createdAtMs = now)
        controller.submitRecommendations(listOf(invalid))
        assertTrue(controller.currentState().recommendations.isEmpty())
    }

    @Test fun staleOrFutureRecommendationsCannotChangeRecipe() {
        val controller = FilterController { now }
        controller.setMode(FilterMode.AUTO)
        val old = recommendations()
        now = 10000
        repeat(10) { controller.submitRecommendations(old) }
        assertTrue(controller.currentState().recommendations.isEmpty())
        assertEquals(FilterPresetId.NATURAL, controller.currentState().recipe.presetId)
    }
}
