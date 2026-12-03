package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.filter.FilterPresetId
import org.junit.Assert.*
import org.junit.Test

class RuleBasedFilterRecommenderTest {
    private val recommender = RuleBasedFilterRecommender()
    private fun scene() = SceneFeatures(1000, .5f, .15f, .8f, .35f, 0f, .01f, .01f, 0f)

    @Test fun lowContrastLowSaturationRecommendsClear() {
        val result = recommender.recommend(scene().copy(p10Luma = .35f, p90Luma = .65f, meanSaturation = .12f))
        assertEquals(FilterPresetId.CLEAR, result.first().presetId)
        assertEquals(3, result.size)
        assertEquals(3, result.map { it.presetId }.distinct().size)
    }

    @Test fun coldLightRecommendsWarmWithoutWarmingAlreadyWarmScenes() {
        assertEquals(FilterPresetId.WARM_LIGHT, recommender.recommend(scene().copy(warmth = -.25f)).first().presetId)
        assertNotEquals(FilterPresetId.WARM_LIGHT, recommender.recommend(scene().copy(warmth = .3f)).first().presetId)
    }

    @Test fun prominentPeopleAndHighlightsPreferSoftPortrait() {
        val result = recommender.recommend(scene().copy(personAreaRatio = .45f, p90Luma = .99f))
        assertEquals(FilterPresetId.SOFT_PORTRAIT, result.first().presetId)
        assertEquals("PORTRAIT_HIGHLIGHTS", result.first().reasonCode)
    }

    @Test fun noPeopleNeverHasPortraitAsTopOneAcrossSceneModes() {
        SceneMode.entries.forEach { mode ->
            listOf(0f, .2f, .8f).forEach { saturation ->
                assertNotEquals(FilterPresetId.SOFT_PORTRAIT,
                    recommender.recommend(scene().copy(sceneMode = mode, meanSaturation = saturation)).first().presetId)
            }
        }
    }

    @Test fun landscapeLowSaturationPrefersVividAndLargePeoplePenalizeIt() {
        val landscape = scene().copy(sceneMode = SceneMode.LANDSCAPE, meanSaturation = .15f)
        assertEquals(FilterPresetId.VIVID_LANDSCAPE, recommender.recommend(landscape).first().presetId)
        assertEquals(FilterPresetId.SOFT_PORTRAIT, recommender.recommend(landscape.copy(personAreaRatio = .5f)).first().presetId)
    }

    @Test fun severelyClippedOrDarkScenesRemainNatural() {
        assertEquals(FilterPresetId.NATURAL, recommender.recommend(scene().copy(highlightClipRatio = .8f)).first().presetId)
        assertEquals(FilterPresetId.NATURAL, recommender.recommend(scene().copy(shadowClipRatio = .9f)).first().presetId)
    }

    @Test fun veryDarkUnclippedScenesRemainNaturalWithoutContrastEnhancement() {
        val dark = scene().copy(meanLuma = .08f, p10Luma = .06f, p90Luma = .1f,
            meanSaturation = .02f, shadowClipRatio = 0f, highlightClipRatio = 0f)
        val result = recommender.recommend(dark)
        assertEquals(1, result.size)
        assertEquals(FilterPresetId.NATURAL, result.first().presetId)
        assertEquals("UNRELIABLE", result.first().reasonCode)
    }

    @Test fun invalidOrUnstableFeaturesFallBackToNatural() {
        listOf(scene().copy(meanLuma = Float.NaN), scene().copy(warmth = Float.POSITIVE_INFINITY),
            scene().copy(personAreaRatio = -1f), scene().copy(p10Luma = .9f, p90Luma = .1f),
            scene().copy(deviceStable = false), scene().copy(targetReliable = false)).forEach {
            val result = recommender.recommend(it)
            assertEquals(FilterPresetId.NATURAL, result.first().presetId)
            assertEquals("UNRELIABLE", result.first().reasonCode)
        }
    }

    @Test fun monoAndFilmNeverBecomeAutomaticTopOneEvenWithExtremeWeights() {
        val extreme = RuleBasedFilterRecommender(RecommendationWeights(filmBaseline = 10f, monoBaseline = 10f))
        val first = extreme.recommend(scene()).first().presetId
        assertNotEquals(FilterPresetId.MONO, first)
        assertNotEquals(FilterPresetId.SOFT_FILM, first)
    }

    @Test fun scoresAndOrderAreDeterministicAndBounded() {
        val scene = scene()
        val first = recommender.recommend(scene)
        repeat(5) { assertEquals(first, recommender.recommend(scene)) }
        assertTrue(first.all { it.score in 0f..1f && it.confidence in 0f..1f })
    }
}
