package com.example.ai_camera.ui

import com.example.ai_camera.guidance.GuidanceEngine
import com.example.ai_camera.guidance.GuidancePhase
import com.example.ai_camera.guidance.MoveDirection
import com.example.ai_camera.guidance.TrackingStatus
import com.example.ai_camera.guidance.FramingAxis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the screen's scenario -> recommendation -> apply -> new detection flow. */
class DemoDetectionSourceTest {
    @Test fun realModeDoesNotInjectASimulatedTarget() {
        val frame = DemoDetectionSource.frame(scenario = 0, timestampMs = 100L)
        assertTrue(frame.objects.isEmpty())
    }

    @Test fun searchingDemoShowsNoTargetOrZoomAction() {
        val state = GuidanceEngine().update(
            DemoDetectionSource.frame(scenario = 1, timestampMs = 100L), 1f, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.SEARCHING, state.phase)
        assertNull(state.target)
        assertNull(state.horizontal)
        assertNull(state.vertical)
        assertEquals(state.currentZoom, state.recommendedZoom, 0f)
    }

    @Test fun leftFramingDemoAsksToPanLeftBeforeOfferingAnyZoomChange() {
        val state = GuidanceEngine().update(
            DemoDetectionSource.frame(scenario = 2, timestampMs = 100L), 1f, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.CENTERING, state.phase)
        assertEquals(MoveDirection.LEFT, state.horizontal)
        assertNull(state.vertical)
        assertNotNull(state.target)
        assertEquals(state.currentZoom, state.recommendedZoom, 0f)
    }

    @Test fun applyingZoomInRecommendationMakesTheSimulatedSubjectReady() {
        val engine = GuidanceEngine()
        val initial = engine.update(
            DemoDetectionSource.frame(3, 100L, zoom = 1f, initialZoom = 1f), 1f, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.ZOOMING, initial.phase)
        assertTrue(initial.recommendedZoom > initial.currentZoom)

        val appliedZoom = initial.recommendedZoom
        engine.onZoomChanged(initial.currentZoom, appliedZoom)
        val afterApply = engine.update(
            DemoDetectionSource.frame(3, 200L, appliedZoom, initialZoom = 1f), appliedZoom, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.READY, afterApply.phase)
        assertEquals(initial.target?.label, afterApply.target?.label)
        assertEquals(appliedZoom, afterApply.recommendedZoom, 0.001f)

        // A subsequent detection must preserve the achieved composition, not zoom again.
        val stable = engine.update(
            DemoDetectionSource.frame(3, 300L, appliedZoom, initialZoom = 1f), appliedZoom, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.READY, stable.phase)
        assertEquals(appliedZoom, stable.recommendedZoom, 0.001f)
    }

    @Test fun applyingZoomOutRecommendationMakesTheSimulatedSubjectReady() {
        val engine = GuidanceEngine()
        // The screen deliberately starts this scenario at 2x so zoom-out is possible.
        val initial = engine.update(
            DemoDetectionSource.frame(4, 100L, zoom = 2f, initialZoom = 2f), 2f, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.ZOOMING, initial.phase)
        assertTrue(initial.recommendedZoom < initial.currentZoom)

        val appliedZoom = initial.recommendedZoom
        engine.onZoomChanged(initial.currentZoom, appliedZoom)
        val afterApply = engine.update(
            DemoDetectionSource.frame(4, 200L, appliedZoom, initialZoom = 2f), appliedZoom, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.READY, afterApply.phase)
        assertEquals(initial.target?.label, afterApply.target?.label)
        assertEquals(appliedZoom, afterApply.recommendedZoom, 0.001f)
    }

    @Test fun readyDemoRequiresNeitherPanningNorZooming() {
        val state = GuidanceEngine().update(
            DemoDetectionSource.frame(5, 100L), 1f, 0.5f, 8f,
        )
        assertEquals(GuidancePhase.READY, state.phase)
        assertNotNull(state.target)
        assertNull(state.horizontal)
        assertNull(state.vertical)
        assertEquals(state.currentZoom, state.recommendedZoom, 0.001f)
    }

    @Test fun lostTargetIsHeldBrieflyThenActuallyReleased() {
        val engine = GuidanceEngine()
        val before = engine.update(DemoDetectionSource.frame(5, 100L), 1f, 0.5f, 8f)
        assertEquals(GuidancePhase.READY, before.phase)
        val lost = engine.update(DemoDetectionSource.frame(6, 200L), 1f, 0.5f, 8f)
        assertEquals(TrackingStatus.RECOVERING, lost.trackingStatus)
        assertEquals(before.target, lost.target)
        assertNull(lost.horizontal)
        assertNull(lost.vertical)
        assertEquals(lost.currentZoom, lost.recommendedZoom, 0f)

        val expired = engine.update(DemoDetectionSource.frame(6, 2000L), 1f, 0.5f, 8f)
        assertEquals(TrackingStatus.SEARCHING, expired.trackingStatus)
        assertEquals(GuidancePhase.SEARCHING, expired.phase)
        assertNull(expired.target)
    }

    @Test fun shortMissDemoRetainsTheSubjectAndRecoversWithoutReselection() {
        val engine = GuidanceEngine()
        val before = engine.update(DemoDetectionSource.frame(5, 100L), 1f, 0.5f, 8f)
        val gap = engine.update(DemoDetectionSource.frame(7, 220L), 1f, 0.5f, 8f)
        assertEquals(TrackingStatus.RECOVERING, gap.trackingStatus)
        assertEquals(before.target, gap.target)
        assertNull(gap.horizontal)
        assertNull(gap.vertical)
        assertEquals(gap.currentZoom, gap.recommendedZoom, 0f)

        val recovered = engine.update(DemoDetectionSource.frame(5, 340L), 1f, 0.5f, 8f)
        assertEquals(TrackingStatus.TRACKING, recovered.trackingStatus)
        assertEquals(GuidancePhase.READY, recovered.phase)
        assertEquals(before.target?.label, recovered.target?.label)
    }

    @Test fun wideLaptopAtCorrectWidthDoesNotShrinkToFillUnrelatedVerticalSpace() {
        val state = GuidanceEngine().update(
            DemoDetectionSource.frame(8, 100L, zoom = 1.4f, initialZoom = 1.4f), 1.4f, 0.5f, 8f,
        )
        assertEquals("laptop", state.target?.label)
        assertEquals(GuidancePhase.READY, state.phase)
        assertEquals(FramingAxis.WIDTH, state.framingAxis)
        assertEquals(1.4f, state.recommendedZoom, 0.001f)
        val reference = assertNotNullAndGet(state.targetFrame)
        assertEquals(0.9f, reference.width, 0.001f)
        assertEquals(0.45f, reference.height, 0.001f)
        assertEquals(0.5f, reference.centerX, 0.001f)
        assertEquals(0.5f, reference.centerY, 0.001f)
    }

    @Test fun resettingWhenSwitchingScenariosAllowsTheNewScenarioImmediately() {
        val engine = GuidanceEngine()
        engine.update(DemoDetectionSource.frame(2, 100L), 1f, 0.5f, 8f)
        engine.reset()
        val next = engine.update(DemoDetectionSource.frame(5, 101L), 1f, 0.5f, 8f)
        assertEquals(GuidancePhase.READY, next.phase)
        assertNotNull(next.target)
    }

    private fun <T : Any> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return checkNotNull(value)
    }
}
