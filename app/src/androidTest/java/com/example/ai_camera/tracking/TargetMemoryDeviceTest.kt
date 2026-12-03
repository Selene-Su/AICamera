package com.example.ai_camera.tracking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.VisualEncoder
import com.example.ai_camera.guidance.CompositionAdviceController
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidePresentationController
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.GuidanceEngine
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TrackingStatus
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real native LK + real neural ROI memory, using a fixed public-domain fixture, not field accuracy. */
@Suppress("DEPRECATION")
class TargetMemoryDeviceTest : InstrumentationTestCase() {
    fun testNeuralRegionAnchorSurvivesOcclusionAndRestoresOriginalTrack() {
        val context = instrumentation.targetContext
        val source = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use { BitmapFactory.decodeStream(it) }!!
        val base = Bitmap.createScaledBitmap(source, 320, 240, true)
        val blank = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val different = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).also {
            // A genuinely different image ROI, enlarged from a uniform corner of the same fixture.
            Canvas(it).drawBitmap(base, Rect(0, 0, 32, 24), Rect(0, 0, 320, 240), Paint())
        }
        val results = LinkedBlockingQueue<TrackingResult>()
        val tracker = VisualTracker { results.offer(it) }
        val encoder = VisualEncoder(context)
        val engine = GuidanceEngine()
        var translated: Bitmap? = null
        try {
            val selected = NormalizedBox(.20f, .12f, .80f, .90f)
            assertTrue(engine.selectRegion(selected, 1000))
            val id = engine.currentTrackId!!
            tracker.submit(gray(base, 1000))
            tracker.seed(selected, sensorTime(1000), 7L, 9)
            // Let the worker retain the exact seed image before the latest-only queue advances.
            Thread.sleep(80L)
            var trackedBox = selected
            var minimumQuality = 1f
            for (step in 1..3) {
                translated?.recycle()
                translated = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).also {
                    Canvas(it).drawBitmap(base, step * 2f, 0f, Paint())
                }
                val timestamp = 1000L + step * 40L
                tracker.submit(gray(translated!!, timestamp))
                val result = results.poll(5, TimeUnit.SECONDS)
                assertNotNull("native LK stalled", result)
                assertEquals("native LK: ${result!!.reason}", TrackingResult.Status.TRACKING, result.status)
                trackedBox = result.box!!
                minimumQuality = minOf(minimumQuality, result.quality)
                assertEquals(TrackingStatus.TRACKING,
                    engine.updateTracked(trackedBox, result.quality, timestamp, 1f, .5f, 5f)!!.trackingStatus)
            }
            assertTrue("LK should follow the actual translated portrait", trackedBox.centerX > selected.centerX)
            val observed = translated!!
            fun encoded(bitmap: Bitmap, box: NormalizedBox = trackedBox) = DetectedObject("关注区域", 1f, box,
                encoder.encode(bitmap, RectF(box.left, box.top, box.right, box.bottom)), encoder.modelId)
            val anchor = encoded(observed)
            assertTrue(anchor.appearance!!.size >= 4)
            assertNull(engine.observeAppearance(id, 1120, listOf(anchor), 1f, .5f, 5f))
            assertTrue("neural source-time ROI was not attached", engine.appearanceRequest()!!.hasMemory)

