package com.example.ai_camera.guidance

import org.junit.Assert.*
import org.junit.Test

class CompositionAdviceControllerTest {
    private val target = DetectedObject("cup", .99f, NormalizedBox(.4f, .4f, .6f, .6f))
    private fun state(time: Long = 100L) = GuidanceState(GuidancePhase.ZOOMING, target, null, null, 4.5f, 1f,
        trackId = 7L, observedAtMs = time)
    private fun advice(time: Long, action: CompositionAction = CompositionAction.MOVE,
                       direction: MoveDirection? = MoveDirection.LEFT, confidence: Float = .9f) =
        CompositionAdvice(action, 2f, direction, null, confidence, time, 7L)

    @Test fun noFreshModelAdviceKeepsCurrentFramingInsteadOfApplyingGeometricZoom() {
        val controller = CompositionAdviceController()
        for (input in listOf(null, advice(0), advice(1000, confidence = .5f), advice(1001))) {
            val result = controller.reduce(state(1000), input, 1000)!!
            assertEquals(GuidancePhase.READY, result.phase)
            assertEquals(1f, result.recommendedZoom, 0f)
            assertNull(result.horizontal)
        }
    }
    @Test fun slowScorerAllowsBoundedZoomForExplicitSmallCenteredObjectOnlyAfterFreshEvidence() {
        val controller = CompositionAdviceController()
        val analysis = CompositionAnalyzer().analyze(target.box, 1f, 1f, 1.5f)
        val selected = state().copy(targetOrigin = TargetOrigin.USER_OBJECT, observedAtMs = 100,
            compositionAnalysis = analysis)
        assertEquals(GuidancePhase.READY, controller.reduce(selected, null, 100)!!.phase)
        assertEquals(GuidancePhase.READY, controller.reduce(selected, null, 410)!!.phase)
        val zoom = controller.reduce(selected.copy(observedAtMs = 420), null, 420)!!
        assertEquals(GuidancePhase.ZOOMING, zoom.phase)
        assertEquals(1.5f, zoom.recommendedZoom, .001f)
        assertEquals(GuideSource.SUBJECT_FRAMING, GuidePresentationController().present(zoom, null, 420).source)
        val modelKeep = advice(460, CompositionAction.KEEP, null)
        assertEquals(GuidancePhase.READY, controller.reduce(selected.copy(observedAtMs = 460), modelKeep, 460)!!.phase)
        assertEquals(GuidancePhase.READY, controller.reduce(selected.copy(observedAtMs = 1800), null, 1800)!!.phase)
    }

