package com.example.ai_camera.tracking

import android.graphics.Bitmap
import android.test.AndroidTestCase
import com.example.ai_camera.ai.YoloObjectDetector
import com.example.ai_camera.guidance.CloudCropGeometry
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.GuidanceEngine
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.guidance.TrackingStatus
import kotlin.math.roundToInt
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Native OpenCV compatibility and continuity checks; synthetic data is not real-scene accuracy evidence. */
@Suppress("DEPRECATION")
class VisualTrackerInstrumentedTest : AndroidTestCase() {
    fun testTapOutsideDetectorClassesFollowsTranslatedTexture() {
        val source = frame(0)
        val bitmap = Bitmap.createBitmap(IntArray(source.pixels.size) { i ->
            val value = source.pixels[i].toInt() and 255
            0xff000000.toInt() or (value * 0x010101)
        }, source.width, source.height, Bitmap.Config.ARGB_8888)
        val detections = try {
            YoloObjectDetector(context).use { it.detect(bitmap) }
        } finally {
            bitmap.recycle()
        }
        val tapX = .45f
        val tapY = .50f
        assertFalse("The fixture must exercise a tap outside YOLO candidates: $detections",
            detections.any { tapX in it.box.left..it.box.right && tapY in it.box.top..it.box.bottom })
        val detection = DetectionFrame(detections, source.appUptimeMs, cameraSessionId = source.cameraSessionId,
            requestEpoch = source.epoch, sensorTimestampNs = source.sensorTimestampNs)
        val engine = GuidanceEngine()
        assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(tapX, tapY, detection, source.width, source.height))
        val selected = checkNotNull(engine.selectedBox)
        val trackId = checkNotNull(engine.currentTrackId)
        val initial = engine.update(detection, 1f, .5f, 5f)
        assertEquals(TrackingStatus.RECOVERING, initial.trackingStatus)