            // Real native failure on an occluded, textureless frame must not erase the selected identity.
            tracker.submit(gray(blank, 1320))
            val occlusion = results.poll(5, TimeUnit.SECONDS)
            assertNotNull("native occlusion result stalled", occlusion)
            assertEquals(TrackingResult.Status.LOST, occlusion!!.status)
            engine.updateTracked(null, 0f, 1320, 1f, .5f, 5f)
            val lost = engine.update(DetectionFrame(emptyList(), 2800), 1f, .5f, 5f)
            assertEquals(TrackingStatus.LOST, lost.trackingStatus)
            assertEquals(id, lost.trackId)
            assertTrue(engine.appearanceRequest()!!.searching)
            val blankRoi = encoded(blank)
            val differentRoi = encoded(different)
            val template = AppearanceTemplate.from(anchor)!!
            val blankSimilarity = AssociationEngine().cosine(template, blankRoi)!!
            val differentSimilarity = AssociationEngine().cosine(template, differentRoi)!!
            assertTrue("blank ROI unexpectedly matches identity: $blankSimilarity", blankSimilarity < .90f)
            assertTrue("different ROI unexpectedly matches identity: $differentSimilarity", differentSimilarity < .90f)
            assertNull(engine.observeAppearance(id, 3000, listOf(blankRoi), 1f, .5f, 5f))
            assertNull(engine.observeAppearance(id, 3200, listOf(differentRoi), 1f, .5f, 5f))
            // Two independently executed model observations must agree before reopening the same track.
            assertNull(engine.observeAppearance(id, 3600, listOf(encoded(observed)), 1f, .5f, 5f))
            val restored = engine.observeAppearance(id, 4000, listOf(encoded(observed)), 1f, .5f, 5f)
            assertNotNull("original neural ROI did not restore", restored)
            assertEquals(TrackingStatus.TRACKING, restored!!.trackingStatus)
            assertEquals(id, restored.trackId)
            assertEquals(4000L, restored.observedAtMs)
            assertEquals(trackedBox, restored.target!!.box)
            File(context.filesDir, "target-memory-compatibility.json").writeText(JSONObject()
                .put("scope", "fixed public-domain portrait: real native LK and real neural image-ROI encoding; no live-scene claim")
                .put("modelId", encoder.modelId).put("actualBackend", encoder.diagnostics()?.actualBackend.toString())
                .put("minimumLkQuality", minimumQuality).put("blankCosine", blankSimilarity)
                .put("differentRoiCosine", differentSimilarity).put("originalTrackId", id)
                .put("restoredTrackId", restored.trackId).put("twoFrameRecovery", true).toString(2))
        } finally {
            tracker.close(); encoder.close()
            translated?.recycle(); different.recycle(); blank.recycle(); base.recycle()
            if (source !== base) source.recycle()
        }
    }

    /** Camera source time advances independently of test execution time. */
    fun testDiagonalRegionStaysAlignedWhileVisibleAndWithdrawsOnRealOcclusion() {
        val engine = GuidanceEngine()
        val advice = CompositionAdviceController()
        val presenter = GuidePresentationController().apply { selectionStarted() }
        val results = LinkedBlockingQueue<TrackingResult>()
        val epoch = 7L
        val session = 9
        val firstMs = 1_000L
        val stepMs = 40L
        val start = DetectionFrame(emptyList(), firstMs, requestEpoch = epoch,
            cameraSessionId = session, sensorTimestampNs = sensorTime(firstMs))
        assertEquals(TargetOrigin.USER_REGION, engine.selectSubjectAt(220f / 320, 165f / 240, start, 320, 240))
        val box = checkNotNull(engine.selectedBox)
        val id = checkNotNull(engine.currentTrackId)
        fun present(state: GuidanceState, now: Long) =
            presenter.present(advice.reduce(state, null, now), null, now, rollDegrees = 0f)
        present(engine.update(start, 1f, .5f, 5f), firstMs)

        val scene = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        val texture = Bitmap.createBitmap(IntArray(80 * 72) { i ->
            val x = (i % 80) / 5
            val y = (i / 80) / 5
            val v = 35 + (((x * 73 + y * 151 + x * y * 19) xor (y shl 3)) and 255) * 200 / 255
            Color.rgb(v, v, v)
        }, 80, 72, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scene)
        fun draw(shift: Int) {
            scene.eraseColor(Color.DKGRAY)
            canvas.drawBitmap(texture, (180 - 4 * shift).toFloat(), (129 - 3 * shift).toFloat(), null)
        }
        try {
            VisualEncoder(instrumentation.targetContext).use { encoder ->
                fun appearance(roi: NormalizedBox) = DetectedObject("关注区域", 1f, roi,
                    encoder.encode(scene, RectF(roi.left, roi.top, roi.right, roi.bottom)), encoder.modelId)
                VisualTracker { results.offer(it) }.use { tracker ->
                    fun measure(now: Long): TrackingResult {
                        tracker.submit(gray(scene, now))
                        val result = checkNotNull(results.poll(5, TimeUnit.SECONDS)) { "No optical flow at $now" }
                        assertEquals(now, result.appUptimeMs)
                        return result
                    }
                    draw(0)
                    tracker.submit(gray(scene, firstMs))
                    val seed = tracker.seed(box, sensorTime(firstMs), epoch, session)
                    var sawDiagonal = false
                    var alignedSince: Long? = null
                    var minQuality = 1f
                    var delayed: DetectedObject? = null
                    var lastMeasured = box
                    val lastStep = 173
                    // Hold at lower right, move diagonally for 15 frames, then hold for six seconds.
                    for (step in 1..lastStep) {
                        val now = firstMs + step * stepMs
                        draw((step - 8).coerceIn(0, 15))
                        val flow = measure(now)
                        assertEquals("source $now: ${flow.reason}", TrackingResult.Status.TRACKING, flow.status)
                        assertEquals(seed, flow.seedId)
                        minQuality = minOf(minQuality, flow.quality)
                        lastMeasured = checkNotNull(flow.box)
                        val heartbeat = start.copy(timestampMs = now, sensorTimestampNs = sensorTime(now))
                        if (step % 4 == 0) {
                            // The detector can finish first on a source frame also sent to optical flow.
                            engine.update(heartbeat, 1f, .5f, 5f)
                        }
                        var state = checkNotNull(engine.updateTracked(lastMeasured, flow.quality, now, 1f, .5f, 5f)) {
                            "Native flow was discarded after detector heartbeat at $now"
                        }
                        if (step % 16 == 4) {
                            val encoded = appearance(lastMeasured)
                            if (step == 68) delayed = encoded
                            else engine.observeAppearance(id, now, listOf(encoded), 1f, .5f, 5f,
                                nowMs = now, wasSearching = false)?.let { state = it }
                        }
                        if (step == 88) {
                            // A newer embedding has already arrived. This one belongs to an image 800 ms older.
                            val stale = engine.observeAppearance(id, firstMs + 68 * stepMs,
                                listOf(checkNotNull(delayed)), 1f, .5f, 5f, nowMs = now, wasSearching = false)
                            assertNull("Delayed evidence moved or interrupted an active region", stale)
                            assertNull("Stale flow rewound the subject", engine.updateTracked(box, 1f, now - 400, 1f, .5f, 5f))
                        }
                        if (step % 4 == 2) {
                            state = engine.update(start.copy(timestampMs = now - stepMs,
                                sensorTimestampNs = sensorTime(now - stepMs)), 1f, .5f, 5f)
                        }
                        assertEquals("Unexpected interruption at $now: ${state.identityUncertainty}",
                            TrackingStatus.TRACKING, state.trackingStatus)
                        assertEquals(id, state.trackId)
                        val shown = present(state, now)
                        if (step <= 8 && shown.phase == GuideVisualPhase.ALIGN) {
                            val dest = checkNotNull(shown.destination)
                            assertTrue("Expected ring below and right", dest.x > .6f && dest.y > .6f)
                            sawDiagonal = true
                        }
                        if (step >= 23 && shown.phase == GuideVisualPhase.ALIGNED && alignedSince == null) alignedSince = now
                        if (alignedSince != null) {
                            assertEquals("Stationary centered subject lost alignment at $now", GuideVisualPhase.ALIGNED, shown.phase)
                            assertEquals(.5f, checkNotNull(shown.subjectBox).centerX, .025f)
                            assertEquals(.5f, checkNotNull(shown.subjectBox).centerY, .025f)
                        }
                    }
                    val lastMs = firstMs + lastStep * stepMs
                    assertTrue("Diagonal cue was never shown", sawDiagonal)
                    val continuousMs = lastMs - checkNotNull(alignedSince) { "Never reached ALIGNED" }
                    assertTrue("Only $continuousMs ms of uninterrupted alignment", continuousMs >= 4_000L)
                    assertTrue("No real appearance anchor", checkNotNull(engine.appearanceRequest()).hasMemory)

                    scene.eraseColor(Color.DKGRAY)
                    val lostMs = lastMs + stepMs
                    val occlusion = measure(lostMs)
                    assertEquals(TrackingResult.Status.LOST, occlusion.status)
                    val interrupted = checkNotNull(engine.updateTracked(occlusion.box, occlusion.quality, lostMs, 1f, .5f, 5f))
                    val withdrawn = present(interrupted, lostMs)
                    assertTrue("Occlusion still allowed capture guidance: ${withdrawn.phase}",
                        withdrawn.phase == GuideVisualPhase.RECOVERING || withdrawn.phase == GuideVisualPhase.LOST)
                    assertNull(withdrawn.destination)
                    val timedOut = engine.update(start.copy(timestampMs = lostMs + 1850L,
                        sensorTimestampNs = sensorTime(lostMs + 1850L)), 1f, .5f, 5f)
                    val expired = present(timedOut, lostMs + 1850L)
                    assertEquals(TrackingStatus.LOST, timedOut.trackingStatus)
                    assertNull(expired.destination)
                    assertNull(engine.observeAppearance(id, lostMs + 1880L, listOf(appearance(lastMeasured)),
                        1f, .5f, 5f, nowMs = lostMs + 1880L, wasSearching = true))

                    draw(15)
                    val again = lostMs + 2080L
                    assertNull(engine.observeAppearance(id, again, listOf(appearance(lastMeasured)), 1f, .5f, 5f,
                        nowMs = again, wasSearching = true))
                    val restored = checkNotNull(engine.observeAppearance(id, again + 320L,
                        listOf(appearance(lastMeasured)), 1f, .5f, 5f, nowMs = again + 320L,
                        wasSearching = true)) { "Original region was not recovered" }
                    assertEquals(TrackingStatus.TRACKING, restored.trackingStatus)
                    assertEquals(id, restored.trackId)
                    val report = JSONObject().put("sourceFrames", lastStep)
                        .put("centeredMs", (lastStep - 23) * stepMs).put("continuouslyAlignedMs", continuousMs)
                        .put("minimumLkQuality", minQuality.toDouble()).put("delayedEmbeddingMs", 800)
                        .put("occlusionPhase", withdrawn.phase.name).put("sourceTrackId", id)
                        .put("recoveredTrackId", restored.trackId).put("encoder", encoder.modelId)
                    instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nREGION_REPLAY $report\n") })
                }
            }
        } finally {
            texture.recycle()
            scene.recycle()
        }
    }

    private fun sensorTime(timestampMs: Long) = timestampMs * 1_000_000L
    private fun gray(bitmap: Bitmap, timestampMs: Long): GrayFrame {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val luminance = ByteArray(pixels.size) { index ->
            val rgb = pixels[index]
            ((((rgb shr 16) and 255) * 77 + ((rgb shr 8) and 255) * 150 + (rgb and 255) * 29) shr 8).toByte()
        }
        return GrayFrame(luminance, bitmap.width, bitmap.height, sensorTime(timestampMs), timestampMs, 7L, 9)
    }
}
