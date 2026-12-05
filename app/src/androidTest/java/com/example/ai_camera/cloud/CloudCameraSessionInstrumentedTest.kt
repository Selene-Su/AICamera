package com.example.ai_camera.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.filter.recommendation.SceneFeatures
import com.example.ai_camera.guidance.*
import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackedAnchor
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Deterministic state/transport regression test. The instrumented live camera test uses the actual backend. */
@Suppress("DEPRECATION")
class CloudCameraSessionInstrumentedTest : InstrumentationTestCase() {
    private val box = NormalizedBox(.2f, .35f, .45f, .68f)
    private val camera = CameraState(ready = true, minZoom = 1f, maxZoom = 5f, zoomRatio = 1.5f)
    private val now get() = SystemClock.uptimeMillis()
    private fun coloredSource() = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.rgb(186, 119, 44))
    }

    fun testAbsoluteZoomThenFreshStableFilterFrame() {
        val server = Server(hold = false)
        val source = coloredSource()
        var looks = emptyList<SelectedLook>()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, { looks = it })
        try {
            ui {
                session.observe(anchor(.3f, .5f, 1.5f, now - 400), now - 400)
                session.observe(anchor(.3f, .5f, 1.5f, now), now)
            }
            offer(session, source, now)
            assertTrue("First upload", server.received.await(5, TimeUnit.SECONDS))
            var guide = guide(session, .3f, .5f)
            for (i in 1..50) {
                if (guide.phase == GuideVisualPhase.ALIGN) break
                SystemClock.sleep(30)
                guide = guide(session, .3f, .5f)
            }
            assertEquals(GuideVisualPhase.ALIGN, guide.phase)
            assertEquals(.4f, guide.destination!!.x, .001f)
            assertNull(guide.recommendedZoom)
            guide(session, .4f, .55f)
            SystemClock.sleep(510)
            val advice = guide(session, .4f, .55f)
            assertEquals(GuideVisualPhase.ZOOM, advice.phase)
            assertEquals(3f, advice.recommendedZoom!!, .001f)
            ui { session.onZoomRequested() }
            assertEquals(1, ui { session.applyingZoomSessionId })
            assertEquals(GuideVisualPhase.SETTLING, guide(session, .3f, .6f, zoom = 3f, settling = true).phase)
            guide(session, .3f, .6f, zoom = 3f)
            assertNull(ui { session.applyingZoomSessionId })
            SystemClock.sleep(510)
            assertEquals(GuideVisualPhase.HOLD_STILL, guide(session, .3f, .6f, zoom = 3f).phase)
            // Zoom has doubled relative to the reference; the same anchored target is now centered.
            // A new off-center observation must request fine alignment, never a second 2× zoom.
            assertEquals(GuideVisualPhase.ALIGN, guide(session, .23f, .6f, zoom = 3f).phase)
            guide(session, .3f, .6f, zoom = 3f)
            SystemClock.sleep(520)
            guide(session, .3f, .6f, zoom = 3f)
            offer(session, source, now + 1, zoom = 3f, luma = .3f)
            SystemClock.sleep(40)
            offer(session, source, now, zoom = 3f, luma = .7f)
            SystemClock.sleep(40)
            assertEquals(1, server.requests)
            offer(session, source, now, zoom = 3f, luma = .71f)
            val deadline = now + 5_000L
            while (ui { looks.isEmpty() } && now < deadline) {
                SystemClock.sleep(25)
                guide(session, .3f, .6f, zoom = 3f)
            }
            assertEquals(2, server.requests)
            assertEquals("NATURAL", ui { looks.single().recipe.presetId.name })
            assertEquals(GuideVisualPhase.ALIGNED, guide(session, .3f, .6f, zoom = 3f).phase)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testResetIgnoresLateCompositionAndTrackingLossPausesGuide() {
        val server = Server(hold = true)
        val source = coloredSource()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, {})
        try {
            ui {
                session.observe(anchor(.3f, .5f, 1.5f, now - 400), now - 400)
                session.observe(anchor(.3f, .5f, 1.5f, now), now)
            }
            offer(session, source, now)
            assertTrue(server.received.await(5, TimeUnit.SECONDS))
            ui { session.reset() }
            server.release.countDown()
            SystemClock.sleep(180)
            assertEquals("请稳住相机，准备参考帧", guide(session, .3f, .5f).message)
            assertEquals(GuideVisualPhase.RECOVERING, guide(session, .3f, .5f, lost = true).phase)
            assertEquals(1, server.requests)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testNewSubjectCanPlanWhileOldSubjectReplyIsPending() {
        val server = Server(hold = true)
        val source = coloredSource()
        var track = 42L
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, id -> id == track }, {}, {})
        try {
            lock(session)
            offer(session, source, now)
            assertTrue(server.received.await(5, TimeUnit.SECONDS))
            ui {
                track = 43L
                session.reset()
                val ts = now
                session.observe(anchor(.36f, .5f, 1.5f, ts - 400), ts - 400)
                session.observe(anchor(.36f, .5f, 1.5f, ts), ts)
            }
            offer(session, source, now, track = 43L, anchorX = .36f)
            server.release.countDown()
            val deadline = now + 5_000L
            var presentation = guide(session, .36f, .5f, track = 43L)
            while (now < deadline && presentation.phase != GuideVisualPhase.ALIGN) {
                SystemClock.sleep(30)
                presentation = guide(session, .36f, .5f, track = 43L)
            }
            assertEquals(GuideVisualPhase.ALIGN, presentation.phase)
            assertEquals(2, server.compositionRequests)
            assertTrue(server.firstReference != server.lastReference)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testChangedLightRechecksTheReadyLookOnTheSameCrop() {
        val server = Server(hold = false, keep = true)
        val source = coloredSource()
        var shown = emptyList<SelectedLook>()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, { shown = it })
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            stableFilterFrames(session, source)
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertTrue(ui { shown.isNotEmpty() })

            val deadline = now + 3_000L
            while (!session.wantsSample && now < deadline) {
                guide(session, .3f, .5f)
                SystemClock.sleep(35)
            }
            assertTrue(session.wantsSample)
            source.eraseColor(Color.rgb(140, 170, 200))
            Canvas(source).drawRect(40f, 0f, 80f, 60f, Paint().apply { color = Color.rgb(165, 135, 105) })
            offer(session, source, now, luma = .69f)
            assertTrue(ui { shown.isEmpty() })
            assertEquals(2, server.requests)
            guide(session, .3f, .5f)
            SystemClock.sleep(40)
            offer(session, source, now, luma = .70f)
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertTrue(ui { shown.isNotEmpty() })
            assertEquals(1, server.compositionRequests)
            assertEquals(3, server.requests)
            assertTrue(server.firstFilterFrame != server.lastFilterFrame)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testFailedPlanningWaitsForRetryAndTakesANewReference() {
        val server = Server(hold = false, failOncePath = "/v1/composition")
        val source = coloredSource()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, {})
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.PAUSED)
            offer(session, source, now)
            assertEquals(1, server.requests)
            assertTrue(ui { session.retryFailedRequest() })
            assertFalse(ui { session.retryFailedRequest() })
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.ALIGN)
            assertEquals(2, server.compositionRequests)
            assertTrue(server.firstReference != server.lastReference)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testFailedFilterComparisonRetriesWithNewStableFrameOnSamePlan() {
        val server = Server(hold = false, failOncePath = "/v1/filters", keep = true)
        val source = coloredSource()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, {})
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            SystemClock.sleep(40)
            offer(session, source, now, luma = .5f)
            SystemClock.sleep(50)
            offer(session, source, now, luma = .51f)
            awaitPhase(session, GuideVisualPhase.PAUSED)
            assertTrue(ui { session.retryFailedRequest() })
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            SystemClock.sleep(40)
            offer(session, source, now, luma = .4f)
            assertEquals(2, server.requests)
            SystemClock.sleep(40)
            offer(session, source, now, luma = .41f)
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertEquals(1, server.compositionRequests)
            assertEquals(3, server.requests)
            assertTrue(server.firstFilterFrame != server.lastFilterFrame)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testShortTrackingGapKeepsPendingFilterComparison() {
        val server = Server(hold = false, keep = true, holdFilters = true)
        val source = coloredSource()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, {})
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            SystemClock.sleep(40)
            offer(session, source, now)
            SystemClock.sleep(40)
            offer(session, source, now)
            assertTrue(server.filterReceived.await(5, TimeUnit.SECONDS))
            assertEquals(GuideVisualPhase.RECOVERING, guide(session, .3f, .5f, lost = true).phase)
            server.filterRelease.countDown()
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertEquals(2, server.requests)
            // A measured change of crop still requires a fresh comparison for the new picture.
            val displaced = guide(session, .2f, .5f)
            assertEquals(GuideVisualPhase.ALIGN, displaced.phase)
            assertNull(displaced.filterPlanId)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testLongTrackingGapReusesInflightComparisonAfterCheckingTheSamePixels() = longGap(changed = false)

    fun testLongTrackingGapReplacesReadyComparisonWhenSceneContentHasChanged() = longGap(changed = true)

    fun testNoValidDraftKeepsOriginalWithoutCallingFilterService() {
        val server = Server(hold = false, keep = true, offerDrafts = false)
        val source = coloredSource()
        var shown = emptyList<SelectedLook>()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, { shown = it })
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            stableFilterFrames(session, source)
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertEquals(1, server.requests)
            val original = ui { shown.single() }
            assertEquals("NATURAL", original.recipe.presetId.name)
            assertFalse(original.automatic)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testUncertainFilterComparisonKeepsOriginalWithoutCallingItARecommendation() {
        val server = Server(hold = false, keep = true, uncertainFilters = true)
        val source = coloredSource()
        var shown = emptyList<SelectedLook>()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, { shown = it })
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            stableFilterFrames(session, source)
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertEquals(2, server.requests)
            val original = ui { shown.single() }
            assertEquals("NATURAL", original.recipe.presetId.name)
            assertFalse(original.automatic)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testZoomAcknowledgedDuringAnchorRecoveryKeepsThePlan() {
        val server = Server(hold = false)
        val source = coloredSource()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, {})
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.ALIGN)
            val attempt = ui { session.onZoomRequested() }
            assertEquals(GuideVisualPhase.RECOVERING, guide(session, .3f, .6f, zoom = 3f, lost = true).phase)
            assertFalse(ui { session.onZoomTimeout(attempt, 3f) })
            assertEquals(1, ui { session.applyingZoomSessionId })
            assertEquals(1, server.requests)
            guide(session, .3f, .6f, zoom = 3f)
            assertNull(ui { session.applyingZoomSessionId })
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    fun testUnconfirmedZoomHasARecoverableExitAndNoFilterUpload() {
        val server = Server(hold = false)
        val source = coloredSource()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, {})
        try {
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.ALIGN)
            val attempt = ui { session.onZoomRequested() }
            assertEquals(GuideVisualPhase.SETTLING, guide(session, .4f, .55f).phase)
            assertFalse(ui { session.onZoomFailed(attempt - 1) })
            assertTrue(ui { session.onZoomTimeout(attempt, 1.5f) })
            awaitPhase(session, GuideVisualPhase.PAUSED)
            assertTrue(ui { session.retryFailedRequest() })
            awaitPhase(session, GuideVisualPhase.ALIGN)
            assertEquals(1, server.requests)
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    private fun longGap(changed: Boolean) {
        val server = Server(hold = false, keep = true, holdFilters = true)
        val source = coloredSource()
        fun drawScene(reversed: Boolean) {
            // Fully clipped display primaries can be identical after gentle grading.
            // Use distinct midtones with the same histogram in the two arrangements.
            source.eraseColor(Color.rgb(71, 113, 161))
            val left = if (reversed) 40f else 0f
            Canvas(source).drawRect(left, 0f, left + 40f, 60f,
                Paint().apply { color = Color.rgb(186, 119, 44) })
        }
        var shown = emptyList<SelectedLook>()
        val session = CloudCameraSession(instrumentation.targetContext, server.url, { _, _ -> true }, {}, { shown = it })
        try {
            drawScene(false)
            lock(session)
            offer(session, source, now)
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            stableFilterFrames(session, source)
            assertTrue(server.filterReceived.await(5, TimeUnit.SECONDS))
            if (changed) {
                server.filterRelease.countDown()
                awaitPhase(session, GuideVisualPhase.ALIGNED)
                assertTrue(ui { shown.isNotEmpty() })
            }
            val paused = guide(session, .3f, .5f, lost = true)
            assertEquals(GuideVisualPhase.RECOVERING, paused.phase)
            assertEquals(if (changed) "p-test" else null, paused.filterPlanId)
            SystemClock.sleep(2600)
            assertEquals(GuideVisualPhase.RECOVERING, guide(session, .3f, .5f, lost = true).phase)
            if (changed) drawScene(true) // Identical global light and colours, different spatial arrangement.
            awaitPhase(session, GuideVisualPhase.HOLD_STILL)
            assertTrue(ui { shown.isEmpty() })
            assertEquals(2, server.requests)
            stableFilterFrames(session, source)
            server.filterRelease.countDown()
            awaitPhase(session, GuideVisualPhase.ALIGNED)
            assertEquals(1, server.compositionRequests)
            assertEquals(if (changed) 3 else 2, server.requests)
            assertEquals("NATURAL", ui { shown.single().recipe.presetId.name })
        } finally { ui { session.close() }; source.recycle(); server.close() }
    }

    private fun stableFilterFrames(session: CloudCameraSession, source: Bitmap) {
        repeat(2) { SystemClock.sleep(40); offer(session, source, now) }
    }

    private fun lock(session: CloudCameraSession) = ui {
        val ts = now
        session.observe(anchor(.3f, .5f, 1.5f, ts - 400), ts - 400)
        session.observe(anchor(.3f, .5f, 1.5f, ts), ts)
    }

    private fun awaitPhase(session: CloudCameraSession, expected: GuideVisualPhase) {
        val deadline = now + 8_000L
        var presentation = guide(session, .3f, .5f)
        while (presentation.phase != expected && now < deadline) {
            SystemClock.sleep(30)
            presentation = guide(session, .3f, .5f)
        }
        assertEquals(presentation.message, expected, presentation.phase)
    }

    private fun anchor(x: Float, y: Float, zoom: Float, ts: Long) = TrackedAnchor(NormalizedPoint(x, y),
        zoom / 1.5f, 8L, zoom, box, GrayFrame(ByteArray(48), 8, 6, ts, ts, 1L, 1, zoomRatio = zoom))

    private fun guide(session: CloudCameraSession, x: Float, y: Float, zoom: Float = 1.5f,
                      settling: Boolean = false, lost: Boolean = false, track: Long = 42L) = ui {
        val ts = now
        session.observe(if (lost) null else anchor(x, y, zoom, ts), ts)
        session.present(GuidanceState(GuidancePhase.CENTERING, DetectedObject("person", .9f, box), null, null,
            zoom, zoom, trackId = track, observedAtMs = ts), ts, zoom, settling)
    }

    private fun offer(session: CloudCameraSession, source: Bitmap, ts: Long, zoom: Float = 1.5f, luma: Float = .5f,
                      track: Long = 42L, anchorX: Float = .3f) {
        val a = anchor(anchorX, if (zoom == 1.5f) .5f else .6f, zoom, ts)
        session.offer(source, DetectionFrame(emptyList(), ts, ts, 1, 1, ts, 4), a, box, track, "person", camera,
            SceneFeatures(ts, luma, .1f, .9f, .2f, 0f, 0f, 0f, .3f), PhotoLook())
        instrumentation.waitForIdleSync()
    }

    private fun <T> ui(task: () -> T): T {
        val future = FutureTask(task)
        instrumentation.runOnMainSync(future)
        return future.get()
    }

    private class Server(hold: Boolean, private val failOncePath: String? = null,
                         private val keep: Boolean = false, holdFilters: Boolean = false,
                         private val offerDrafts: Boolean = true,
                         private val uncertainFilters: Boolean = false) : AutoCloseable {
        private val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val received = CountDownLatch(1)
        val release = CountDownLatch(if (hold) 1 else 0)
        val filterReceived = CountDownLatch(1)
        val filterRelease = CountDownLatch(if (holdFilters) 1 else 0)
        val url = "http://127.0.0.1:${socket.localPort}"
        @Volatile var requests = 0
        @Volatile var compositionRequests = 0
        @Volatile var firstReference: String? = null
        @Volatile var lastReference: String? = null
        @Volatile var firstFilterFrame: String? = null
        @Volatile var lastFilterFrame: String? = null
        private val worker = Thread {
            var failed = false
            while (!socket.isClosed) {
                val peer = try { socket.accept() } catch (_: java.io.IOException) { break }
                peer.use {
                    try {
                        val reader = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val path = reader.readLine().split(" ")[1]
                        var size = 0
                        while (true) {
                            val header = reader.readLine()
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", true)) size = header.substringAfter(':').trim().toInt()
                        }
                        val body = CharArray(size)
                        var n = 0
                        while (n < size) { val k = reader.read(body, n, size - n); check(k > 0); n += k }
                        val request = JSONObject(String(body))
                        requests++
                        val response = JSONObject().put("plan_id", "p-test")
                        for (key in listOf("subject_id", "reference_frame_id", "geometry_version",
                            "session_id", "request_id", "revision")) response.put(key, request.get(key))
                        if (path == "/v1/composition") {
                            compositionRequests++
                            lastReference = request.getString("reference_frame_id")
                            if (firstReference == null) firstReference = lastReference
                            received.countDown()
                            release.await(5, TimeUnit.SECONDS)
                            val anchor = request.getJSONArray("anchor")
                            val target = if (keep) anchor else JSONArray().put((anchor.getDouble(0) - .15) * 2)
                                .put((anchor.getDouble(1) - .2) * 2)
                            val drafts = JSONArray()
                            if (offerDrafts) drafts.put(JSONObject().put("filter_id", "WARM_LIGHT").put("strength", .37))
                            response.put("candidate_id", if (keep) "c0" else "c1")
                                .put("decision", if (keep) "keep" else "refine").put("reason", "test")
                                .put("crop_rect", JSONArray(if (keep) "[0,0,1,1]" else "[0.15,0.2,0.65,0.7]"))
                                .put("center", JSONArray(if (keep) "[0.5,0.5]" else "[0.4,0.45]"))
                                .put("target_zoom", if (keep) 1.5 else 3.0).put("target_anchor", target)
                                .put("reason_code", if (keep) "ORIGINAL_SELECTED" else "CANDIDATE_SELECTED")
                                .put("filter_proposals", drafts)
                        } else {
                            filterReceived.countDown()
                            filterRelease.await(20, TimeUnit.SECONDS)
                            lastFilterFrame = request.getString("frame_id")
                            if (firstFilterFrame == null) firstFilterFrame = lastFilterFrame
                            val original = request.getJSONArray("candidates").getJSONObject(0)
                            original.remove("image_jpeg")
                            response.put("frame_id", request.getString("frame_id"))
                                .put("renderer_version", request.getString("renderer_version"))
                                .put("source_frame_sha256", request.getString("source_frame_sha256"))
                            if (uncertainFilters) {
                                response.put("reason_code", "FILTER_UNCERTAIN").put("selected", JSONArray())
                            } else {
                                response.put("selected", JSONArray().put(original.put("reason", "test")))
                            }
                        }
                        val bytes = response.toString().toByteArray()
                        val status = if (path == failOncePath && !failed) {
                            failed = true
                            "503 Service Unavailable"
                        } else "200 OK"
                        it.getOutputStream().apply {
                            write("HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    } catch (_: java.io.IOException) { /* Reset can close an obsolete request before its response. */ }
                }
            }
        }.apply { isDaemon = true; start() }

        override fun close() { release.countDown(); filterRelease.countDown(); socket.close(); worker.join(2000) }
    }
}
