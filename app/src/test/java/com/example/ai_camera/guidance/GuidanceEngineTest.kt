package com.example.ai_camera.guidance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.ai_camera.tracking.TrackingGeometry

class GuidanceEngineTest {
    @Test fun unavailableSeedRequiresReselectionAndCannotResumeFromAnotherDetection() {
        val engine = GuidanceEngine()
        val chosen = DetectedObject("cup", .9f, NormalizedBox(.2f, .2f, .5f, .5f))
        val frame = DetectionFrame(listOf(chosen), 100L)
        assertTrue(engine.selectAt(.3f, .3f, frame))
        engine.update(frame, 1f, .5f, 12f)
        assertEquals(TrackingStatus.LOST, engine.loseSelection()?.trackingStatus)
        val later = engine.update(DetectionFrame(listOf(chosen), 200L), 1f, .5f, 12f)
        assertEquals(TrackingStatus.LOST, later.trackingStatus)
        assertNull(engine.updateTracked(chosen.box, 1f, 300L, 1f, .5f, 12f))
        assertTrue(engine.selectAt(.3f, .3f, DetectionFrame(listOf(chosen), 400L)))
    }
    private fun objectAt(
        centerX: Float = .5f,
        centerY: Float = .5f,
        width: Float = .9f,
        height: Float = width,
        label: String = "bottle",
        score: Float = .9f,
    ) = DetectedObject(label, score, NormalizedBox(
        centerX - width / 2, centerY - height / 2,
        centerX + width / 2, centerY + height / 2,
    ))

    private fun update(
        engine: GuidanceEngine,
        vararg objects: DetectedObject,
        time: Long = 100L,
        zoom: Float = 1f,
        minZoom: Float = .5f,
        maxZoom: Float = 12f,
    ) = engine.update(DetectionFrame(objects.toList(), time), zoom, minZoom, maxZoom)

    @Test fun tapSelectsSmallestReliableContainingBoxWithoutWaitingForNextFrame() {
        val engine = GuidanceEngine()
        val large = objectAt(width = .8f, label = "person")
        val small = objectAt(width = .2f, label = "cup", score = .7f)
        val unreliable = objectAt(width = .1f, label = "other", score = .49f)
        val frame = DetectionFrame(listOf(large, small, unreliable), 100L)
        update(engine, large, small, unreliable)
        assertTrue(engine.selectAt(.5f, .5f, frame))
        val state = engine.update(frame, 1f, .5f, 12f)
        assertEquals("cup", state.target?.label)
        assertEquals(TargetOrigin.USER_OBJECT, state.targetOrigin)
        assertEquals(TrackingStatus.TRACKING, state.trackingStatus)
    }

    @Test fun explicitTapPrefersReliableBoxThenAcceptsOneSmallCenteredLowerScoreDetection() {
        val engine = GuidanceEngine()
        val person = objectAt(centerX = .12f, width = .014f, height = .03f, label = "person", score = .36f)
        val chair = objectAt(centerX = .12f, width = .16f, label = "chair", score = .74f)
        val overlap = DetectionFrame(listOf(person, chair), 100)
        assertEquals(TargetOrigin.USER_OBJECT, engine.selectSubjectAt(.12f, .5f, overlap, 900, 1200))
        assertEquals(chair, engine.update(overlap, 1f, .5f, 12f).target)

        engine.reset()
        val distantPerson = DetectionFrame(listOf(person), 200)
        assertNull(engine.update(distantPerson, 1f, .5f, 12f).target)
        assertEquals(TargetOrigin.USER_OBJECT, engine.selectSubjectAt(.12f, .5f, distantPerson, 900, 1200))
        assertEquals(person, engine.update(distantPerson, 1f, .5f, 12f).target)
    }

