package com.example.ai_camera.guidance

import org.junit.Assert.*
import org.junit.Test

class PoseObservationTest {
    private val box = NormalizedBox(.1f, .1f, .9f, .9f)
    private val person = DetectedObject("person", .95f, box)
    private val state = GuidanceState(GuidancePhase.READY, person, null, null, 1f, 1f,
        targetOrigin = TargetOrigin.USER_OBJECT, observedAtMs = 100, trackId = 8)
    private fun measure(nose: GuidePoint = GuidePoint(.5f, .41f), rightY: Float = .55f) =
        PoseObservation.measure(8, 100, box, 300, 400, nose,
            GuidePoint(.35f, .55f), GuidePoint(.65f, rightY), GuidePoint(.45f, .35f), GuidePoint(.55f, .35f))

    @Test fun shoulderCuePrecedesHeadAndCompletesAfterMeasuredTurn() {
        assertEquals(PoseCue.SHOULDERS, measure(rightY = .64f)!!.cue)
        assertEquals(PoseCue.HEAD, measure()!!.cue)
        assertNull(measure(GuidePoint(.54f, .41f))!!.cue)
        assertNull(measure(GuidePoint(.95f, .41f)))
    }

    @Test fun staleOtherAndAutomaticTargetsDoNotReceiveAPoseCue() {
        val pose = measure()!!
        assertTrue(pose.matches(state, 300))
        assertFalse(pose.matches(state, 950))
        assertFalse(pose.matches(state.copy(trackId = 9), 300))
        assertFalse(pose.matches(state.copy(targetOrigin = TargetOrigin.AUTOMATIC), 300))
        assertFalse(pose.matches(state.copy(target = person.copy(label = "cup")), 300))
        assertFalse(pose.matches(state.copy(target = person.copy(box = NormalizedBox(0f, 0f, .2f, .2f))), 300))
    }

    @Test fun poseIsOneInstructionAfterLevelPositionAndZoom() {
        val pose = measure()!!
        val level = GuidePresentationController()
        assertEquals(GuideVisualPhase.ANALYZING, level.present(state, null, 100, pose = pose, rollDegrees = 8f).phase)
        assertEquals(GuideVisualPhase.LEVEL, level.present(state.copy(observedAtMs = 420), null, 420, pose = pose, rollDegrees = 8f).phase)
        assertEquals(GuideVisualPhase.ZOOM, GuidePresentationController().present(state.copy(phase = GuidancePhase.ZOOMING, recommendedZoom = 2f),
            null, 100, pose = pose).phase)
        val move = state.copy(target = person.copy(box = NormalizedBox(.5f, .1f, .9f, .9f)))
        assertEquals(GuideVisualPhase.ALIGN, GuidePresentationController().present(move, null, 100, pose = pose).phase)
        val presenter = GuidePresentationController()
        assertEquals(GuideVisualPhase.POSE, presenter.present(state, null, 100, pose = pose).phase)
        val corrected = measure(GuidePoint(.54f, .41f))
        assertEquals(GuideVisualPhase.POSE, presenter.present(state.copy(observedAtMs = 300), null, 300, pose = corrected).phase)
        assertEquals(GuideVisualPhase.HOLD_STILL, presenter.present(state.copy(observedAtMs = 610), null, 610, pose = corrected).phase)
    }
}
