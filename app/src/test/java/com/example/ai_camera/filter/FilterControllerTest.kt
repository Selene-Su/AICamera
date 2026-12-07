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

    @Test fun manualPaletteKeepsItsRecipeWhenTheRecommendationChanges() {
        val controller = FilterController { now }
        val warm = recommendations(FilterPresetId.WARM_LIGHT).first().copy(strength = .43f)
        controller.publishAlignedLooks(listOf(warm))
        assertTrue(controller.beginPalette(warm))
        controller.setPalette(.62f, .44f)
        val recommendedEdit = controller.freezeForCapture()
        controller.beginManualPalette()
        assertEquals(recommendedEdit, controller.freezeForCapture())
        controller.setPalette(.78f, .32f)
        controller.setIntensity(.51f)
        val ownEdit = controller.freezeForCapture()
        assertEquals(recommendedEdit, controller.currentState().paletteEdits[warm]?.recipe)
        controller.clearAlignedLooks()
        controller.submitRecommendations(recommendations(FilterPresetId.CLEAR))
        assertEquals(ownEdit, controller.freezeForCapture())
        assertFalse(controller.resumePalette(warm))
        controller.resetPalette()
        assertEquals(LookCatalog.recipe(FilterPresetId.WARM_LIGHT, .43f), controller.freezeForCapture())
    }

    @Test fun enteringAnOfferUsesItsExactStrengthAndReopeningPreservesManualEdits() {
        val controller = FilterController { now }
        controller.selectPreset(FilterPresetId.CLEAR)
        controller.setIntensity(.20f)
        controller.setPalette(.80f, .21f)
        val offer = recommendations().first().copy(strength = .43f)
        controller.publishAlignedLooks(listOf(offer))

        assertTrue(controller.beginPalette(offer))
        assertEquals(LookCatalog.recipe(FilterPresetId.CLEAR, .43f), controller.freezeForCapture())
        controller.setPalette(.68f, .38f)
        controller.setIntensity(.32f)
        val edited = controller.freezeForCapture()
        assertTrue(controller.beginPalette(offer.copy()))
        assertEquals(edited, controller.freezeForCapture())
        controller.resetPalette()
        assertEquals(LookCatalog.recipe(FilterPresetId.CLEAR, .43f), controller.freezeForCapture())
    }

    @Test fun switchingBetweenTwoTappedRecommendationsRestoresEachEdit() {
        val controller = FilterController { now }
        val warm = recommendations(FilterPresetId.WARM_LIGHT).first().copy(strength = .43f)
        val clean = warm.copy(presetId = FilterPresetId.CLEAR, strength = .58f)
        controller.publishAlignedLooks(listOf(warm, clean))
        val warmInitial = LookCatalog.recipe(FilterPresetId.WARM_LIGHT, .43f)
        assertTrue(controller.freezeForCapture().isNoOp)
        assertFalse(controller.resumePalette(warm))
        assertTrue(controller.beginPalette(warm))
        assertTrue(controller.resumePalette(warm))
        assertTrue(controller.currentState().userLocked)
        assertEquals(FilterSelectionSource.USER, controller.currentState().selectionSource)
        assertEquals(warmInitial, controller.freezeForCapture())
        controller.setPalette(.72f, .31f)
        controller.setIntensity(.28f)
        val warmEdit = warmInitial.copy(paletteX = .72f, paletteY = .31f, intensity = .28f)
        assertEquals(warmEdit, controller.freezeForCapture())
        assertTrue(controller.beginPalette(clean))
        val cleanInitial = LookCatalog.recipe(FilterPresetId.CLEAR, .58f)
        assertEquals(cleanInitial, controller.freezeForCapture())
        controller.setPalette(.35f, .68f)
        controller.setIntensity(.76f)
        val cleanEdit = cleanInitial.copy(paletteX = .35f, paletteY = .68f, intensity = .76f)

        assertTrue(controller.beginPalette(warm))
        assertEquals(warmEdit, controller.freezeForCapture())
        controller.resetPalette()
        assertEquals(warmInitial, controller.freezeForCapture())
        assertTrue(controller.beginPalette(clean))
        assertEquals(cleanEdit, controller.freezeForCapture())
        assertTrue(controller.beginPalette(warm))
        assertEquals("Reset replaces the cached edit for this card", warmInitial, controller.freezeForCapture())

        controller.setPalette(.86f, .21f)
        controller.clearAlignedLooks()
        now += 5000L
        val newWarm = warm.copy(createdAtMs = now, strength = .63f)
        controller.publishAlignedLooks(listOf(newWarm))
        assertTrue(controller.beginPalette(newWarm))
        assertEquals(LookCatalog.recipe(FilterPresetId.WARM_LIGHT, .63f), controller.freezeForCapture())
    }

    @Test fun losingAnOfferEndsItsEditSessionEvenWhenTheSamePresetReturns() {
        val controller = FilterController { now }
        val first = recommendations().first().copy(strength = .43f)
        controller.publishAlignedLooks(listOf(first))
        assertTrue(controller.beginPalette(first))
        controller.setPalette(.65f, .36f)
        controller.clearAlignedLooks()
        assertFalse(controller.beginPalette(first))

        now += 3000L
        val next = first.copy(createdAtMs = now, strength = .81f)
        controller.publishAlignedLooks(listOf(next))
        assertFalse(controller.beginPalette(first))
        assertTrue(controller.beginPalette(next))
        assertEquals(LookCatalog.recipe(FilterPresetId.CLEAR, .81f), controller.freezeForCapture())
        controller.setIntensity(.55f)
        controller.resetPalette()
        assertEquals(.81f, controller.freezeForCapture().intensity, 0f)

        controller.setPalette(.7f, .3f)
        controller.clearAlignedLooks()
        controller.publishAlignedLooks(listOf(next.copy()))
        assertTrue(controller.beginPalette(next))
        assertFalse(controller.freezeForCapture().hasPaletteAdjustment)
    }

    @Test fun aDisplayOnlyOriginalAndCloudFallbackCannotStartAPaletteSession() {
        val controller = FilterController { now }
        val (film, original) = recommendations()
        val offer = film.copy(strength = .43f)
        controller.publishAlignedLooks(listOf(offer))
        assertTrue(controller.beginPalette(offer))
        val winningRecipe = controller.freezeForCapture()
        assertEquals(LookCatalog.recipe(FilterPresetId.CLEAR, .43f), winningRecipe)
        assertFalse(controller.beginPalette(original))
        assertEquals(winningRecipe, controller.freezeForCapture())

        val fallback = original.copy(reasonCode = "cloud_original", strength = 0f, confidence = 0f)
        controller.clearAlignedLooks()
        controller.publishAlignedLooks(listOf(fallback))
        assertFalse(controller.beginPalette(fallback))
        assertEquals(winningRecipe, controller.freezeForCapture())

        val selectedOriginal = original.copy(reasonCode = "cloud", strength = 0f, confidence = 1f)
        controller.publishAlignedLooks(listOf(selectedOriginal))
        assertTrue(controller.beginPalette(selectedOriginal))
        assertEquals(LookCatalog.recipe(FilterPresetId.NATURAL), controller.freezeForCapture())
    }

    @Test fun aFullyRejectedNewBatchRemovesThePreviousOffer() {
        val controller = FilterController { now }
        val offer = recommendations().first().copy(strength = .43f)
        controller.publishAlignedLooks(listOf(offer))
        assertTrue(controller.beginPalette(offer))
        now += 3000L
        val invalid = offer.copy(createdAtMs = now, strength = Float.NaN)
        controller.publishAlignedLooks(listOf(offer, invalid))
        assertTrue(controller.currentState().recommendations.isEmpty())
        assertFalse(controller.beginPalette(offer))
    }

    @Test fun paletteKeepsTheSelectedRecommendationAndResetsToItsInitialStrength() {
        val controller = FilterController { now }
        val recommendation = recommendations().first().copy(strength = .43f)
        controller.publishAlignedLooks(listOf(recommendation))
        assertTrue(controller.beginPalette(recommendation))
        controller.setPalette(.83f, .27f)
        controller.setIntensity(.21f)
        val shot = controller.freezeForCapture()
        assertEquals(shot, controller.currentState().selectionRecipe(FilterPresetId.CLEAR))
        controller.clearAlignedLooks()
        controller.publishAlignedLooks(listOf(recommendation.copy(strength = .91f)))
        assertEquals(shot, controller.freezeForCapture())
        controller.resetPalette()
        assertEquals(LookCatalog.recipe(FilterPresetId.CLEAR, .43f), controller.freezeForCapture())
        assertTrue(shot.hasPaletteAdjustment)
    }

    @Test fun gradingOriginalWorksAcrossNeutralAndExplicitZeroUntilReset() {
        val controller = FilterController { now }
        controller.setPalette(.8f, .3f)
        assertEquals(1f, controller.freezeForCapture().intensity, 0f)
        controller.setIntensity(.42f)
        controller.setPalette(.5f, .5f)
        assertTrue(controller.freezeForCapture().isNoOp)
        controller.setPalette(.7f, .3f)
        assertEquals(.42f, controller.freezeForCapture().intensity, 0f)
        controller.setIntensity(0f)
        controller.setPalette(.88f, .2f)
        val zero = controller.freezeForCapture()
        assertTrue(zero.hasPaletteAdjustment)
        assertTrue(zero.isNoOp)
        val resumed = FilterController { now }
        resumed.restoreRecipe(zero.presetId, zero.intensity, zero.useColorMatrix, zero.version,
            zero.paletteX, zero.paletteY, controller.currentState().resetIntensity, controller.currentState().naturalPaletteStrength)
        resumed.setPalette(.2f, .8f)
        assertTrue(resumed.freezeForCapture().isNoOp)
        resumed.resetPalette()
        assertEquals(LookCatalog.recipe(FilterPresetId.NATURAL), resumed.freezeForCapture())
        resumed.setPalette(.2f, .8f)
        assertFalse(resumed.freezeForCapture().isNoOp)
    }

    @Test fun legacyOriginalUsesTheMatrixWhenItsPaletteIsVisibleInMatrixPreview() {
        val controller = FilterController { now }
        controller.restoreRecipe(FilterPresetId.NATURAL, .55f, false, 1, .2f, .8f)
        val shot = controller.freezeForCapture()
        assertTrue(shot.useColorMatrix)
        assertTrue(shot.hasPaletteAdjustment)
        assertFalse(shot.isNoOp)
    }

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
