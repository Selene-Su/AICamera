package com.example.ai_camera.guidance

import org.junit.Assert.*
import org.junit.Test

class GuidePresentationControllerTest {
    private val subject = DetectedObject("region", .9f, NormalizedBox(.65f, .3f, .85f, .6f))
    private fun state(time: Long = 100) = GuidanceState(GuidancePhase.READY, subject, null, null, 1f, 1f,
        targetOrigin = TargetOrigin.USER_REGION, trackId = 7, observedAtMs = time, targetMemoryReady = true)

    @Test fun deviceModeKeepsOffCenterSubjectInPlaceWhileWaitingForFramingAdvice() {
        val controller = CompositionAdviceController()
        val guide = GuidePresentationController()
        for (time in listOf(100L, 300L, 500L, 700L)) {
            val reduced = checkNotNull(controller.reduce(state(time), null, time, keepSubjectPlacement = true))
            assertNull(reduced.horizontal)
            assertNull(reduced.vertical)
            val view = guide.present(reduced, null, time, keepSubjectPlacement = true)
            assertNotEquals(GuideVisualPhase.ALIGN, view.phase)
            assertEquals(subject.box, view.subjectBox)
            assertEquals(GuidePoint(.5f, .5f), view.destination)
        }
    }

    @Test fun regionAlignmentHasRingAndReticleEvenWithoutAestheticModels() {
        val guide = GuidePresentationController().present(state(), null, 100, environment = true)
        assertEquals(GuideVisualPhase.ALIGN, guide.phase)
        assertEquals(GuidePoint(.5f, .5f), guide.reticle)
        assertEquals(.75f, guide.destination!!.x, .00001f)
        assertEquals(.45f, guide.destination.y, .00001f)
        assertEquals(GuideSource.USER_ALIGNMENT, guide.source)
        assertEquals("请对准彩色圆环", guide.message)
        assertEquals("向右上移动手机，让白点与彩环重合", guide.detail)
        assertNull(guide.cropFrame)
        assertFalse(guide.uncertain)
    }

    @Test fun readyRequiresContinuousObservedAlignmentAndNeverAdvancesOnARedraw() {
        val centered = state().copy(target = subject.copy(box = NormalizedBox(.4f, .4f, .6f, .6f)))
        val presenter = GuidePresentationController()
        assertEquals(GuideVisualPhase.HOLD_STILL, presenter.present(centered, null, 100).phase)
        assertEquals(GuideVisualPhase.HOLD_STILL, presenter.present(centered, null, 560).phase)
        val guide = presenter.present(centered.copy(observedAtMs = 560), null, 560)
        assertEquals(GuideVisualPhase.ALIGNED, guide.phase)
        assertEquals("已对齐，可以拍摄", guide.message)
        assertEquals(GuideVisualPhase.HOLD_STILL, presenter.present(centered.copy(observedAtMs = 1400), null, 1400).phase)
    }

    @Test fun textureFailureClearsOnRetapAndRegionConfirmationUsesIndependentObservations() {
        val presenter = GuidePresentationController()
        assertEquals(GuideVisualPhase.SELECT_TARGET, presenter.present(null, null, 100).phase)
        presenter.regionTrackingFailed(insufficientTexture = true)
        val failed = presenter.present(null, null, 200)
        assertEquals(GuideVisualPhase.SUBJECT_MISSED, failed.phase)
        assertTrue(failed.message.contains("纹理"))
        presenter.selectionStarted()
        val pending = state(230).copy(trackingStatus = TrackingStatus.RECOVERING, targetMemoryReady = false)
        val selecting = presenter.present(pending, null, 230)
        assertEquals(subject.box, selecting.subjectBox)
        assertTrue(selecting.uncertain)
        assertEquals("已选取区域，正在确认能否跟随", selecting.message)
        val analyzing = presenter.present(state(250), null, 250)
        assertEquals(GuideVisualPhase.ANALYZING, analyzing.phase)
        assertEquals(subject.box, analyzing.subjectBox)
        assertEquals("已跟住所选区域，正在计算构图", analyzing.message)
        assertEquals(GuideVisualPhase.ANALYZING, presenter.present(state(250), null, 280).phase)
        assertEquals(GuideVisualPhase.ALIGN, presenter.present(state(320), null, 320).phase)
        assertEquals(GuideVisualPhase.ALIGN, presenter.present(state(330), null, 330).phase)
        assertEquals(GuideVisualPhase.OFF, presenter.present(state(330), null, 330, aiEnabled = false).phase)
        assertEquals(GuideVisualPhase.SELECT_TARGET, presenter.present(null, null, 330).phase)
    }

