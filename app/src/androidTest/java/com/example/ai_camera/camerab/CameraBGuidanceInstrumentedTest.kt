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
import org.json.JSONArray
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
        val done = CountDownLatch(1)
        val guidance = CameraBGuidance(context, { request, track ->
            request == frame && track == trackId
        }, { done.countDown() })
        val report = JSONObject()
        fun observation(zoom: Float): GuidanceState {
            fun project(x: Float) = .5f + (x - .5f) * zoom
            val box = NormalizedBox(project(selected.left), project(selected.top), project(selected.right), project(selected.bottom))
            return GuidanceState(GuidancePhase.READY, DetectedObject("region", 1f, box),
                null, null, zoom, zoom, targetOrigin = TargetOrigin.USER_REGION, trackId = trackId,
                observedAtMs = SystemClock.uptimeMillis())
        }
        var review: ShotReviewActivity? = null
        var imageFile: File? = null
        try {
            assertEquals(960, fixture.width)
            assertEquals(1280, fixture.height)
            guidance.offer(fixture, frame, observation(1f), selected, 3f)
            assertTrue("B guidance refresh timed out", done.await(75L, TimeUnit.SECONDS))
            val preferred = checkNotNull(guidance.preferred(observation(1f), selection, 1f))
            val candidates = listOf(1f, 1.25f, 1.5f, 2f, 3f).mapNotNull { z ->
                guidance.composition(observation(z), selection, z)
            }
            val scores = candidates.associate { it.getDouble("zoomRatio") to it.getDouble("compositionScore") }
            val peak = scores.values.maxOrNull()
            report.put("scores", JSONObject(scores.mapKeys { it.key.toString() }))
                .put("sdkLeaders", JSONArray(scores.filterValues { it == peak }.keys.toList()))
                .put("preferred", preferred.toDouble())
            assertTrue("Missing usable alternatives: $scores", scores.containsKey(1.0) && scores.containsKey(1.25))
            val group = checkNotNull(guidance.composition(observation(preferred), selection, preferred))
            assertEquals(preferred.toDouble(), group.getDouble("zoomRatio"), .001)
            assertTrue(preferred == 1f || CameraBZoomPolicy.hasSafeMargin(selected, preferred))
            // This near-tie promotes 1.25× on the reference image. A different provider may favor another safe crop.
            if (scores.getValue(1.0) == peak && scores.getValue(1.25) + 7.5 > scores.getValue(1.0) &&
                scores.filterKeys { it > 1.25 }.values.all { it + 12 < scores.getValue(1.25) + 7.5 }) {
                assertEquals("Close 1× comparison should reward the selected detail: $scores", 1.25f, preferred, .001f)
            }
            val looks = group.getJSONArray("looks")
            assertTrue("Missing NIMA measurement", looks.getJSONObject(0).optDouble("lookScore") in 1.0..10.0)
            val filters = (0 until looks.length()).map(looks::getJSONObject)
                .filter { it.getString("role") == "filter" }.map { it.getString("lookId") }
            assertTrue("No graded look in selected group", filters.isNotEmpty())
            assertNull(guidance.composition(observation(preferred), selection + 1, preferred))
            val cropWidth = (fixture.width / preferred).roundToInt()
            val cropHeight = (fixture.height / preferred).roundToInt()
            val framed = Bitmap.createBitmap(fixture, (fixture.width - cropWidth) / 2, (fixture.height - cropHeight) / 2,
                cropWidth, cropHeight)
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
