package com.example.ai_camera.guidance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuidancePolicyTest {
    private val analyzer = CompositionAnalyzer(.7f)

    private fun analysis(scale: Float = 1f, centerX: Float = .5f, centerY: Float = .5f): CompositionAnalysis {
        val side = .7f / scale
        return analyzer.analyze(NormalizedBox(centerX - side / 2, centerY - side / 2,
            centerX + side / 2, centerY + side / 2), 1f, .5f, 8f)
    }

    @Test fun firstLargeZoomCorrectionIsImmediateAndExactEntryBoundaryIsAccepted() {
        assertEquals(GuidancePhase.ZOOMING, GuidancePolicy().decide(analysis(1.2f), 100L).phase)
        assertEquals(GuidancePhase.READY, GuidancePolicy().decide(analysis(1.08f), 100L).phase)
        assertEquals(GuidancePhase.ZOOMING, GuidancePolicy().decide(analysis(1.081f), 100L).phase)
    }

    @Test fun readyRetainsTheEightToTwelvePercentBandButZoomingMustReenterEightPercent() {
        val policy = GuidancePolicy()
        assertEquals(GuidancePhase.READY, policy.decide(analysis(), 100L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.12f), 200L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.12f), 800L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.13f), 900L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.13f), 1200L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.10f), 1300L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.08f), 1400L).phase)
    }

    @Test fun newZoomActionRequiresTheFullContinuousDeviationDuration() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 200L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 499L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.2f), 500L).phase)
    }

    @Test fun returningToTheDeadBandCancelsPendingDeviation() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        policy.decide(analysis(1.2f), 200L)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.1f), 400L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 500L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 799L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.2f), 800L).phase)
    }

    @Test fun oppositeZoomDirectionStartsANewDeviationWindow() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        policy.decide(analysis(1.2f), 200L)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(.8f), 400L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(.8f), 699L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(.8f), 700L).phase)
    }

    @Test fun missingObservationDoesNotCountRecoveryTimeAsContinuousDeviation() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        policy.decide(analysis(1.2f), 200L)
        policy.onObservationUnavailable()
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 600L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 899L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.2f), 900L).phase)
    }

    @Test fun longGapRestartsDeviationInsteadOfIssuingAnActionFromSparseFrames() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        policy.decide(analysis(1.2f), 200L)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 801L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 1100L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.2f), 1101L).phase)
    }

    @Test fun leavingCenterClearsThePendingZoomActionAndPrioritizesOnlyRequiredAxes() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        policy.decide(analysis(1.2f), 200L)
        val moving = policy.decide(analysis(1.2f, centerX = .54f, centerY = .61f), 400L)
        assertEquals(GuidancePhase.CENTERING, moving.phase)
        assertNull(moving.horizontal)
        assertEquals(MoveDirection.DOWN, moving.vertical)
        assertEquals(1f, moving.recommendedZoom, 0f)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(1.2f), 500L).phase)
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.2f), 800L).phase)
    }

    @Test fun centerEntryAndExitBoundariesRemainDistinct() {
        val policy = GuidancePolicy()
        assertEquals(GuidancePhase.READY, policy.decide(analysis(centerX = .55f), 100L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(centerX = .58f), 200L).phase)
        assertEquals(GuidancePhase.CENTERING, policy.decide(analysis(centerX = .581f), 300L).phase)
        assertEquals(GuidancePhase.CENTERING, policy.decide(analysis(centerX = .57f), 400L).phase)
        assertEquals(GuidancePhase.READY, policy.decide(analysis(centerX = .55f), 500L).phase)
    }

    @Test fun resetDoesNotRetainReadyOrPendingActionsForANewSubject() {
        val policy = GuidancePolicy()
        policy.decide(analysis(), 100L)
        policy.decide(analysis(1.2f), 200L)
        policy.reset()
        assertEquals(GuidancePhase.ZOOMING, policy.decide(analysis(1.2f), 1L).phase)
    }
}