        val results = LinkedBlockingQueue<TrackingResult>()
        VisualTracker { results.offer(it) }.use { tracker ->
            tracker.submit(source)
            val seed = tracker.seed(selected, detection.sensorTimestampNs, source.epoch, source.cameraSessionId)
            var state = initial
            for (step in 1..12) {
                val observed = frame(step)
                tracker.submit(observed)
                val flow = checkNotNull(results.poll(5, TimeUnit.SECONDS)) { "No native flow for step $step" }
                assertEquals(flow.reason, TrackingResult.Status.TRACKING, flow.status)
                assertEquals(seed, flow.seedId)
                assertEquals(observed.sensorTimestampNs, flow.sensorTimestampNs)
                val box = checkNotNull(flow.box)
                assertEquals(selected.centerX + step.toFloat() / source.width, box.centerX, 2f / source.width)
                assertEquals(selected.centerY, box.centerY, 2f / source.height)
                state = checkNotNull(engine.updateTracked(box, flow.quality, flow.appUptimeMs, 1f, .5f, 5f))
                assertEquals(TrackingStatus.TRACKING, state.trackingStatus)
                assertEquals(TargetOrigin.USER_REGION, state.targetOrigin)
                assertEquals(trackId, state.trackId)
            }
            assertEquals(selected.centerX + 12f / source.width, checkNotNull(state.target).box.centerX, 6f / source.width)
        }
    }

    fun testAdjacentExposuresSurviveSlowDeliveryButARealCameraGapEndsFlow() {
        val results = LinkedBlockingQueue<TrackingResult>()
        val first = frame(0)
        VisualTracker { results.offer(it) }.use { tracker ->
            tracker.submit(first)
            tracker.seed(NormalizedBox(.25f, .25f, .65f, .75f), first.sensorTimestampNs, first.epoch, first.cameraSessionId)
            val delayed = frame(1).copy(sensorTimestampNs = first.sensorTimestampNs + 313_000_000L,
                appUptimeMs = first.appUptimeMs + 1680L)
            tracker.submit(delayed)
            assertEquals(TrackingResult.Status.TRACKING, results.poll(5, TimeUnit.SECONDS)?.status)
            tracker.submit(frame(2).copy(sensorTimestampNs = delayed.sensorTimestampNs + 800_000_000L,
                appUptimeMs = delayed.appUptimeMs + 50L))
            assertEquals("frame_discontinuity", results.poll(5, TimeUnit.SECONDS)?.reason)
        }
    }

    fun testNativeFlowSurvivesRepeatedMotionAndRejectsASessionChange() {
        val results = LinkedBlockingQueue<TrackingResult>()
        val tracker = VisualTracker { results.offer(it) }
        try {
            tracker.submit(frame(0))
            val id = tracker.seed(NormalizedBox(.25f, .25f, .65f, .75f), 1_000_000_000L, 7L, 9)
            var last: TrackingResult? = null
            for (step in 1..24) {
                tracker.submit(frame(step))
                val result = results.poll(5, TimeUnit.SECONDS)
                assertNotNull("native tracking worker stalled at $step", result)
                assertEquals("native tracking at $step: ${result!!.reason}", TrackingResult.Status.TRACKING, result.status)
                assertEquals(id, result.seedId)
                assertTrue(result.featureCount >= 6)
                last = result
            }
            assertTrue("target should follow the translated image", last!!.box!!.centerX > .49f)
            tracker.submit(frame(25).copy(cameraSessionId = 10))
            val discontinuity = results.poll(5, TimeUnit.SECONDS)
            assertNotNull(discontinuity)
            assertEquals(TrackingResult.Status.LOST, discontinuity!!.status)
            assertEquals("frame_discontinuity", discontinuity.reason)
        } finally { tracker.close() }
    }

    fun testCloudAnchorSurvivesOpticalZoomWithClippedBox() {
        val results = LinkedBlockingQueue<TrackingResult>()
        val source = frame(0).copy(zoomRatio = 1.5f)
        VisualTracker { results.offer(it) }.use { tracker ->
            tracker.submit(source)
            val seed = tracker.seed(NormalizedBox(.22f, .24f, .68f, .76f), source.sensorTimestampNs,
                source.epoch, source.cameraSessionId)
            val first = source.copy(sensorTimestampNs = source.sensorTimestampNs + 33_000_000, appUptimeMs = 1033)
            tracker.submit(first)
            val reference = checkNotNull(results.poll(5, TimeUnit.SECONDS)?.anchor)
            assertEquals(seed, reference.seedId)
            assertEquals(reference, tracker.observedAnchorAt(first.sensorTimestampNs, seed))
            val model = checkNotNull(CloudCropGeometry.create(NormalizedBox(.25f, .25f, .75f, .75f),
                reference, reference.zoomRatio, 1f, 5f))
            val w = source.width
            val h = source.height
            val zoomed = first.copy(pixels = ByteArray(w * h) { i ->
                val x = ((i % w - (w - 1) * .5f) / 2 + (w - 1) * .5f).roundToInt()
                val y = ((i / w - (h - 1) * .5f) / 2 + (h - 1) * .5f).roundToInt()
                source.pixels[y * w + x]
            }, zoomRatio = 3f, sensorTimestampNs = first.sensorTimestampNs + 33_000_000, appUptimeMs = 1066)
            tracker.submit(zoomed)
            val result = checkNotNull(results.poll(5, TimeUnit.SECONDS))
            assertEquals(result.reason, TrackingResult.Status.TRACKING, result.status)
            val current = checkNotNull(result.anchor)
            assertEquals(0f, current.box.left, .012f)
            assertEquals(.5f + 2 * (reference.point.x - .5f), current.point.x, .012f)
            assertEquals(.5f + 2 * (reference.point.y - .5f), current.point.y, .012f)
            val crop = checkNotNull(model.project(current))
            assertEquals(1f, crop.width, .001f)
            assertEquals(.5f, crop.centerX, .012f)
            assertEquals(3f, model.targetZoom, .001f)
        }
    }

    fun testLowTextureDoesNotInventAVisibleTrack() {
        val results = LinkedBlockingQueue<TrackingResult>()
        val tracker = VisualTracker { results.offer(it) }
        try {
            val empty = frame(0).copy(pixels = ByteArray(320 * 240) { 80 })
            val detection = DetectionFrame(emptyList(), empty.appUptimeMs, cameraSessionId = empty.cameraSessionId,
                requestEpoch = empty.epoch, sensorTimestampNs = empty.sensorTimestampNs)
            val engine = GuidanceEngine()
            assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(.45f, .5f, detection, empty.width, empty.height))
            tracker.submit(empty)
            tracker.seed(checkNotNull(engine.selectedBox), detection.sensorTimestampNs, empty.epoch, empty.cameraSessionId)
            val result = results.poll(5, TimeUnit.SECONDS)
            assertNotNull(result)
            assertEquals(TrackingResult.Status.LOST, result!!.status)
            assertEquals("insufficient_texture", result.reason)
            assertNull(result.box)
            val state = checkNotNull(engine.updateTracked(result.box, result.quality, result.appUptimeMs, 1f, .5f, 5f))
            assertEquals(TrackingStatus.RECOVERING, state.trackingStatus)
            assertNull(state.horizontal)
            assertNull(state.vertical)
        } finally { tracker.close() }
    }

    fun testDelayedRecoveryUsesOnlyTheHeldSourceFromItsOriginalSession() {
        val results = LinkedBlockingQueue<TrackingResult>()
        val source = frame(0)
        val box = NormalizedBox(.25f, .25f, .65f, .75f)
        VisualTracker { results.offer(it) }.use { tracker ->
            fun next() = checkNotNull(results.poll(5, TimeUnit.SECONDS)) { "Native LK did not respond" }
            tracker.submit(source)
            val original = tracker.seed(box, source.sensorTimestampNs, source.epoch, source.cameraSessionId)
            var last = source
            // Advance 1320 ms. The exact source is now outside the 32-frame ingress history.
            for (step in 1..40) {
                last = frame(step)
                tracker.submit(last)
                val flow = next()
                assertEquals(TrackingResult.Status.TRACKING, flow.status)
                assertEquals(last.sensorTimestampNs, flow.sensorTimestampNs)
            }
            val lastPosition = checkNotNull(tracker.observedBoxAt(last.sensorTimestampNs, original))
            assertNull(tracker.observedBoxAt(last.sensorTimestampNs + 1, original))
            assertNull(tracker.observedBoxAt(last.sensorTimestampNs, original + 1))

            val foreign = source.copy(cameraSessionId = source.cameraSessionId + 1)
            val rejected = tracker.seed(box, source.sensorTimestampNs, source.epoch, source.cameraSessionId,
                recoverySource = foreign)
            val failure = next()
            assertEquals(rejected, failure.seedId)
            assertEquals(TrackingResult.Status.LOST, failure.status)
            assertEquals("seed_frame_unavailable", failure.reason)
            assertNull(tracker.observedBoxAt(last.sensorTimestampNs, original))

            val recovered = tracker.seed(box, source.sensorTimestampNs, source.epoch, source.cameraSessionId,
                recoverySource = source)
            val replayed = next()
            assertEquals(recovered, replayed.seedId)
            assertEquals(replayed.reason, TrackingResult.Status.TRACKING, replayed.status)
            assertEquals(last.sensorTimestampNs, replayed.sensorTimestampNs)
            val observed = checkNotNull(tracker.observedBoxAt(last.sensorTimestampNs, recovered))
            assertEquals(lastPosition.centerX, observed.centerX, 2f / source.width)
            assertEquals(lastPosition.centerY, observed.centerY, 2f / source.height)
            assertEquals(box.centerX + 40f / source.width, observed.centerX, 2f / source.width)
        }
    }

    fun testTapCanSeedFromARecentPreTapFrameBeforeDetectorCompletion() {
        val results = LinkedBlockingQueue<TrackingResult>()
        VisualTracker { results.offer(it) }.use { tracker ->
            val first = frame(0)
            val epoch = first.epoch
            assertNull(tracker.recentFrameForTap(epoch, first.appUptimeMs))
            tracker.submit(first)
            assertNull(tracker.recentFrameForTap(epoch + 1, first.appUptimeMs))
            // With no earlier sample, the nearest exposure after the tap is eligible for 150 ms.
            assertEquals(first.sensorTimestampNs,
                tracker.recentFrameForTap(epoch, first.appUptimeMs - 1)?.sensorTimestampNs)
            assertNull(tracker.recentFrameForTap(epoch, first.appUptimeMs - 151))
            assertEquals(first.sensorTimestampNs,
                tracker.recentFrameForTap(epoch, first.appUptimeMs + 150)?.sensorTimestampNs)
            assertNull(tracker.recentFrameForTap(epoch, first.appUptimeMs + 151))

            val moved = frame(1)
            tracker.submit(moved)
            val tapMs = first.appUptimeMs + 10
            val source = checkNotNull(tracker.recentFrameForTap(epoch, tapMs))
            assertEquals(first.sensorTimestampNs, source.sensorTimestampNs)
            assertEquals(moved.sensorTimestampNs,
                tracker.recentFrameForTap(epoch, moved.appUptimeMs)?.sensorTimestampNs)
            val engine = GuidanceEngine()
            val empty = DetectionFrame(emptyList(), source.appUptimeMs, requestEpoch = epoch,
                cameraSessionId = source.cameraSessionId, sensorTimestampNs = source.sensorTimestampNs)
            assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(.45f, .5f, empty, source.width, source.height))
            val selected = checkNotNull(engine.selectedBox)
            val seed = tracker.seed(selected, source.sensorTimestampNs, epoch, source.cameraSessionId,
                recoverySource = source)
            val flow = checkNotNull(results.poll(5, TimeUnit.SECONDS)) { "Tap-source replay stalled" }
            assertEquals(seed, flow.seedId)
            assertEquals(flow.reason, TrackingResult.Status.TRACKING, flow.status)
            assertEquals(moved.sensorTimestampNs, flow.sensorTimestampNs)
            assertEquals(selected.centerX + 1f / source.width, checkNotNull(flow.box).centerX, .75f / source.width)
        }
    }

    private fun frame(step: Int): GrayFrame {
        val pixels = ByteArray(320 * 240) { 35 }
        // Unique deterministic textured object on an untextured background, translated one pixel/frame.
        for (y in 60 until 180) for (x in 80 until 208) {
            val cellX = (x - 80) / 7
            val cellY = (y - 60) / 7
            val texture = ((cellX * 73 + cellY * 151 + cellX * cellY * 19) xor (cellY shl 3)) and 255
            val shifted = x + step
            if (shifted < 320) pixels[y * 320 + shifted] = (50 + texture * 190 / 255).toByte()
        }
        return GrayFrame(pixels, 320, 240, 1_000_000_000L + step * 33_000_000L,
            1000L + step * 33L, 7L, 9)
    }
}