    @Test fun sensorLevelHasPriorityOverZoomAndZoomCropMatchesTheActionableRatio() {
        val presenter = GuidePresentationController()
        val zooming = state().copy(phase = GuidancePhase.ZOOMING, recommendedZoom = 2f)
        assertEquals(GuideVisualPhase.ANALYZING, presenter.present(zooming, null, 100, rollDegrees = 9f).phase)
        assertEquals(GuideVisualPhase.ANALYZING, presenter.present(zooming, null, 420, rollDegrees = 9f).phase)
        val tilted = presenter.present(zooming.copy(observedAtMs = 430), null, 430, rollDegrees = 9f)
        assertEquals(GuideVisualPhase.LEVEL, tilted.phase)
        assertNull(tilted.recommendedZoom)
        assertNull(tilted.cropFrame)
        assertEquals("轻轻转动手机，让两条水平线重合", tilted.message)
        assertEquals(GuideVisualPhase.LEVEL, presenter.present(zooming.copy(observedAtMs = 540), null, 540, rollDegrees = 0f).phase)
        val zoom = presenter.present(zooming.copy(observedAtMs = 850), null, 850, rollDegrees = 0f)
        assertEquals(GuideVisualPhase.ZOOM, zoom.phase)
        assertEquals(2f, zoom.recommendedZoom)
        assertEquals(NormalizedBox(.25f, .25f, .75f, .75f), zoom.cropFrame)
    }

    @Test fun levelIgnoresHandTremorAndChangesOnlyAfterFreshSustainedMeasurements() {
        val presenter = GuidePresentationController()
        fun frame(observed: Long, roll: Float?, now: Long = observed) = presenter.present(state(observed).copy(
            target = subject.copy(box = NormalizedBox(.4f, .4f, .6f, .6f))), null, now, rollDegrees = roll).phase
        assertEquals(GuideVisualPhase.HOLD_STILL, frame(100, 2f))
        assertEquals(GuideVisualPhase.ALIGNED, frame(570, -3.4f))
        for ((t, roll) in listOf(710L to 5.8f, 860L to 3.8f, 1020L to -5.6f, 1120L to -4f))
            assertEquals(GuideVisualPhase.ALIGNED, frame(t, roll))
        assertEquals(GuideVisualPhase.ALIGNED, frame(1200, 7f))
        assertEquals(GuideVisualPhase.ALIGNED, frame(1200, 7f, now = 1750))
        assertEquals(GuideVisualPhase.LEVEL, frame(1750, 7f))
        assertEquals(GuideVisualPhase.LEVEL, frame(1900, 4f))
        assertEquals(GuideVisualPhase.LEVEL, frame(2000, 2.2f))
        assertEquals(GuideVisualPhase.LEVEL, frame(2130, 3f))
        assertEquals(GuideVisualPhase.LEVEL, frame(2200, 1.8f))
        assertEquals(GuideVisualPhase.HOLD_STILL, frame(2510, 1f))
        assertEquals(GuideVisualPhase.ALIGNED, frame(2980, 1.5f))
        assertEquals(GuideVisualPhase.ALIGNED, frame(3100, 6.8f))
        assertEquals(GuideVisualPhase.LEVEL, frame(3620, 7f))
        assertEquals(GuideVisualPhase.HOLD_STILL, frame(3630, null))
    }

