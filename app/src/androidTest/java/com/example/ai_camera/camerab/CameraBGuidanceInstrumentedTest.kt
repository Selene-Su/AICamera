package com.example.ai_camera.camerab

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import com.example.ai_camera.ShotReviewActivity
import com.example.ai_camera.review.ShotReviewModel
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.GuidancePhase
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.NormalizedPoint
import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackedAnchor
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@Suppress("DEPRECATION")
class CameraBGuidanceInstrumentedTest : InstrumentationTestCase() {
    fun testStillLifeRecommendationReachesReview() {
        val context = instrumentation.targetContext
        val selected = NormalizedBox(.39f, .42f, .65f, .60f)
        val trackId = 17L
        val selection = 23L
        val fixture = instrumentation.context.assets.open("runtime/camera_b_still_life.jpg").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val frame = DetectionFrame(emptyList(), SystemClock.uptimeMillis(), frameId = 81L,
            requestEpoch = 1L, cameraSessionId = 2, sensorTimestampNs = 81_000_000L, selectionId = selection)
        val done = CountDownLatch(2)
        val guidance = CameraBGuidance(context, { request, track ->
            request == frame && track == trackId
        }, { done.countDown() })
        val report = JSONObject()
        val gray = GrayFrame(ByteArray(80*60),80,60,frame.sensorTimestampNs,frame.timestampMs,
            frame.requestEpoch,frame.cameraSessionId)
        val reference = TrackedAnchor(NormalizedPoint(selected.centerX,selected.centerY),1f,4L,1f,selected,gray)
        fun observation(anchor: TrackedAnchor) = GuidanceState(GuidancePhase.READY,
            DetectedObject("region",1f,anchor.box),null,null,anchor.zoomRatio,anchor.zoomRatio,
            targetOrigin = TargetOrigin.USER_REGION, trackId = trackId, observedAtMs = anchor.frame.appUptimeMs)
        fun observe(zoom: Float, cx: Float, cy: Float): TrackedAnchor {
            val now = SystemClock.uptimeMillis()
            fun x(v: Float) = .5f + (v-cx)*zoom
            fun y(v: Float) = .5f + (v-cy)*zoom
            val box = NormalizedBox(x(selected.left),y(selected.top),x(selected.right),y(selected.bottom))
            val current = reference.copy(point = NormalizedPoint(x(selected.centerX),y(selected.centerY)),
                box = box, scale = zoom, zoomRatio = zoom, frame = gray.copy(sensorTimestampNs = now*1_000_000,
                    appUptimeMs = now, zoomRatio = zoom))
            guidance.observe(current)
            return current
        }
        var review: ShotReviewActivity? = null
        var imageFile: File? = null
        try {
            assertEquals(960, fixture.width)
            assertEquals(1280, fixture.height)
            guidance.offer(fixture, frame, observation(reference), reference, 3f)
            assertTrue("B guidance refresh timed out", done.await(75L, TimeUnit.SECONDS))
            var current = observe(1f,.5f,.5f)
            fun guide() = checkNotNull(guidance.present(observation(current),selection,current.zoomRatio,SystemClock.uptimeMillis()))
            val crop = checkNotNull(guide().cropFrame)
            val preferred = 1f/crop.width
            current = observe(1f,crop.centerX,crop.centerY)
            assertFalse(guide().phase == GuideVisualPhase.ZOOM)
            SystemClock.sleep(470L)
            current = observe(1f,crop.centerX,crop.centerY)
            if (preferred > 1.015f) {
                assertEquals(GuideVisualPhase.ZOOM,guide().phase)
                current = observe(1f, crop.centerX + .07f, crop.centerY)
                assertEquals(GuideVisualPhase.ZOOM, guide().phase)
                assertEquals(GuideVisualPhase.ZOOM, guidance.present(null, selection, 1f, SystemClock.uptimeMillis())?.phase)
                assertNull(guidance.composition(observation(current), selection,1f))
                assertEquals(true,guidance.requestZoom(observation(current),selection,1f,preferred))
                current = observe(preferred,crop.centerX,crop.centerY)
            }
            val group = checkNotNull(guidance.composition(observation(current), selection, preferred))
            assertEquals(preferred.toDouble(), group.getDouble("zoomRatio"), .001)
            report.put("preferred",preferred.toDouble()).put("crop",crop.toString())
            val looks = group.getJSONArray("looks")
            assertTrue("Missing NIMA measurement", looks.getJSONObject(0).optDouble("lookScore") in 1.0..10.0)
            val filters = (0 until looks.length()).map(looks::getJSONObject)
                .filter { it.getString("role") == "filter" }.map { it.getString("lookId") }
            assertTrue("No graded look in selected group", filters.isNotEmpty())
            assertNull(guidance.composition(observation(current), selection + 1, preferred))
            val cropWidth = (fixture.width / preferred).roundToInt()
            val cropHeight = (fixture.height / preferred).roundToInt()
            val framed = Bitmap.createBitmap(fixture,
                (fixture.width * crop.left).roundToInt().coerceIn(0,fixture.width-cropWidth),
                (fixture.height * crop.top).roundToInt().coerceIn(0,fixture.height-cropHeight),cropWidth,cropHeight)
            val dir = File(context.filesDir, "Pictures").also { it.mkdirs() }
            val file = File.createTempFile("camera-b-guidance-", ".jpg", dir)
            imageFile = file
            try { file.outputStream().use { check(framed.compress(Bitmap.CompressFormat.JPEG, 95, it)) } }
            finally { if (framed !== fixture) framed.recycle() }
            val intent = Intent(context, ShotReviewActivity::class.java).apply {
                data = FileProvider.getUriForFile(context, context.packageName + ".photos", file)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ShotReviewActivity.attachCameraBLooks(this, group)
            }
            val activity = instrumentation.startActivitySync(intent) as ShotReviewActivity
            review = activity
            var available = emptyList<String>()
            instrumentation.runOnMainSync {
                val model = ViewModelProvider(activity)[ShotReviewModel::class.java]
                available = model.candidates.toList()
                val chosen = filters.first()
                if (chosen in available && model.selected != chosen) model.select(chosen)
            }
            assertTrue("B filters missing in shot review: $available", available.containsAll(filters))
            val deadline = SystemClock.uptimeMillis() + 15_000L
            var painted = false
            while (!painted && SystemClock.uptimeMillis() < deadline) {
                instrumentation.runOnMainSync {
                    val model = ViewModelProvider(activity)[ShotReviewModel::class.java]
                    painted = model.selected == filters.first() && model.ready && model.image != null
                }
                if (!painted) SystemClock.sleep(50L)
            }
            assertTrue("B preview did not render in shot review", painted)
            report.put("reviewFilter", filters.first()).put("passed", true)
        } finally {
            review?.let { instrumentation.runOnMainSync { it.finish() } }
            instrumentation.waitForIdleSync()
            imageFile?.delete()
            fixture.recycle()
            guidance.close()
            File(context.filesDir, "camera-b-guidance.json").writeText(report.toString(2))
        }
    }
}
