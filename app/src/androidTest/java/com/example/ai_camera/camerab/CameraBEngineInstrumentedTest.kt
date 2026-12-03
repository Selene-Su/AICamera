package com.example.ai_camera.camerab

import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.webkit.WebView
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Suppress("DEPRECATION")
class CameraBEngineInstrumentedTest : InstrumentationTestCase() {
    fun testOfflineWebViewModelsReturnZoomsAndGradedLooks() {
        val context = instrumentation.targetContext
        // Full-resolution terrace scene from the web prototype, with its original subject box.
        val fixture = instrumentation.context.assets.open("runtime/camera_b_terrace.jpg").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val engine = CameraBEngine(context)
        val cases = JSONArray()
        val report = JSONObject().put("model", Build.MODEL).put("android", Build.VERSION.RELEASE)
            .put("webView", if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.versionName else null)
            .put("fixture", "camera_b_terrace.jpg").put("sourceWidth", fixture.width).put("sourceHeight", fixture.height)
            .put("cases", cases)
        fun analyze(id: Long, box: NormalizedBox, guidance: Boolean): JSONObject {
            val done = CountDownLatch(1)
            var response: JSONObject? = null
            val start = SystemClock.elapsedRealtime()
            assertTrue(engine.submit(fixture, id, start, "terrace", "person", box, 3f, enableGuidance = guidance) {
                response = it
                done.countDown()
            })
            assertTrue("offline analysis timed out", done.await(75, TimeUnit.SECONDS))
            val result = checkNotNull(response) { "Bundled SDK/WebView could not return an analysis" }
            cases.put(JSONObject().put("timeMs", SystemClock.elapsedRealtime() - start).put("response", result))
            assertEquals(result.toString(), "ok", result.optString("status"))
            assertEquals(id.toString(), result.getString("sourceFrameId"))
            return result
        }
        try {
            val subject = NormalizedBox(.495f, .22f, .745f, .90f)
            val groups = analyze(41L, subject, guidance = false).getJSONArray("compositions")
            val rows = (0 until groups.length()).map { groups.getJSONObject(it) }
            assertTrue(rows.any { it.getDouble("zoomRatio") == 1.0 })
            assertTrue(rows.any { it.getDouble("zoomRatio") == 1.25 })
            for (group in rows) {
                val looks = group.getJSONArray("looks")
                assertEquals("original", looks.getJSONObject(0).getString("role"))
                assertTrue("NIMA score missing", looks.getJSONObject(0).optDouble("lookScore") in 1.0..10.0)
                assertTrue("No LUT candidate for terrace portrait", looks.length() > 1)
                assertEquals("filter", looks.getJSONObject(1).getString("role"))
            }
            val edge = analyze(42L, NormalizedBox(.015f, .015f, .745f, .91f), guidance = false)
                .getJSONArray("compositions")
            assertEquals(1, edge.length())
            assertEquals(1.0, edge.getJSONObject(0).getDouble("zoomRatio"), 0.0)
            // At 1.25× this portrait touches the centered crop's lower edge. Automatic mode
            // scores the full frame and admits zoom candidates only when the subject has margins.
            val automatic = analyze(43L, subject, guidance = true)
            assertEquals("model", automatic.getString("framingStatus"))
            val automaticGroups = automatic.getJSONArray("compositions")
            assertEquals(1, automaticGroups.length())
            val fullFrame = automaticGroups.getJSONObject(0)
            assertEquals(1.0, fullFrame.getDouble("zoomRatio"), 0.0)
            assertTrue(fullFrame.getDouble("compositionScore") > 0)
            assertTrue(fullFrame.getJSONArray("looks").length() > 1)
            report.put("passed", true)
        } finally {
            File(context.filesDir, "camera-b-offline.json").writeText(report.toString(2))
            fixture.recycle()
            engine.close()
        }
    }
}