    @Test fun diagonalPanShowsBothOffsetsOnEveryFrameUntilTheReticleMeetsTheRing() {
        val presenter = GuidePresentationController()
        fun frame(t: Long, dx: Float, dy: Float, roll: Float = 0f) = presenter.present(
            state(t).copy(target = subject.copy(box = NormalizedBox(.4f + dx, .4f + dy, .6f + dx, .6f + dy))),
            null, t, rollDegrees = roll)
        fun ring(guide: GuidancePresentation, x: Float, y: Float) {
            assertEquals(GuideVisualPhase.ALIGN, guide.phase)
            assertEquals("请对准彩色圆环", guide.message)
            assertEquals(x, guide.destination!!.x, .0001f)
            assertEquals(y, guide.destination.y, .0001f)
        }
        val first = frame(100, .2f, .19f)
        ring(first, .7f, .69f)
        assertEquals("向右下移动手机，让白点与彩环重合", first.detail)
        ring(frame(330, .11f, .12f, 7f), .61f, .62f)
        ring(frame(650, -.045f, -.045f, 6.8f), .455f, .455f)
        // Each individual offset is small; their radial distance still warrants alignment.
        ring(frame(750, .04f, .04f), .54f, .54f)
        // Even as the hold step is being confirmed, the ring closes the remaining distance.
        ring(frame(830, .02f, .015f), .52f, .515f)
        ring(frame(1010, .005f, .004f), .505f, .504f)
        assertEquals(GuideVisualPhase.HOLD_STILL, frame(1150, 0f, 0f).phase)
        assertEquals(GuideVisualPhase.ALIGNED, frame(1650, 0f, 0f).phase)
    }

    @Test fun modelReframeUsesBothCoordinatesOfTheConfirmedCrop() {
        val crop = NormalizedBox(.18f, .165f, .85f, .86f)
        val current = state().copy(phase = GuidancePhase.CENTERING, targetFrame = crop, horizontal = MoveDirection.RIGHT)
        val guide = GuidePresentationController().present(current, null, 100)
        assertEquals(GuideVisualPhase.ALIGN, guide.phase)
        assertEquals(GuideSource.MODEL_FRAMING, guide.source)
        assertEquals(GuidePoint(crop.centerX, crop.centerY), guide.destination)
        assertEquals("让白点与彩环重合", guide.detail)
    }

    @Test fun transientZoomWithdrawalRemovesTheWrittenRatioUntilAValidActionReturns() {
        val presenter = GuidePresentationController()
        val zoom = state().copy(phase = GuidancePhase.ZOOMING, recommendedZoom = 2f)
        assertEquals(2f, presenter.present(zoom, null, 100).recommendedZoom)
        val wobble = presenter.present(state(200), null, 200)
        assertEquals(GuideVisualPhase.ANALYZING, wobble.phase)
        assertFalse(wobble.message.contains("×"))
        assertNull(wobble.cropFrame)
        assertNull(wobble.recommendedZoom)
        assertEquals(2f, presenter.present(zoom.copy(observedAtMs = 350, recommendedZoom = 2.02f),
            null, 350).recommendedZoom)
        assertEquals(GuideVisualPhase.ANALYZING, presenter.present(state(400), null, 400).phase)
        assertEquals(GuideVisualPhase.ALIGN, presenter.present(state(720), null, 720).phase)
    }

    @Test fun losingIdentityWithdrawsInstructionsEvenDuringPendingStepChange() {
        val presenter = GuidePresentationController()
        presenter.present(state(), null, 100)
        presenter.present(state(220), null, 220, rollDegrees = 17f)
        val lost = presenter.present(state(260).copy(trackingStatus = TrackingStatus.LOST), null, 260)
        assertEquals(GuideVisualPhase.LOST, lost.phase)
        assertNull(lost.destination)
        val newTrack = presenter.present(state(300).copy(trackId = 8L), null, 300, rollDegrees = 17f)
        assertEquals(GuideVisualPhase.ANALYZING, newTrack.phase)
        assertEquals(GuideVisualPhase.ALIGN, presenter.present(state(450).copy(trackId = 8L), null, 450, rollDegrees = 1f).phase)
    }