    @Test fun tapNearTwoDistantPedestriansNeedsOneClearCandidateAndContinuesByDetection() {
        val engine = GuidanceEngine()
        val left = objectAt(.093f, .445f, .014f, .028f, "person", .55f)
        val right = objectAt(.117f, .445f, .018f, .030f, "person", .57f)
        val frame = DetectionFrame(listOf(left, right), 100)
        assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(.104f, .445f, frame, 1279, 1706))
        assertEquals(TargetOrigin.USER_OBJECT, engine.selectSubjectAt(.082f, .445f, frame, 1279, 1706))
        val first = engine.update(frame, 1f, 1f, 5f)
        assertEquals(left, first.target)
        assertFalse(TrackingGeometry.validBox(left.box))
        repeat(5) { i ->
            val moving = objectAt(.094f + .001f * i, .445f, .014f, .028f, "person", .55f)
            val next = update(engine, right, moving, time = 180L + i * 80L)
            assertEquals(first.trackId, next.trackId)
            assertEquals(TrackingStatus.TRACKING, next.trackingStatus)
            assertTrue(next.target!!.box.centerX < .103f)
        }
    }

    @Test fun ambiguousOrPeripheralWeakHitsUseTheTappedRegionWithoutBorrowingALabel() {
        val engine = GuidanceEngine()
        val first = objectAt(centerX = .45f, width = .10f, label = "person", score = .35f)
        val second = objectAt(centerX = .47f, width = .10f, label = "person", score = .43f)
        val overlap = DetectionFrame(listOf(first, second), 100)
        assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(.46f, .5f, overlap, 900, 1200))
        assertEquals("关注区域", engine.update(overlap, 1f, .5f, 12f).target?.label)
        val single = DetectionFrame(listOf(first), 200)
        assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(.499f, .5f, single, 900, 1200))
        assertEquals("关注区域", engine.update(single, 1f, .5f, 12f).target?.label)
    }

    @Test fun freshMissReplacesPreviousSubjectAndSeedsEdgeRegionUntilRealTrackingArrives() {
        for ((width, height) in listOf(900 to 1200, 1200 to 900)) {
            val engine = GuidanceEngine()
            val chair = objectAt(width = .1f, label = "chair")
            val frame = DetectionFrame(listOf(chair), 100)
            assertEquals(TargetOrigin.USER_OBJECT, engine.selectSubjectAt(.5f, .5f, frame, width, height))
            val oldId = engine.update(frame, 1f, .5f, 12f).trackId
            val empty = DetectionFrame(emptyList(), 200)
            assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(1f, 0f, empty, width, height))
            val box = checkNotNull(engine.selectedBox)
            assertEquals(1f, box.right, .00001f)
            assertEquals(0f, box.top, .00001f)
            assertEquals(box.width * width, box.height * height, .001f)
            val seed = engine.update(empty, 1f, .5f, 12f)
            assertNotEquals(oldId, seed.trackId)
            assertEquals(TrackingStatus.RECOVERING, seed.trackingStatus)
            assertNull(seed.trackingQuality)
            assertEquals(box, engine.appearanceRequest()?.target?.box)
            val moved = NormalizedBox(box.left - .01f, box.top + .01f, box.right - .01f, box.bottom + .01f)
            val tracked = checkNotNull(engine.updateTracked(moved, .9f, 260, 1f, .5f, 12f))
            assertEquals(seed.trackId, tracked.trackId)
            assertEquals(TrackingStatus.TRACKING, tracked.trackingStatus)
            assertEquals(TargetOrigin.USER_REGION, tracked.targetOrigin)
            assertTrue(tracked.target!!.box.centerX < box.centerX)
        }
    }

    @Test fun staleFrameAndInvalidGeometryNeverReplaceExistingSelectionWithARegion() {
        val engine = GuidanceEngine()
        val frame = DetectionFrame(listOf(objectAt(width = .2f)), 700)
        engine.selectSubjectAt(.5f, .5f, frame, 900, 1200)
        val original = engine.update(frame, 1f, .5f, 12f)
        val stale = DetectionFrame(emptyList(), 199)
        assertNull(engine.selectSubjectAt(.1f, .3f, stale, 900, 1200))
        assertNull(engine.selectSubjectAt(Float.NaN, .3f, frame, 900, 1200))
        assertNull(engine.selectSubjectAt(.1f, .3f, frame, 0, 1200))
        assertEquals(original.trackId, engine.currentTrackId)
        assertEquals(original.target!!.box, engine.selectedBox)
    }

    @Test fun selectedObjectWillNotAcquireDistractorAfterLossUntilExplicitReset() {
        val engine = GuidanceEngine()
        val chosen = objectAt(centerX = .2f, width = .1f)
        val distractor = objectAt(centerX = .8f, width = .1f, score = .99f)
        assertTrue(engine.selectAt(.2f, .5f, DetectionFrame(listOf(chosen, distractor), 100)))
        val missing = update(engine, distractor, time = 220)
        assertEquals(TrackingStatus.RECOVERING, missing.trackingStatus)
        assertEquals(chosen, missing.target)
        val lost = update(engine, distractor, time = 1601)
        assertEquals(TrackingStatus.LOST, lost.trackingStatus)
        assertNull(lost.target)
        assertEquals(TrackingStatus.LOST, update(engine, chosen, time = 1800).trackingStatus)
        engine.reset()
        assertEquals(distractor, update(engine, distractor, time = 1900).target)
    }

    @Test fun selectedObjectRequiresUnambiguousOverlapToRecover() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .4f)
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        val ambiguous = update(engine, objectAt(centerX = .49f, width = .4f),
            objectAt(centerX = .51f, width = .4f), time = 220)
        assertEquals(TrackingStatus.RECOVERING, ambiguous.trackingStatus)
        assertEquals(TrackingStatus.RECOVERING,
            update(engine, objectAt(centerX = .51f, width = .4f), time = 340).trackingStatus)
        val recovered = checkNotNull(engine.updateTracked(chosen.box, .9f, 460, 1f, .5f, 12f))
        assertEquals(TrackingStatus.TRACKING, recovered.trackingStatus)
        assertEquals(TargetOrigin.USER_OBJECT, recovered.targetOrigin)
    }

    @Test fun missedTapAndInvalidRegionDoNotOverrideExistingSelection() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f)
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        assertFalse(engine.selectAt(.9f, .9f, DetectionFrame(listOf(chosen), 100)))
        assertFalse(engine.selectAt(Float.NaN, .5f, DetectionFrame(listOf(chosen), 100)))
        assertFalse(engine.selectRegion(NormalizedBox(.8f, .2f, .2f, .4f)))
        assertEquals(TargetOrigin.USER_OBJECT, update(engine, chosen, time = 100).targetOrigin)
        assertFalse(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), -401)))
    }

    @Test fun recentDetectionCanReselectAfterVisualTrackerAdvancesButOldFrameCannot() {
        val engine = GuidanceEngine()
        val first = objectAt(centerX = .2f, width = .2f, label = "cup")
        val second = objectAt(centerX = .8f, width = .2f, label = "bottle")
        assertTrue(engine.selectAt(.2f, .5f, DetectionFrame(listOf(first), 100)))
        assertNotNull(engine.updateTracked(first.box, .9f, 1_000, 1f, .5f, 12f))
        val recent = DetectionFrame(listOf(first, second), 800)
        assertTrue(engine.selectAt(.8f, .5f, recent))
        assertEquals("bottle", engine.update(recent, 1f, .5f, 12f).target?.label)
        assertNotNull(engine.updateTracked(second.box, .9f, 1_500, 1f, .5f, 12f))
        assertFalse(engine.selectAt(.2f, .5f, DetectionFrame(listOf(first), 999)))
        assertEquals(TargetOrigin.USER_OBJECT, update(engine, second, time = 1_600).targetOrigin)
    }

    @Test fun userAreaIsExplicitlyUntrackedAndDoesNotInheritDetectorOrOfferActions() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.1f, .2f, .3f, .4f)
        assertTrue(engine.selectRegion(box))
        val state = update(engine, objectAt(), time = 100)
        assertEquals(TargetOrigin.USER_REGION, state.targetOrigin)
        assertEquals(TrackingStatus.RECOVERING, state.trackingStatus)
        assertEquals(box, state.target?.box)
        assertNull(state.horizontal)
        assertNull(state.vertical)
        assertEquals(state.currentZoom, state.recommendedZoom, 0f)
        assertEquals(box, update(engine, objectAt(), time = 2000).target?.box)
    }

    @Test fun reliableVisualTrackingUpdatesUserRegionAndRejectsOlderDetection() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.1f, .2f, .3f, .4f)
        assertTrue(engine.selectRegion(box))
        val moved = NormalizedBox(.2f, .2f, .4f, .4f)
        val tracked = checkNotNull(engine.updateTracked(moved, .9f, 200, 1f, .5f, 12f))
        assertEquals(TrackingStatus.TRACKING, tracked.trackingStatus)
        assertEquals(TargetOrigin.USER_REGION, tracked.targetOrigin)
        assertEquals(.9f, tracked.trackingQuality!!, 0f)
        assertEquals(moved, tracked.target!!.box)
        assertSame(tracked, update(engine, objectAt(), time = 100))
        assertSame(tracked, update(engine, objectAt(), time = 300))
    }

    @Test fun unreliableVisualTrackingStopsActionsThenLosesSelectionWithoutSubstitution() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f, score = .8f)
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        val tracked = checkNotNull(engine.updateTracked(chosen.box, .8f, 200, 1f, .5f, 12f))
        assertEquals(.8f, tracked.target!!.score, 0f)
        val uncertain = checkNotNull(engine.updateTracked(NormalizedBox(.7f, .7f, .9f, .9f), .2f, 300, 1f, .5f, 12f))
        assertEquals(TrackingStatus.RECOVERING, uncertain.trackingStatus)
        assertEquals(chosen.box, uncertain.target!!.box)
        assertNull(uncertain.horizontal)
        assertEquals(uncertain.currentZoom, uncertain.recommendedZoom, 0f)
        val lost = checkNotNull(engine.updateTracked(null, 0f, 1701, 1f, .5f, 12f))
        assertEquals(TrackingStatus.LOST, lost.trackingStatus)
        assertNull(engine.updateTracked(chosen.box, 1f, 1800, 1f, .5f, 12f))
        assertEquals(TrackingStatus.LOST, update(engine, chosen, time = 1900).trackingStatus)
    }

    @Test fun noObjectMeansSearchingWithoutTargetReferenceOrAction() {
        val state = update(GuidanceEngine())
        assertEquals(GuidancePhase.SEARCHING, state.phase)
        assertEquals(TrackingStatus.SEARCHING, state.trackingStatus)
        assertNull(state.target)
        assertNull(state.targetFrame)
        assertNull(state.horizontal)
        assertNull(state.vertical)
        assertEquals(1f, state.recommendedZoom, 0f)
    }

    @Test fun phonePansTowardTheSubjectBeforeAnyZoomRecommendation() {
        val state = update(GuidanceEngine(), objectAt(.8f, .2f, .2f))
        assertEquals(GuidancePhase.CENTERING, state.phase)
        assertEquals(MoveDirection.RIGHT, state.horizontal)
        assertEquals(MoveDirection.UP, state.vertical)
        assertEquals(1f, state.recommendedZoom, 0f)
        assertNotNull(state.targetFrame)
    }

    @Test fun phonePansLeftAndDownTowardTheSubject() {
        val state = update(GuidanceEngine(), objectAt(.2f, .8f, .2f))
        assertEquals(MoveDirection.LEFT, state.horizontal)
        assertEquals(MoveDirection.DOWN, state.vertical)
    }

    @Test fun smallCenteredSubjectGetsAbsoluteZoomForCompleteSafeAreaFit() {
        val state = update(GuidanceEngine(), objectAt(width = .2f), zoom = 2f)
        assertEquals(GuidancePhase.ZOOMING, state.phase)
        assertEquals(9f, state.recommendedZoom, .001f)
        assertEquals(.9f, state.targetFrame!!.width, .001f)
        assertEquals(.9f, state.targetFrame.height, .001f)
        assertEquals(FramingAxis.BOTH, state.framingAxis)
    }

    @Test fun wideLaptopReferenceAdaptsHeightInsteadOfDemandingTwoIncompatibleFills() {
        val state = update(GuidanceEngine(), objectAt(width = .9f, height = .45f, label = "laptop"), zoom = 1.4f)
        assertEquals(GuidancePhase.READY, state.phase)
        assertEquals(FramingAxis.WIDTH, state.framingAxis)
        assertEquals(1.4f, state.recommendedZoom, .001f)
        assertEquals(.9f, state.targetFrame!!.width, .001f)
        assertEquals(.45f, state.targetFrame.height, .001f)
        assertEquals(.275f, state.targetFrame.top, .001f)
    }

    @Test fun tallSubjectReferenceAdaptsWidthAndPreservesTheCompleteSubject() {
        val state = update(GuidanceEngine(), objectAt(width = .3f, height = .6f))
        assertEquals(FramingAxis.HEIGHT, state.framingAxis)
        assertEquals(1.5f, state.recommendedZoom, .001f)
        assertEquals(.45f, state.targetFrame!!.width, .001f)
        assertEquals(.9f, state.targetFrame.height, .001f)
        assertTrue(state.targetFrame.left > .05f)
    }

    @Test fun screenshotLaptopNearWidthLimitDoesNotShrinkToHalfItsZoom() {
        val state = update(GuidanceEngine(), objectAt(width = .95f, height = .76f, label = "laptop"), zoom = 1.4f)
        assertEquals(GuidancePhase.READY, state.phase)
        assertEquals(1.3263f, state.recommendedZoom, .001f)
        assertTrue(state.recommendedZoom > 1.3f)
        assertEquals(.9f, state.targetFrame!!.width, .001f)
        assertEquals(.72f, state.targetFrame.height, .001f)
        assertEquals(FramingAxis.WIDTH, state.framingAxis)
    }

    @Test fun screenshotVerticalOffsetStillGetsCenteringBeforeFitting() {
        val state = update(GuidanceEngine(), objectAt(centerY = .56f, width = .95f, height = .76f), zoom = 1.4f)
        assertEquals(GuidancePhase.CENTERING, state.phase)
        assertEquals(MoveDirection.DOWN, state.vertical)
        assertEquals(1.4f, state.recommendedZoom, 0f)
    }

    @Test fun freshLockAcquisitionRequiresConfidenceButExistingLockUsesLowerThreshold() {
        assertEquals(TrackingStatus.SEARCHING,
            update(GuidanceEngine(), objectAt(score = .49f)).trackingStatus)
        val engine = GuidanceEngine()
        update(engine, objectAt(label = "laptop", score = .8f))
        val retained = update(engine,
            objectAt(label = "cup", score = .99f),
            objectAt(label = "laptop", score = .35f), time = 220L)
        assertEquals(TrackingStatus.TRACKING, retained.trackingStatus)
        assertEquals("laptop", retained.target?.label)
        assertEquals(.35f, retained.target!!.score, 0f)
    }

    @Test fun blurredFrameBelowTrackingThresholdKeepsLockRecoveringWithoutActions() {
        val engine = GuidanceEngine()
        val first = update(engine, objectAt(centerX = .3f, width = .3f))
        val missed = update(engine, objectAt(centerX = .31f, width = .3f, score = .29f), time = 220L)
        assertEquals(TrackingStatus.RECOVERING, missed.trackingStatus)
        assertEquals(first.target, missed.target)
        assertEquals(first.targetFrame, missed.targetFrame)
        assertNull(missed.horizontal)
        assertNull(missed.vertical)
        assertEquals(missed.currentZoom, missed.recommendedZoom, 0f)
    }

    @Test fun shortMissesKeepIdentityAndResumeGuidanceOnTheSameSubject() {
        val engine = GuidanceEngine()
        val first = update(engine, objectAt(label = "laptop"))
        val missing = update(engine, time = 220L)
        assertEquals(TrackingStatus.RECOVERING, missing.trackingStatus)
        assertEquals(first.target, missing.target)
        assertEquals(GuidancePhase.SEARCHING, missing.phase)
        assertEquals(TrackingStatus.RECOVERING, update(engine, time = 1100L).trackingStatus)
        val recovered = update(engine, objectAt(label = "laptop", score = .4f), time = 1300L)
        assertEquals(TrackingStatus.TRACKING, recovered.trackingStatus)
        assertEquals("laptop", recovered.target?.label)
        assertEquals(GuidancePhase.READY, recovered.phase)
    }

    @Test fun competitorCannotTakeOverDuringShortOcclusion() {
        val engine = GuidanceEngine()
        update(engine, objectAt(label = "laptop"))
        val competitor = objectAt(label = "cup", score = .99f)
        val state = update(engine, competitor, time = 1400L)
        assertEquals(TrackingStatus.RECOVERING, state.trackingStatus)
        assertEquals("laptop", state.target?.label)
    }

    @Test fun prolongedLossReleasesCachedBoxAndReference() {
        val engine = GuidanceEngine()
        update(engine, objectAt())
        val lost = update(engine, time = 1601L)
        assertEquals(TrackingStatus.SEARCHING, lost.trackingStatus)
        assertNull(lost.target)
        assertNull(lost.targetFrame)
        assertNull(lost.horizontal)
    }

    @Test fun differentSubjectCanBeAcquiredOnlyAfterOldLockExpires() {
        val engine = GuidanceEngine()
        update(engine, objectAt(label = "laptop"))
        val cup = objectAt(label = "cup")
        assertEquals("laptop", update(engine, cup, time = 1200L).target?.label)
        val switched = update(engine, cup, time = 1601L)
        assertEquals(TrackingStatus.TRACKING, switched.trackingStatus)
        assertEquals("cup", switched.target?.label)
    }

    @Test fun fastPanCanKeepSmallSubjectEvenWithoutBoundingBoxOverlap() {
        val engine = GuidanceEngine()
        update(engine, objectAt(centerX = .2f, width = .1f))
        val next = update(engine, objectAt(centerX = .36f, width = .1f, score = .4f), time = 300L)
        assertEquals(TrackingStatus.TRACKING, next.trackingStatus)
        assertEquals("bottle", next.target?.label)
        assertTrue(next.target!!.box.centerX > .2f)
    }

    @Test fun distantSameClassDistractorDoesNotStealTheLock() {
        val engine = GuidanceEngine()
        update(engine, objectAt(centerX = .2f, width = .1f, score = .8f))
        val state = update(engine, objectAt(centerX = .8f, width = .1f, score = .99f), time = 300L)
        assertEquals(TrackingStatus.RECOVERING, state.trackingStatus)
        assertEquals(.2f, state.target!!.box.centerX, .001f)
    }

    @Test fun nearbyLowConfidenceOriginalWinsOverSameClassHighConfidenceCompetitor() {
        val engine = GuidanceEngine()
        update(engine, objectAt(centerX = .3f, width = .2f, score = .8f))
        val state = update(engine,
            objectAt(centerX = .44f, width = .2f, score = .99f),
            objectAt(centerX = .32f, width = .2f, score = .35f), time = 300L)
        assertEquals(TrackingStatus.TRACKING, state.trackingStatus)
        assertTrue(state.target!!.box.centerX < .33f)
        assertEquals(.35f, state.target.score, 0f)
    }

    @Test fun smoothingReducesMeasurementJitterButDoesNotInventMotionWhileMissing() {
        val engine = GuidanceEngine()
        update(engine, objectAt(centerX = .4f, width = .3f))
        val next = update(engine, objectAt(centerX = .44f, width = .3f), time = 220L)
        assertTrue(next.target!!.box.centerX > .4f)
        assertTrue(next.target.box.centerX < .44f)
        val missing = update(engine, time = 340L)
        assertEquals(next.target, missing.target)
        assertEquals(TrackingStatus.RECOVERING, missing.trackingStatus)
    }

    @Test fun zoomReprojectionKeepsIdentityAcrossLargeScaleChangeAndConverges() {
        val engine = GuidanceEngine()
        val initial = update(engine, objectAt(width = .2f, score = .8f))
        assertEquals(4.5f, initial.recommendedZoom, .001f)
        engine.onZoomChanged(1f, initial.recommendedZoom)
        val applied = update(engine, objectAt(width = .9f, score = .4f), time = 500L, zoom = initial.recommendedZoom)
        assertEquals(TrackingStatus.TRACKING, applied.trackingStatus)
        assertEquals(GuidancePhase.READY, applied.phase)
        assertEquals(.9f, applied.target!!.box.width, .001f)
        assertEquals(initial.recommendedZoom, applied.recommendedZoom, .001f)
        val stable = update(engine, objectAt(width = .9f), time = 700L, zoom = initial.recommendedZoom)
        assertEquals(GuidancePhase.READY, stable.phase)
        assertEquals(initial.recommendedZoom, stable.recommendedZoom, .001f)
    }

    @Test fun largeSubjectCanZoomOutAndKeepTheSameTarget() {
        val engine = GuidanceEngine()
        val initial = update(engine, objectAt(width = .995f), zoom = 2f)
        assertEquals(GuidancePhase.ZOOMING, initial.phase)
        assertTrue(initial.recommendedZoom < 2f)
        engine.onZoomChanged(2f, initial.recommendedZoom)
        val applied = update(engine, objectAt(width = .9f, score = .35f), time = 500L, zoom = initial.recommendedZoom)
        assertEquals(TrackingStatus.TRACKING, applied.trackingStatus)
        assertEquals(GuidancePhase.READY, applied.phase)
    }

    @Test fun manualZoomThatMovesSubjectOffscreenDoesNotExposeInvalidCachedCoordinates() {
        val engine = GuidanceEngine()
        update(engine, objectAt(centerX = .15f, width = .1f))
        engine.onZoomChanged(1f, 4f)
        val state = update(engine, time = 500L, zoom = 4f)
        assertEquals(TrackingStatus.RECOVERING, state.trackingStatus)
        assertNull(state.target)
        assertNull(state.targetFrame)
        assertEquals(4f, state.recommendedZoom, 0f)
    }

    @Test fun cameraMaximumIsHonoredAndReportedAsADeviceLimit() {
        val engine = GuidanceEngine()
        val initial = update(engine, objectAt(width = .05f), maxZoom = 2f)
        assertEquals(2f, initial.recommendedZoom, 0f)
        assertTrue(initial.zoomAtLimit)
        engine.onZoomChanged(1f, 2f)
        val atLimit = update(engine, objectAt(width = .1f), time = 500L, zoom = 2f, maxZoom = 2f)
        assertEquals(GuidancePhase.READY, atLimit.phase)
        assertTrue(atLimit.zoomAtLimit)
        assertEquals(2f, atLimit.recommendedZoom, 0f)
    }

    @Test fun cameraMinimumCanPreventPerfectSafeAreaFitWithoutEndlessRequests() {
        val state = update(GuidanceEngine(), objectAt(width = .995f), minZoom = 1f)
        assertEquals(1f, state.recommendedZoom, 0f)
        assertEquals(GuidancePhase.READY, state.phase)
        assertTrue(state.zoomAtLimit)
    }

    @Test fun centerHysteresisAvoidsOscillationNearTheAlignmentBoundary() {
        val engine = GuidanceEngine()
        assertEquals(GuidancePhase.READY, update(engine, objectAt(width = .5f), maxZoom = 1f).phase)
        assertEquals(GuidancePhase.READY,
            update(engine, objectAt(centerX = .57f, width = .5f), time = 1100L, maxZoom = 1f).phase)
        assertEquals(GuidancePhase.CENTERING,
            update(engine, objectAt(centerX = .60f, width = .5f), time = 2100L, maxZoom = 1f).phase)
        assertEquals(GuidancePhase.CENTERING,
            update(engine, objectAt(centerX = .57f, width = .5f), time = 3100L, maxZoom = 1f).phase)
        assertEquals(GuidancePhase.READY,
            update(engine, objectAt(centerX = .53f, width = .5f), time = 4100L, maxZoom = 1f).phase)
    }

    @Test fun firstSelectionIsDeterministicAcrossDetectorOrdering() {
        val a = objectAt(label = "bottle", score = .8f)
        val b = objectAt(label = "cup", score = .8f)
        val one = update(GuidanceEngine(), a, b).target
        val reversed = update(GuidanceEngine(), b, a).target
        assertEquals("bottle", one?.label)
        assertEquals(one, reversed)
    }

    @Test fun invalidLowConfidenceAndOffscreenDetectionsCannotStartALock() {
        val state = update(GuidanceEngine(),
            objectAt(score = .49f), objectAt(score = Float.NaN), objectAt(centerX = 2f),
            objectAt().copy(label = ""),
            objectAt().copy(box = NormalizedBox(.8f, .2f, .1f, .4f)),
            objectAt().copy(box = NormalizedBox(Float.NaN, 0f, 1f, 1f)),
        )
        assertEquals(TrackingStatus.SEARCHING, state.trackingStatus)
        assertNull(state.target)
    }

    @Test fun partiallyVisibleBoxIsClippedBeforeBeingExposed() {
        val state = update(GuidanceEngine(), DetectedObject("bottle", .9f,
            NormalizedBox(-.1f, .3f, .3f, .7f)))
        assertEquals(0f, state.target!!.box.left, 0f)
        assertTrue(state.target.box.right <= 1f)
        assertEquals(MoveDirection.LEFT, state.horizontal)
        assertFalse(state.targetFrame!!.left.isNaN())
    }

    @Test fun staleAndDuplicateFramesCannotOverwriteNewGuidance() {
        val engine = GuidanceEngine()
        val latest = update(engine, objectAt(), time = 100L)
        assertSame(latest, update(engine, objectAt(centerX = .8f), time = 99L))
        assertSame(latest, update(engine, time = 100L))
    }

    @Test fun explicitResetAllowsNewSubjectImmediatelyAndResetsTimestampEpoch() {
        val engine = GuidanceEngine()
        update(engine, objectAt(label = "laptop"), time = 1000L)
        engine.reset()
        val state = update(engine, objectAt(label = "cup"), time = 1L)
        assertEquals("cup", state.target?.label)
        assertEquals(TrackingStatus.TRACKING, state.trackingStatus)
        assertEquals(GuidancePhase.READY, state.phase)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidCameraRangeIsRejectedInsteadOfGeneratingInvalidZoom() {
        update(GuidanceEngine(), objectAt(), minZoom = 0f)
    }

    @Test fun zoomFeedbackReturnsProjectedCacheWithoutStaleReferenceAnalysisOrActions() {
        val engine = GuidanceEngine()
        update(engine, objectAt(centerX = .4f, centerY = .45f, width = .2f))
        val projected = checkNotNull(engine.onZoomChanged(1f, 2f))
        assertEquals(TrackingStatus.RECOVERING, projected.trackingStatus)
        assertEquals(GuidancePhase.SEARCHING, projected.phase)
        assertEquals(.3f, projected.target!!.box.centerX, .00001f)
        assertEquals(.4f, projected.target.box.centerY, .00001f)
        assertEquals(.4f, projected.target.box.width, .00001f)
        assertEquals(2f, projected.currentZoom, 0f)
        assertEquals(2f, projected.recommendedZoom, 0f)
        assertNull(projected.targetFrame)
        assertNull(projected.compositionAnalysis)
        assertNull(projected.horizontal)
        assertNull(projected.vertical)
    }

    @Test fun missingDetectionClearsLiveGeometryButRetainsTheCachedSubject() {
        val engine = GuidanceEngine()
        val observed = update(engine, objectAt())
        assertNotNull(observed.compositionAnalysis)
        val missing = update(engine, time = 220L)
        assertEquals(observed.target, missing.target)
        assertEquals(TrackingStatus.RECOVERING, missing.trackingStatus)
        assertNull(missing.compositionAnalysis)
    }

    @Test fun engineRequiresFreshContinuousDeviationAfterAMissedFrame() {
        val engine = GuidanceEngine(smoothingTimeMs = 1f)
        update(engine, objectAt(), time = 100L)
        assertEquals(GuidancePhase.READY, update(engine, objectAt(width = .7f), time = 200L).phase)
        assertEquals(TrackingStatus.RECOVERING, update(engine, time = 300L).trackingStatus)
        assertEquals(GuidancePhase.READY, update(engine, objectAt(width = .7f), time = 500L).phase)
        assertEquals(GuidancePhase.READY, update(engine, objectAt(width = .7f), time = 799L).phase)
        assertEquals(GuidancePhase.ZOOMING, update(engine, objectAt(width = .7f), time = 800L).phase)
        engine.reset()
        assertEquals(GuidancePhase.ZOOMING, update(engine, objectAt(width = .7f), time = 1L).phase)
    }
    @Test fun selectedIdentityCanRecoverAfterHoldExpiryWhenLearnedAppearanceConfirmsIt() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder-v1")
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        val selected = engine.update(DetectionFrame(listOf(chosen), 100), 1f, .5f, 12f)
        val id = selected.trackId
        assertEquals(TrackingStatus.RECOVERING, update(engine, time = 300).trackingStatus)
        assertEquals(TrackingStatus.LOST, update(engine, time = 1800).trackingStatus)
        val impostor = chosen.copy(appearance = listOf(0f, 1f, 0f, 0f))
        assertEquals(TrackingStatus.LOST, update(engine, impostor, time = 2000).trackingStatus)
        val returned = update(engine, chosen, time = 2300)
        assertEquals(TrackingStatus.TRACKING, returned.trackingStatus)
        assertEquals(id, returned.trackId)
        assertEquals(TargetOrigin.USER_OBJECT, returned.targetOrigin)
    }

    @Test fun automaticTargetAndManualTargetShareTheSameVisualFusionPath() {
        val engine = GuidanceEngine()
        val initial = update(engine, objectAt(width = .2f))
        val moved = NormalizedBox(.43f, .4f, .63f, .6f)
        val flow = checkNotNull(engine.updateTracked(moved, .95f, 200, 1f, .5f, 12f))
        assertEquals(TargetOrigin.AUTOMATIC, flow.targetOrigin)
        assertEquals(initial.trackId, flow.trackId)
        assertEquals(TrackingStatus.TRACKING, flow.trackingStatus)
        assertTrue(flow.target!!.box.centerX > initial.target!!.box.centerX)
        assertNull(engine.updateTracked(moved, .95f, 199, 1f, .5f, 12f))
    }

    @Test fun slowSourceMatchedIdentityCanVetoWithoutRefreshingCurrentGeometry() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder-v1")
        val first = DetectionFrame(listOf(chosen), 100)
        assertTrue(engine.selectAt(.5f, .5f, first))
        engine.update(first, 1f, .5f, 12f)
        var live: GuidanceState? = null
        for (time in 140L..1100L step 40L) {
            live = engine.updateTracked(chosen.box, .95f, time, 1f, .5f, 12f)
        }
        val impostor = chosen.copy(appearance = listOf(0f, 1f, 0f, 0f))
        val vetoed = checkNotNull(engine.observeDetectionEvidence(DetectionFrame(listOf(impostor), 220)))
        assertEquals(TrackingStatus.RECOVERING, vetoed.trackingStatus)
        assertEquals(checkNotNull(live).observedAtMs, vetoed.observedAtMs)
        assertEquals(live.target?.box, vetoed.target?.box)
    }

    @Test fun delayedDetectorVetoesFlowIdentityDriftWithoutRewindingTheLiveBox() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder-v1")
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        engine.update(DetectionFrame(listOf(chosen), 100), 1f, .5f, 12f)
        val moved = NormalizedBox(.41f, .4f, .61f, .6f)
        val live = checkNotNull(engine.updateTracked(moved, .95f, 200, 1f, .5f, 12f))
        val impostor = chosen.copy(box = moved, appearance = listOf(0f, 1f, 0f, 0f))
        val vetoed = checkNotNull(engine.observeDetectionEvidence(DetectionFrame(listOf(impostor), 200)))
        assertEquals(TrackingStatus.RECOVERING, vetoed.trackingStatus)
        assertEquals(live.target!!.box, vetoed.target!!.box)
        assertNull(vetoed.horizontal)
        val flowOnly = checkNotNull(engine.updateTracked(moved, .95f, 300, 1f, .5f, 12f))
        assertEquals(TrackingStatus.RECOVERING, flowOnly.trackingStatus)
        assertNull(flowOnly.horizontal)
        val confirmed = engine.update(DetectionFrame(listOf(chosen.copy(box = moved)), 400), 1f, .5f, 12f)
        assertEquals(TrackingStatus.TRACKING, confirmed.trackingStatus)
        assertEquals(live.trackId, confirmed.trackId)
    }

    @Test fun zoomPreservesIdentityTemplateButResetAndReselectionNeverReuseOldIdentity() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder-v1")
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        val first = engine.update(DetectionFrame(listOf(chosen), 100), 1f, .5f, 12f)
        engine.onZoomChanged(1f, 2f)
        val enlarged = objectAt(width = .4f).copy(appearance = chosen.appearance, appearanceModelId = chosen.appearanceModelId)
        val afterZoom = update(engine, enlarged, time = 500, zoom = 2f)
        assertEquals(first.trackId, afterZoom.trackId)
        assertEquals(TrackingStatus.TRACKING, afterZoom.trackingStatus)
        val other = enlarged.copy(appearance = listOf(0f, 1f, 0f, 0f))
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(other), 600)))
        val reselected = engine.update(DetectionFrame(listOf(other), 600), 2f, .5f, 12f)
        assertNotEquals(first.trackId, reselected.trackId)
        engine.reset()
        val newSession = update(engine, chosen, time = 1)
        assertNotEquals(reselected.trackId, newSession.trackId)
        assertEquals(TargetOrigin.AUTOMATIC, newSession.targetOrigin)
    }

    @Test fun lateSourceMatchedEmbeddingBridgesOnlyContinuousStrongFlowForTheMeasuredLatency() {
        for (weakFlow in listOf(false, true)) {
            val engine = GuidanceEngine()
            val person = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder")
            val first = DetectionFrame(listOf(person), 100)
            assertTrue(engine.selectAt(.5f, .5f, first))
            engine.update(first, 1f, .5f, 12f)
            var state: GuidanceState? = null
            for (t in 200L..2500L step 100L) state = engine.updateTracked(person.box, .99f, t, 1f, .5f, 12f)
            assertEquals(TrackingStatus.RECOVERING, checkNotNull(state).trackingStatus)
            // An actual encoder match at t=900 arrives 1.6 s behind the live flow.
            assertNull(engine.observeDetectionEvidence(DetectionFrame(listOf(person), 900)))
            for (t in 2600L..3800L step 100L) state = engine.updateTracked(person.box,
                if (weakFlow && t == 3700L) .7f else .99f, t, 1f, .5f, 12f)
            assertEquals(if (weakFlow) TrackingStatus.RECOVERING else TrackingStatus.TRACKING,
                checkNotNull(state).trackingStatus)
            assertEquals(3800L, state.observedAtMs)
            for (t in 3900L..4200L step 100L) state = engine.updateTracked(person.box, .99f, t, 1f, .5f, 12f)
            assertEquals(TrackingStatus.RECOVERING, checkNotNull(state).trackingStatus)
        }
    }

    @Test fun prolongedFlowWithoutModelConfirmationPausesActionsUntilAppearanceRefresh() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder-v1")
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        engine.update(DetectionFrame(listOf(chosen), 100), 1f, .5f, 12f)
        for (time in listOf(200L, 500L, 800L, 1100L, 1400L)) {
            assertEquals(TrackingStatus.TRACKING,
                engine.updateTracked(chosen.box, .95f, time, 1f, .5f, 12f)!!.trackingStatus)
        }
        val stale = engine.updateTracked(chosen.box, .95f, 1700, 1f, .5f, 12f)!!
        assertEquals(TrackingStatus.RECOVERING, stale.trackingStatus)
        assertEquals("identity_refresh_due", stale.identityUncertainty)
        assertEquals(1f, stale.recommendedZoom, 0f)
        assertNull(engine.observeDetectionEvidence(DetectionFrame(listOf(chosen), 1600)))
        val refreshed = engine.updateTracked(chosen.box, .95f, 1800, 1f, .5f, 12f)!!
        assertEquals(TrackingStatus.TRACKING, refreshed.trackingStatus)
        assertEquals(stale.trackId, refreshed.trackId)
    }

    @Test fun lostIdentityTemplateIsRebasedWhenTheUserZoomsBeforeTheObjectReturns() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .1f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder-v1")
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        val first = engine.update(DetectionFrame(listOf(chosen), 100), 1f, .5f, 12f)
        assertEquals(TrackingStatus.LOST, update(engine, time = 1800).trackingStatus)
        assertEquals(TrackingStatus.LOST, engine.onZoomChanged(1f, 4f)!!.trackingStatus)
        val zoomed = objectAt(width = .4f).copy(appearance = chosen.appearance, appearanceModelId = chosen.appearanceModelId)
        val recovered = update(engine, zoomed, time = 2000, zoom = 4f)
        assertEquals(TrackingStatus.TRACKING, recovered.trackingStatus)
        assertEquals(first.trackId, recovered.trackId)
    }

    @Test fun missingAndDelayedEvidenceNeverRefreshObservationAge() {
        val engine = GuidanceEngine()
        val chosen = objectAt(width = .25f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder")
        assertTrue(engine.selectAt(.5f, .5f, DetectionFrame(listOf(chosen), 100)))
        assertEquals(100L, update(engine, chosen, time = 100).observedAtMs)
        assertEquals(100L, update(engine, time = 200).observedAtMs)
        engine.observeDetectionEvidence(DetectionFrame(listOf(chosen), 100))
        val restored = engine.updateTracked(chosen.box, .9f, 300, 1f, .5f, 12f)!!
        assertEquals(300L, restored.observedAtMs)
        val uncertain = engine.updateTracked(null, .2f, 400, 1f, .5f, 12f)!!
        assertEquals(300L, uncertain.observedAtMs)
    }

    @Test fun regionMemorySurvivesHoldExpiryAndRestoresSameIdentityOnlyAfterTwoModelFrames() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.3f, .3f, .5f, .5f)
        assertTrue(engine.selectRegion(box, 100))
        val id = engine.currentTrackId!!
        val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "roi-encoder")
        assertNull(engine.observeAppearance(id, 100, listOf(roi)))
        assertTrue(engine.appearanceRequest()!!.hasMemory)
        assertEquals(TrackingStatus.TRACKING, engine.updateTracked(box, .9f, 200, 1f, .5f, 12f)!!.trackingStatus)
        engine.updateTracked(null, .1f, 400, 1f, .5f, 12f)
        val lost = update(engine, time = 2000)
        assertEquals(TrackingStatus.LOST, lost.trackingStatus)
        assertEquals(id, lost.trackId)
        assertTrue(engine.appearanceRequest()!!.searching)
        assertNull(engine.observeAppearance(id, 2100, listOf(roi)))
        val restored = engine.observeAppearance(id, 2500, listOf(roi))!!
        assertEquals(TrackingStatus.TRACKING, restored.trackingStatus)
        assertEquals(id, restored.trackId)
        assertEquals(2500L, restored.observedAtMs)
        assertEquals(box, restored.target!!.box)
        assertFalse(engine.appearanceRequest()!!.searching)
        assertEquals(TrackingStatus.TRACKING, update(engine, time = 2600).trackingStatus)
        assertNull(engine.observeAppearance(id + 1, 2700, listOf(roi)))
    }

    @Test fun delayedInitialRegionAnchorStoresSourceIdentityWithoutClaimingCurrentPosition() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.3f, .3f, .5f, .5f)
        engine.selectRegion(box, 100)
        val id = engine.currentTrackId!!
        engine.updateTracked(null, .1f, 200, 1f, .5f, 12f)
        assertEquals(TrackingStatus.RECOVERING, update(engine, time = 900).trackingStatus)
        val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "roi-encoder")
        assertNull(engine.observeAppearance(id, 100, listOf(roi)))
        assertTrue(engine.appearanceRequest()!!.hasMemory)
        val pending = update(engine, time = 1000)
        assertEquals(TrackingStatus.RECOVERING, pending.trackingStatus)
        assertEquals(100L, pending.observedAtMs)
        assertTrue(pending.targetMemoryReady)
    }

    @Test fun freshRegionalModelRecoveryWorksWithoutInventingLowTextureOpticalFlow() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.3f, .3f, .5f, .5f)
        engine.selectRegion(box, 100)
        val id = engine.currentTrackId!!
        val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "roi-encoder")
        engine.observeAppearance(id, 100, listOf(roi))
        assertNull(engine.observeAppearance(id, 400, listOf(roi)))
        val restored = engine.observeAppearance(id, 800, listOf(roi))!!
        assertEquals(TrackingStatus.TRACKING, restored.trackingStatus)
        assertNull(restored.trackingQuality)
        val cached = update(engine, time = 900)
        assertEquals(TrackingStatus.TRACKING, cached.trackingStatus)
        assertEquals(800L, cached.observedAtMs)
    }

    @Test fun emptyDetectorHeartbeatLeavesTheSameSourceFrameAvailableForRegionFlow() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.55f, .45f, .75f, .65f)
        val centered = NormalizedBox(.4f, .4f, .6f, .6f)
        engine.selectRegion(box, 100)
        val first = checkNotNull(engine.updateTracked(box, .95f, 200, 1f, .5f, 12f))
        val heartbeat = update(engine, time = 300)
        assertSame(first, heartbeat)
        assertEquals(200L, heartbeat.observedAtMs)
        val live = checkNotNull(engine.updateTracked(centered, .93f, 300, 1f, .5f, 12f))
        assertEquals(300L, live.observedAtMs)
        assertTrue(live.target!!.box.centerX < box.centerX)
        assertSame(live, update(engine, time = 300))
        assertNull(engine.updateTracked(box, .93f, 300, 1f, .5f, 12f))
    }

    @Test fun lateRegionIdentityCanBridgeStrongContinuousFlowButCannotRenewItIndefinitely() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.4f, .4f, .6f, .6f)
        val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "encoder")
        engine.selectRegion(box, 100)
        val id = engine.currentTrackId!!
        engine.observeAppearance(id, 100, listOf(roi), wasSearching = false)
        for (t in 200L..2500L step 100L) engine.updateTracked(box, .95f, t, 1f, .5f, 12f)
        // This source image is 1.6 s behind the live stream. It may verify identity only.
        assertNull(engine.observeAppearance(id, 900, listOf(roi), nowMs = 2500, wasSearching = false) {
            throw AssertionError("Continuous appearance must not reseed flow")
        })
        for (t in 2600L..3800L step 100L) {
            val live = engine.updateTracked(box, .95f, t, 1f, .5f, 12f)!!
            assertEquals(TrackingStatus.TRACKING, live.trackingStatus)
            assertEquals(t, live.observedAtMs)
        }
        val weak = engine.updateTracked(box, .7f, 3900, 1f, .5f, 12f)!!
        assertEquals(TrackingStatus.RECOVERING, weak.trackingStatus)
        assertEquals("identity_refresh_due", weak.identityUncertainty)
    }

    @Test fun silentFlowRequestsRegionSearchAndContinuousRequestsCannotReopenAnOcclusion() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.4f, .4f, .6f, .6f)
        val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "encoder")
        engine.selectRegion(box, 100)
        val id = engine.currentTrackId!!
        engine.observeAppearance(id, 100, listOf(roi), wasSearching = false)
        engine.updateTracked(box, .9f, 200, 1f, .5f, 12f)
        assertFalse(engine.appearanceRequest()!!.searching)
        assertEquals(TrackingStatus.RECOVERING, update(engine, time = 900).trackingStatus)
        assertTrue(engine.appearanceRequest()!!.searching)
        engine.updateTracked(null, 0f, 910, 1f, .5f, 12f)
        // A high-quality observation after an interruption might be a background patch.
        val drifted = NormalizedBox(.7f, .25f, .9f, .45f)
        val doubtful = engine.updateTracked(drifted, .95f, 1100, 1f, .5f, 12f)!!
        assertEquals(200L, doubtful.observedAtMs)
        assertEquals(box, doubtful.target?.box)
        assertNull(engine.observeAppearance(id, 1000, listOf(roi), wasSearching = false))
        assertNull(engine.observeAppearance(id, 1100, listOf(roi), wasSearching = false))
        assertEquals(TrackingStatus.LOST, update(engine, time = 1800).trackingStatus)
        assertNull(engine.observeAppearance(id, 2000, listOf(roi), wasSearching = true))
        val recovered = engine.observeAppearance(id, 2400, listOf(roi), wasSearching = true)!!
        assertEquals(TrackingStatus.TRACKING, recovered.trackingStatus)
        assertEquals(id, recovered.trackId)
    }

    @Test fun delayedConfirmedSearchSeedsItsSourceButWaitsForLiveGeometryBeforeActions() {
        val engine = GuidanceEngine()
        val box = NormalizedBox(.55f, .35f, .75f, .55f)
        val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "encoder")
        engine.selectRegion(box, 100)
        val id = engine.currentTrackId!!
        engine.observeAppearance(id, 100, listOf(roi), wasSearching = false)
        engine.updateTracked(null, .1f, 300, 1f, .5f, 12f)
        assertNull(engine.observeAppearance(id, 500, listOf(roi), nowMs = 1450, wasSearching = true))
        var seed: NormalizedBox? = null
        val waiting = engine.observeAppearance(id, 1850, listOf(roi), nowMs = 2700, wasSearching = true) {
            seed = it
        }!!
        assertEquals(box, seed)
        assertEquals(TrackingStatus.RECOVERING, waiting.trackingStatus)
        assertEquals("region_awaiting_live_position", waiting.identityUncertainty)
        assertNull(waiting.horizontal)
        assertEquals(100L, waiting.observedAtMs)
        val replay = engine.updateTracked(box, .95f, 2710, 1f, .5f, 12f)!!
        assertEquals(TrackingStatus.TRACKING, replay.trackingStatus)
        assertEquals(2710L, replay.observedAtMs)
    }

    @Test fun lateRecoverySeedSurvivesDetectorHeartbeatAndResumesSearchIfReplayDoesNotArrive() {
        for (flowArrives in listOf(true, false)) {
            val engine = GuidanceEngine()
            val box = NormalizedBox(.4f, .4f, .6f, .6f)
            val roi = DetectedObject("关注区域", 1f, box, listOf(1f, 0f, 0f, 0f), "encoder")
            engine.selectRegion(box, 100)
            val id = engine.currentTrackId!!
            engine.observeAppearance(id, 100, listOf(roi), wasSearching = false)
            engine.updateTracked(null, 0f, 200, 1f, .5f, 12f)
            assertNull(engine.observeAppearance(id, 300, listOf(roi), nowMs = 2100, wasSearching = true))
            val waiting = engine.observeAppearance(id, 1700, listOf(roi), nowMs = 3500, wasSearching = true) {
                assertEquals(box, it)
            }!!
            assertSame(waiting, update(engine, time = 3550))
            assertNull(engine.appearanceRequest())
            if (flowArrives) {
                val observed = engine.updateTracked(box, .96f, 3550, 1f, .5f, 12f)!!
                assertEquals(3550L, observed.observedAtMs)
                engine.observeAppearance(id, 3550, listOf(roi), wasSearching = false)
                assertEquals(TrackingStatus.TRACKING, engine.updateTracked(box, .96f, 3600, 1f, .5f, 12f)!!.trackingStatus)
            } else {
                assertEquals(TrackingStatus.LOST, update(engine, time = 4200).trackingStatus)
                assertTrue(engine.appearanceRequest()!!.searching)
                assertNull(engine.observeAppearance(id, 4250, listOf(roi), wasSearching = true))
                assertEquals(id, engine.observeAppearance(id, 4800, listOf(roi), wasSearching = true)!!.trackId)
            }
        }
    }

    @Test fun pausedObjectWaitsForNewSameSourceAppearanceAndNeverAcquiresAnUnencodedLookalike() {
        val raw = objectAt(width = .2f, label = "person")
        val person = raw.copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder")
        for (withMemory in listOf(false, true)) {
            val engine = GuidanceEngine()
            val first = DetectionFrame(listOf(if (withMemory) person else raw), 100)
            engine.selectAt(.5f, .5f, first)
            val selected = engine.update(first, 1f, .5f, 12f)
            val paused = engine.interruptSelection(300)!!
            assertEquals(if (withMemory) TrackingStatus.RECOVERING else TrackingStatus.LOST, paused.trackingStatus)
            assertNull(paused.horizontal)
            assertEquals(selected.observedAtMs, paused.observedAtMs)
            assertNull(engine.updateTracked(raw.box, .99f, 310, 1f, .5f, 12f))
            assertSame(paused, engine.update(first.copy(timestampMs = 250), 1f, .5f, 12f))
            val blank = update(engine, time = 400)
            assertNull(blank.target)
            assertEquals(raw.label, engine.identityTarget?.label)
            val bare = DetectionFrame(listOf(raw, person.copy(label = "chair")), 600)
            assertEquals(withMemory, engine.awaitsObjectAppearance(bare))
            val encoded = bare.copy(objects = listOf(person))
            assertFalse(engine.awaitsObjectAppearance(encoded))
            if (withMemory) {
                val seen = engine.update(encoded, 1f, .5f, 12f)
                assertEquals(TrackingStatus.TRACKING, seen.trackingStatus)
                assertEquals(selected.trackId, seen.trackId)
            } else {
                assertEquals(TrackingStatus.LOST, engine.update(bare, 1f, .5f, 12f).trackingStatus)
                assertEquals(TrackingStatus.LOST, engine.update(encoded.copy(timestampMs = 700), 1f, .5f, 12f).trackingStatus)
            }
        }
    }

    @Test fun longPauseExpiresObjectRecoveryAndNewPauseInvalidatesPendingRegionSearch() {
        val engine = GuidanceEngine()
        val person = objectAt(width = .2f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder")
        val first = DetectionFrame(listOf(person), 100)
        engine.selectAt(.5f, .5f, first)
        engine.update(first, 1f, .5f, 12f)
        engine.interruptSelection(300)
        assertEquals(TrackingStatus.LOST, update(engine, person, time = 11000).trackingStatus)

        engine.reset()
        val roi = person.copy(label = "关注区域")
        engine.selectRegion(roi.box, 100)
        val id = engine.currentTrackId!!
        engine.observeAppearance(id, 100, listOf(roi), wasSearching = false)
        engine.updateTracked(null, 0f, 200, 1f, .5f, 12f)
        assertNull(engine.observeAppearance(id, 350, listOf(roi), wasSearching = true))
        engine.interruptSelection(500)
        assertNull(engine.observeAppearance(id, 400, listOf(roi), wasSearching = true))
        assertNull(engine.observeAppearance(id, 600, listOf(roi), wasSearching = true))
        assertEquals(id, engine.observeAppearance(id, 900, listOf(roi), wasSearching = true)!!.trackId)
    }

    @Test fun confirmedDetectorConflictSurvivesLaterEmptyFramesUntilTheMatchingObjectReturns() {
        val engine = GuidanceEngine()
        val original = objectAt(width = .3f).copy(appearance = listOf(1f, 0f, 0f, 0f), appearanceModelId = "encoder")
        val first = DetectionFrame(listOf(original), 100)
        engine.selectAt(.5f, .5f, first)
        val id = engine.update(first, 1f, .5f, 12f).trackId
        val different = original.copy(appearance = listOf(0f, 1f, 0f, 0f))
        assertEquals("detector_identity_conflict", update(engine, different, time = 200).identityUncertainty)
        val missing = update(engine, time = 400)
        assertEquals("detector_identity_conflict", missing.identityUncertainty)
        assertNull(missing.horizontal)
        val restored = update(engine, original, time = 600)
        assertEquals(TrackingStatus.TRACKING, restored.trackingStatus)
        assertEquals(id, restored.trackId)
        assertNull(restored.identityUncertainty)
    }

}