    @Test fun newActionNeedsTwoModelObservationsAndAStableWindow() {
        val controller = CompositionAdviceController()
        assertEquals(GuidancePhase.READY, controller.reduce(state(), advice(100), 100)!!.phase)
        assertEquals(GuidancePhase.READY, controller.reduce(state(), advice(100), 400)!!.phase)
        val confirmed = controller.reduce(state(), advice(400), 400)!!
        assertEquals(GuidancePhase.CENTERING, confirmed.phase)
        assertEquals(MoveDirection.LEFT, confirmed.horizontal)
    }
    @Test fun reversalWithdrawsOldArrowImmediatelyAndRestartsTheWindow() {
        val controller = CompositionAdviceController()
        controller.reduce(state(), advice(100), 100)
        controller.reduce(state(), advice(400), 400)
        val reversing = controller.reduce(state(), advice(500, direction = MoveDirection.RIGHT), 500)!!
        assertNull(reversing.horizontal)
        assertEquals(GuidancePhase.READY, reversing.phase)
        assertNull(controller.reduce(state(), advice(700, direction = MoveDirection.RIGHT), 700)!!.horizontal)
        assertEquals(MoveDirection.RIGHT,
            controller.reduce(state(), advice(800, direction = MoveDirection.RIGHT), 800)!!.horizontal)
    }
    @Test fun zoomGateAndUncertainIdentityWithdrawAllActions() {
        val controller = CompositionAdviceController()
        controller.reduce(state(), advice(100), 100)
        val blocked = controller.reduce(state(), advice(400), 400, zoomBlocked = true)!!
        assertNull(blocked.horizontal)
        assertEquals(1f, blocked.recommendedZoom, 0f)
        val uncertain = controller.reduce(state().copy(trackingStatus = TrackingStatus.RECOVERING), advice(500), 500)!!
        assertEquals(TrackingStatus.RECOVERING, uncertain.trackingStatus)
        assertNull(uncertain.horizontal)
        val wrongTrack = controller.reduce(state(600), advice(600).copy(trackId = 8), 600)!!
        assertEquals(GuidancePhase.READY, wrongTrack.phase)
    }
    @Test fun tinyZoomChangesStayInKeepAndLargeRecommendationsAreRateLimited() {
        val controller = CompositionAdviceController()
        val tiny = advice(100, CompositionAction.ZOOM, null).copy(recommendedZoom = 1.06f)
        assertEquals(GuidancePhase.READY, controller.reduce(state(), tiny, 100)!!.phase)
        controller.reduce(state(), advice(200, CompositionAction.ZOOM, null), 200)
        controller.reduce(state(), advice(500, CompositionAction.ZOOM, null), 500)
        val next = controller.reduce(state(1000), advice(1000, CompositionAction.ZOOM, null), 1000)!!
        assertEquals(GuidancePhase.ZOOMING, next.phase)
        assertTrue(next.recommendedZoom > 1.08f && next.recommendedZoom < 1.2f)
    }

    @Test fun selectedSubjectStillGetsAlignmentWhenModelsAreMissingOrKeep() {
        for (model in listOf<CompositionAdvice?>(null, advice(400, CompositionAction.KEEP, null))) {
            val controller = CompositionAdviceController()
            val selected = state().copy(target = target.copy(box = NormalizedBox(.65f, .4f, .85f, .6f)),
                targetOrigin = TargetOrigin.USER_REGION, observedAtMs = 400)
            assertNull(controller.reduce(selected, model, 400)!!.horizontal)
            // UI redraws of the same source frame do not confirm movement.
            assertNull(controller.reduce(selected, model, 600)!!.horizontal)
            val result = controller.reduce(selected.copy(observedAtMs = 620), model, 620)!!
            assertEquals(GuidancePhase.CENTERING, result.phase)
            assertEquals(MoveDirection.RIGHT, result.horizontal)
            assertNull(result.vertical)
            assertNull(result.targetFrame)
            assertEquals(1f, result.recommendedZoom, 0f)
        }
    }

    @Test fun basicAlignmentKeepsBothOffsetsAtTheCurrentZoom() {
        val controller = CompositionAdviceController()
        val selected = state().copy(target = target.copy(box = NormalizedBox(.68f, .1f, .88f, .3f)), observedAtMs = 100)
        controller.reduce(selected, null, 100)
        val result = controller.reduce(selected.copy(observedAtMs = 300), null, 300)!!
        assertEquals(MoveDirection.RIGHT, result.horizontal)
        assertEquals(MoveDirection.UP, result.vertical)
        assertEquals(1f, result.recommendedZoom, 0f)
    }

    @Test fun staleOrUncertainTargetCannotReceiveBasicAlignment() {
        val selected = state().copy(target = target.copy(box = NormalizedBox(.65f, .4f, .85f, .6f)), observedAtMs = 100)
        for (input in listOf(selected, selected.copy(observedAtMs = 950, identityUncertainty = "awaiting_appearance"))) {
            val controller = CompositionAdviceController()
            val result = controller.reduce(input, null, 1000)!!
            assertEquals(GuidancePhase.SEARCHING, result.phase)
            assertNull(result.horizontal)
            assertNull(result.targetFrame)
        }
    }