    @Test fun pauseBasicAndLostSuppressPriorActionsAndCancelReadiness() {
        val presenter = GuidePresentationController()
        val center = state().copy(target = subject.copy(box = NormalizedBox(.4f, .4f, .6f, .6f)))
        presenter.present(center, null, 100)
        assertEquals(GuideVisualPhase.ALIGNED, presenter.present(center.copy(observedAtMs = 600), null, 600).phase)
        for (guide in listOf(presenter.present(center, null, 610, paused = true),
            presenter.present(center, null, 615, basic = true),
            presenter.present(center.copy(trackingStatus = TrackingStatus.LOST), null, 620))) {
            assertNull(guide.destination)
            assertNull(guide.cropFrame)
            assertNull(guide.recommendedZoom)
        }
        assertEquals(GuideVisualPhase.HOLD_STILL, presenter.present(center.copy(observedAtMs = 660), null, 660).phase)
    }

    @Test fun emptyLandscapeExplicitlyAsksForSelectionEvenWithModelKeep() {
        val keep = CompositionAdvice(CompositionAction.KEEP, 1f, confidence = .8f, timestampMs = 100,
            window = NormalizedBox(0f, 0f, 1f, 1f))
        val guide = GuidePresentationController().present(null, keep, 100, environment = true)
        assertEquals(GuideVisualPhase.SELECT_TARGET, guide.phase)
        assertEquals("点选想保留的景物", guide.message)
        assertNull(guide.destination)
        assertEquals(keep.window, guide.cropFrame)
    }

    @Test fun onlyLossWithAppearanceMemoryAnnouncesAnActiveSearch() {
        val presenter = GuidePresentationController()
        presenter.present(state(), null, 100)
        for (status in listOf(TrackingStatus.RECOVERING, TrackingStatus.LOST)) {
            val guide = presenter.present(state().copy(target = null, trackingStatus = status), null, 300)
            assertNull(guide.subjectBox)
            assertEquals(status == TrackingStatus.LOST, guide.message.contains("正在找回"))
            assertNull(guide.destination)
            assertNull(guide.cropFrame)
            assertTrue(guide.uncertain)
        }
    }

    @Test fun lostPersonWithoutIdentityRequestsAnExplicitNewSelection() {
        val guide = GuidePresentationController().present(state().copy(trackingStatus = TrackingStatus.LOST,
            target = null, targetMemoryReady = false), null, 100)
        assertEquals(GuideVisualPhase.LOST, guide.phase)
        assertEquals("暂时跟丢主体，请重新点选", guide.message)
        assertNull(guide.destination)
    }

    @Test fun pendingAppearanceDoesNotClaimTheTargetHasBeenRemembered() {
        val guide = GuidePresentationController().present(state().copy(trackingStatus = TrackingStatus.RECOVERING,
            targetMemoryReady = false), null, 100)
        assertEquals("正在确认主体，请保持取景", guide.message)
        assertNull(guide.destination)
    }

    @Test fun expiredRecoveryWindowRequestsSelectionInsteadOfClaimingAutomaticSearch() {
        for (reason in listOf("recovery_window_expired", "region_recovery_window_expired")) {
            val guide = GuidePresentationController().present(state().copy(trackingStatus = TrackingStatus.RECOVERING,
                identityUncertainty = reason), null, 100)
            assertEquals(GuideVisualPhase.LOST, guide.phase)
            assertEquals("已保留主体记忆，请点选继续", guide.message)
            assertTrue(guide.detail.contains("10 秒窗口已到期"))
            assertTrue(guide.detail.contains("重新点选原主体"))
            assertNull(guide.destination)
            assertNull(guide.cropFrame)
            assertTrue(guide.uncertain)
        }
    }

    @Test fun staleObservationWaitsForANewFrameWhileContradictoryEvidenceWithdrawsAllCues() {
        for ((input, phase) in listOf(state() to GuideVisualPhase.ANALYZING,
            state(1000).copy(identityUncertainty = "detector_identity_conflict") to GuideVisualPhase.RECOVERING)) {
            val guide = GuidePresentationController().present(input, null, 1000)
            assertEquals(phase, guide.phase)
            assertNull(guide.destination)
            assertNull(guide.subjectBox)
            assertTrue(guide.uncertain)
        }
    }

