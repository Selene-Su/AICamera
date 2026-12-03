package com.example.ai_camera.camerab

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Scores the identical static input on the bundled 0.7 Camera B model and its zoom policy. */
@Suppress("DEPRECATION")
class CloudBaselineReplayTest : InstrumentationTestCase() {
    fun testFixedPhotos() {
        val root = File(instrumentation.targetContext.filesDir, "cloud-eval")
        val manifest = File(root, "manifest.json")
        if (!manifest.isFile) return // This host-fed comparison is optional for the normal device suite.
        val cases = JSONArray(manifest.readText())
        val engine = CameraBEngine(instrumentation.targetContext, legacyLooks = true)
        val report = File(root, "legacy.jsonl")
        report.writeText("")
        try {
            for (index in 0 until cases.length()) {
                val sample = cases.getJSONObject(index)
                val id = sample.getString("id")
                require(id.matches(Regex("[a-z0-9_-]+")))
                val bitmap = checkNotNull(BitmapFactory.decodeFile(File(root, "$id.jpg").path))
                val box = sample.getJSONArray("subject_box").let {
                    NormalizedBox(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(),
                        it.getDouble(2).toFloat(), it.getDouble(3).toFloat())
                }
                try {
                    val done = CountDownLatch(1)
                    val start = SystemClock.elapsedRealtime()
                    var reply: JSONObject? = null
                    val accepted = engine.submit(bitmap, index + 1L, start, id, sample.getString("legacy_label"), box, 3f,
                        enableGuidance = false) {
                        reply = it
                        done.countDown()
                    }
                    val row = JSONObject().put("id", id)
                    if (accepted && done.await(90, TimeUnit.SECONDS) && reply?.optString("status") == "ok") {
                        val groups = checkNotNull(reply).getJSONArray("compositions")
                        val ranked = (0 until groups.length()).map {
                            val group = groups.getJSONObject(it)
                            CameraBZoomCandidate(group.getDouble("zoomRatio").toFloat(),
                                group.optDouble("compositionScore").toFloat().takeIf(Float::isFinite))
                        }
                        val zoom = CameraBZoomPolicy.choose(ranked, box, minOf(bitmap.width, bitmap.height))
                        row.put("target_zoom", zoom?.toDouble()).put("compositions", groups)
                    } else {
                        row.put("error", reply?.optString("reason") ?: "WebView analysis unavailable")
                    }
                    row.put("elapsed_ms", SystemClock.elapsedRealtime() - start)
                    report.appendText(row.toString() + "\n")
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            engine.close()
        }
    }
}