    @Test fun diagonalPanKeepsBothComponentsUntilTheTargetReachesTheirCoordinate() {
        for (learned in listOf(false, true)) {
            val controller = CompositionAdviceController()
            fun frame(x: Float, y: Float, time: Long): GuidanceState {
                val box = NormalizedBox(x - .05f, y - .05f, x + .05f, y + .05f)
                val selected = state().copy(target = target.copy(box = box), observedAtMs = time)
                val model = if (learned) advice(time, direction = MoveDirection.RIGHT.takeIf { x > .525f })
                    .copy(window = box, vertical = MoveDirection.DOWN) else null
                return controller.reduce(selected, model, time)!!
            }
            for (i in 0..9) {
                val x = if (i % 2 == 0) .705f else .695f
                val result = frame(x, .70f, 100L + i * 80L)
                if (i >= 4) {
                    assertEquals(MoveDirection.RIGHT, result.horizontal)
                    assertEquals(MoveDirection.DOWN, result.vertical)
                }
            }
            val next = frame(.51f, .70f, 900)
            assertNull(next.horizontal)
            assertEquals(MoveDirection.DOWN, next.vertical)
        }
    }

    @Test fun delayedDeliveryOfAdjacentSourceFramesCannotConfirmAChange() {
        val controller = CompositionAdviceController()
        controller.reduce(state(), advice(100), 100)
        val delayed = controller.reduce(state(), advice(110), 460)!!
        assertNull(delayed.horizontal)
        assertEquals(MoveDirection.LEFT, controller.reduce(state(), advice(400), 470)!!.horizontal)
    }

    @Test fun confirmedModelWindowSurvivesOneMissingScoreButExpires() {
        val controller = CompositionAdviceController()
        val crop = NormalizedBox(0f, .1f, .8f, .9f)
        val proposal = advice(100).copy(window = crop, referenceSubject = target.box)
        controller.reduce(state(), proposal, 100)
        assertEquals(GuidancePhase.CENTERING,
            controller.reduce(state(), proposal.copy(timestampMs = 400), 400)!!.phase)
        val missed = controller.reduce(state(1500), null, 1500)!!
        assertEquals(MoveDirection.LEFT, missed.horizontal)
        assertEquals(crop, missed.targetFrame)
        val expired = controller.reduce(state(2300), null, 2300)!!
        assertNull(expired.horizontal)
        assertNull(expired.targetFrame)
    }

    @Test fun modelWindowWithdrawsWhenSourceSubjectMovesOrIdentityChanges() {
        for (changed in listOf(state().copy(target = target.copy(box = NormalizedBox(.65f, .4f, .85f, .6f))),
            state().copy(trackId = 8L), state().copy(trackingStatus = TrackingStatus.RECOVERING))) {
            val controller = CompositionAdviceController()
            val proposal = advice(100).copy(window = NormalizedBox(0f, .1f, .8f, .9f), referenceSubject = target.box)
            controller.reduce(state(), proposal, 100)
            controller.reduce(state(), proposal.copy(timestampMs = 400), 400)
            val result = controller.reduce(changed.copy(observedAtMs = 1500), null, 1500)!!
            assertNull(result.horizontal)
            assertNull(result.targetFrame)
            assertEquals(1f, result.recommendedZoom, 0f)
        }
    }

    @Test fun stillFreshModelWindowCannotFollowASubjectThatMovedSinceItsSourceFrame() {
        val controller = CompositionAdviceController()
        val proposal = advice(100).copy(window = NormalizedBox(0f, .1f, .8f, .9f), referenceSubject = target.box)
        controller.reduce(state(), proposal, 100)
        controller.reduce(state(), proposal.copy(timestampMs = 400), 400)
        val moved = state().copy(target = target.copy(box = NormalizedBox(.65f, .4f, .85f, .6f)))
        val result = controller.reduce(moved, proposal.copy(timestampMs = 400), 500)!!
        assertNull(result.targetFrame)
        assertEquals(1f, result.recommendedZoom, 0f)
        assertNotEquals(MoveDirection.LEFT, result.horizontal)
    }
}