    @Test fun missingObservationHasABoundedNeutralCueAndRecoveryRequiresFreshCenteredEvidence() {
        val presenter = GuidePresentationController()
        val controller = CompositionAdviceController()
        val center = subject.copy(box = NormalizedBox(.4f, .4f, .6f, .6f))
        fun render(raw: GuidanceState, now: Long) = presenter.present(controller.reduce(raw, null, now), null, now)
        val centered = state(100).copy(target = center)
        assertEquals(GuideVisualPhase.HOLD_STILL, render(centered, 100).phase)
        assertEquals(GuideVisualPhase.ALIGNED, render(centered.copy(observedAtMs = 580), 580).phase)
        val miss = centered.copy(observedAtMs = 580, trackingStatus = TrackingStatus.RECOVERING,
            identityUncertainty = "detector_observation_missing")
        val waiting = render(miss, 800)
        assertEquals(GuideVisualPhase.ANALYZING, waiting.phase)
        assertEquals(center.box, waiting.subjectBox)
        assertNull(waiting.destination)
        assertNull(waiting.recommendedZoom)
        val prolonged = render(miss, 1200)
        assertEquals(GuideVisualPhase.RECOVERING, prolonged.phase)
        assertNull(prolonged.subjectBox)
        assertFalse(prolonged.message.contains("找回"))
        val lost = render(miss.copy(target = null, trackingStatus = TrackingStatus.LOST), 2150)
        assertEquals(GuideVisualPhase.LOST, lost.phase)
        assertNull(lost.destination)
        val recovered = centered.copy(observedAtMs = 2300)
        assertEquals(GuideVisualPhase.HOLD_STILL, render(recovered, 2300).phase)
        assertEquals(GuideVisualPhase.HOLD_STILL, render(recovered, 2800).phase)
        assertEquals(GuideVisualPhase.ALIGNED, render(recovered.copy(observedAtMs = 2810), 2810).phase)
        val displaced = render(state(2850), 2850)
        assertEquals(GuideVisualPhase.ALIGN, displaced.phase)
        assertEquals(.75f, displaced.destination!!.x, .0001f)
        assertEquals(.45f, displaced.destination.y, .0001f)
    }

    @Test fun appearanceChecksAndPendingLivePositionPauseActionsWithoutClaimingASearch() {
        for (reason in listOf("identity_refresh_due", "region_awaiting_live_position", "region_identity_conflict", "flow_uncertain")) {
            val presenter = GuidePresentationController()
            assertEquals(GuideVisualPhase.ALIGN, presenter.present(state(), null, 100).phase)
            val check = state(200).copy(trackingStatus = TrackingStatus.RECOVERING, identityUncertainty = reason)
            val response = presenter.present(check, null, 250)
            assertTrue(response.uncertain)
            assertNull(response.destination)
            assertNull(response.cropFrame)
            assertNull(response.recommendedZoom)
            assertFalse(response.message.contains("找回"))
            if (reason == "identity_refresh_due" || reason == "region_awaiting_live_position") {
                assertEquals(GuideVisualPhase.ANALYZING, response.phase)
            } else {
                assertEquals(GuideVisualPhase.RECOVERING, response.phase)
                assertNull(response.subjectBox)
            }
        }
    }

    @Test fun redrawOfLostTrackCannotAdvertiseSearchPastItsRecoveryWindow() {
        val presenter = GuidePresentationController()
        val lost = state(400).copy(target = null, trackingStatus = TrackingStatus.LOST)
        assertTrue(presenter.present(lost, null, 2200).message.contains("正在找回"))
        val expired = presenter.present(lost, null, 10401)
        assertEquals(GuideVisualPhase.LOST, expired.phase)
        assertTrue(expired.detail.contains("窗口已到期"))
        assertNull(expired.subjectBox)
    }

