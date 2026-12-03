package com.example.ai_camera.intelligence

import com.example.ai_camera.guidance.*
import org.junit.Assert.*
import org.junit.Test

class CandidateRankerTest {
    private val keep = FramingCandidate(NormalizedBox(0f, 0f, 1f, 1f), FramingAction.KEEP, 1f, 0f)
    private val crop = FramingCandidate(NormalizedBox(.1f, .1f, .9f, .9f), FramingAction.CENTERED_ZOOM, 1.25f, 0f)
    private val plan = FramingPlan(listOf(keep, crop), keep, 640, 480)
    @Test fun aestheticImprovementAloneCannotRecommendCrop() {
        val r = CandidateRanker().rank(plan, listOf(CandidateAssessment(keep, 5f, 1f),
            CandidateAssessment(crop, 8f, .3f)), 100L, 1L, false, .8f)
        assertEquals(CompositionAction.KEEP, r.advice.action)
    }
    @Test fun similarScoresKeepCurrentFrame() {
        val r = CandidateRanker().rank(plan, listOf(CandidateAssessment(keep, 5f, 1f),
            CandidateAssessment(crop, 5.1f, 1f)), 100L, 1L, false, .8f)
        assertEquals(CompositionAction.KEEP, r.advice.action)
    }
    @Test fun learnedQualityAndSemanticsAllowSafeCandidate() {
        val r = CandidateRanker().rank(plan, listOf(CandidateAssessment(keep, 5f, 1f),
            CandidateAssessment(crop, 6f, .95f)), 100L, 1L, false, .8f)
        assertEquals(CompositionAction.ZOOM, r.advice.action)
        assertEquals(1.25f, r.advice.recommendedZoom, 0f)
        assertEquals(1L, r.advice.trackId)
    }
    @Test fun mixedSceneCanUseCropWhenTheWholeSceneIsRetained() {
        val r = CandidateRanker().rank(plan, listOf(CandidateAssessment(keep, 5f, 1f),
            CandidateAssessment(crop, 7f, 1f)), 100L, 1L, false, .1f)
        assertEquals(CompositionAction.ZOOM, r.advice.action)
    }
    @Test fun mixedSceneRequiresLargerQualityGain() {
        val r = CandidateRanker().rank(plan, listOf(CandidateAssessment(keep, 5f, 1f),
            CandidateAssessment(crop, 5.35f, 1f)), 100L, 1L, false, .1f)
        assertEquals(CompositionAction.KEEP, r.advice.action)
        assertEquals(keep.window, r.advice.window)
    }
    @Test fun environmentStillPreservesSceneWhenQualityImproves() {
        val r = CandidateRanker().rank(plan, listOf(CandidateAssessment(keep, 5f, 1f),
            CandidateAssessment(crop, 8f, .8f)), 100L, 1L, true, .1f)
        assertEquals(CompositionAction.KEEP, r.advice.action)
    }
    @Test fun nonFiniteOrMissingModelOutputsKeepTheOriginalWindow() {
        val ranker = CandidateRanker()
        for (assessments in listOf(listOf(CandidateAssessment(keep, 5f, 1f)),
            listOf(CandidateAssessment(keep, 5f, 1f), CandidateAssessment(crop, Float.NaN, 1f)))) {
            val r = ranker.rank(plan, assessments, 100L, 1L, false, .8f)
            assertEquals(CompositionAction.KEEP, r.advice.action)
            assertEquals(keep.window, r.advice.window)
        }
    }
    @Test fun semanticOverlapAllowsTopLabelChangesButRejectsDisjointScenes() {
        val source = floatArrayOf(.19f, .18f, .17f, .16f, .15f, .15f)
        val swapped = floatArrayOf(.18f, .19f, .17f, .16f, .15f, .15f)
        assertTrue(SceneConsistency.overlap(source, swapped) > .99f)
        assertEquals(0f, SceneConsistency.overlap(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 0f)
        assertEquals(1f, SceneConsistency.overlap(source, source), .0001f)
    }
}