    @Test fun strongTiltAtTheSameTimeAsAnOffsetImmediatelyWithdrawsReady() {
        val presenter = GuidePresentationController()
        val center = state(100).copy(target = subject.copy(box = NormalizedBox(.4f, .4f, .6f, .6f)))
        presenter.present(center, null, 100)
        assertEquals(GuideVisualPhase.ALIGNED, presenter.present(center.copy(observedAtMs = 580), null, 580).phase)
        val tilted = presenter.present(state(620), null, 620, rollDegrees = 16f)
        assertEquals(GuideVisualPhase.ANALYZING, tilted.phase)
        assertNull(tilted.destination)
        assertEquals(GuideVisualPhase.LEVEL, presenter.present(state(1150), null, 1150, rollDegrees = 16f).phase)
    }

    @Test fun cachedFramesAndOldModelScoresCannotRestoreActionsAcrossZoomOrPause() {
        for (pause in listOf(true, false)) {
            val controller = CompositionAdviceController()
            val presenter = GuidePresentationController()
            val crop = NormalizedBox(.2f, .1f, .9f, .9f)
            val advice = CompositionAdvice(CompositionAction.MOVE, 1f, MoveDirection.RIGHT,
                confidence = .9f, timestampMs = 100, trackId = 7, window = crop)
            fun render(raw: GuidanceState, now: Long, blocked: Boolean = false): GuidancePresentation {
                val reduced = controller.reduce(raw, advice, now, zoomBlocked = blocked)
                return presenter.present(reduced, advice, now, paused = pause && blocked, zoomBlocked = !pause && blocked)
            }
            assertEquals(crop, render(state(), 100).cropFrame)
            assertEquals(if (pause) GuideVisualPhase.PAUSED else GuideVisualPhase.SETTLING,
                render(state(150), 200, blocked = true).phase)
            val cached = render(state(150), 220)
            assertEquals(GuideVisualPhase.ANALYZING, cached.phase)
            assertNull(cached.destination)
            assertNull(cached.cropFrame)
            val fresh = render(state(230), 250)
            assertEquals(GuideVisualPhase.ALIGN, fresh.phase)
            assertNull(fresh.cropFrame)
        }
    }

    @Test fun modelCropSurvivesShortGapButRedrawsCannotRenewItsLifetime() {
        val presenter = GuidePresentationController()
        val crop = NormalizedBox(.1f, .1f, .9f, .9f)
        val model = CompositionAdvice(CompositionAction.ZOOM, 1.25f, confidence = .8f, timestampMs = 100,
            trackId = 7, window = crop, referenceSubject = subject.box)
        assertEquals(crop, presenter.present(state(), model, 100).cropFrame)
        assertEquals(crop, presenter.present(state(1500).copy(targetFrame = crop), null, 1500).cropFrame)
        assertNull(presenter.present(state(2000).copy(targetFrame = crop), null, 2000).cropFrame)
    }

    @Test fun identityMotionAndZoomTransitionWithdrawOldCrop() {
        for (changed in listOf(state(300).copy(trackId = 8),
            state(300).copy(target = subject.copy(box = NormalizedBox(.2f, .3f, .4f, .6f))),
            state(300).copy(trackingStatus = TrackingStatus.RECOVERING))) {
            val presenter = GuidePresentationController()
            val model = CompositionAdvice(CompositionAction.ZOOM, 1.25f, confidence = .8f, timestampMs = 100,
                trackId = 7, window = NormalizedBox(.1f, .1f, .9f, .9f), referenceSubject = subject.box)
            presenter.present(state(), model, 100)
            assertNull(presenter.present(changed, null, 300).cropFrame)
        }
        val presenter = GuidePresentationController()
        val zooming = presenter.present(state(), null, 100, zoomBlocked = true)
        assertEquals(GuideVisualPhase.SETTLING, zooming.phase)
        assertNull(zooming.destination)
        assertNull(zooming.cropFrame)
    }

    @Test fun invalidCropCannotBecomeARecommendedWindow() {
        val model = CompositionAdvice(CompositionAction.ZOOM, 1.25f, confidence = .8f, timestampMs = 100,
            trackId = 7, window = NormalizedBox(-.1f, .1f, .9f, .9f))
        assertNull(GuidePresentationController().present(state(), model, 100).cropFrame)
    }
}
