package com.example.ai_camera.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.test.InstrumentationTestCase
import com.example.ai_camera.filter.render.CloudFilterTrials
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/** Exports the same camera filter previews for the host's fixed-photo experiment. */
@Suppress("DEPRECATION")
class StaticFilterReplayTest : InstrumentationTestCase() {
    fun testExportCatalogAndPhotos() {
        val runner = instrumentation as com.example.ai_camera.ai.runtime.CompatibilityTestRunner
        if (runner.replayArguments.getString("lookCatalogReplay") == "true") {
            LookCatalogReplay(runner.targetContext).export()
        }
    }

    fun testExportDeviceRenderedTrials() {
        val context = instrumentation.targetContext
        val root = File(context.filesDir, "cloud-eval")
        val cases = File(root, "manifest.json")
        if (!cases.isFile || !File(root, "plan").isDirectory) return
        val samples = JSONArray(cases.readText())
        CloudFilterTrials(context).use { renderer ->
            for (index in 0 until samples.length()) {
                val sample = samples.getJSONObject(index)
                val id = sample.getString("id")
                require(id.matches(Regex("[a-z0-9_-]+")))
                val plan = JSONObject(File(root, "plan/$id.json").readText())
                if (plan.optString("decision") == "need_reframe") continue
                val rect = plan.getJSONArray("crop_rect")
                val original = checkNotNull(BitmapFactory.decodeFile(File(root, "$id.jpg").path))
                try {
                    val left = (rect.getDouble(0) * original.width).roundToInt()
                    val top = (rect.getDouble(1) * original.height).roundToInt()
                    val right = (rect.getDouble(2) * original.width).roundToInt()
                    val bottom = (rect.getDouble(3) * original.height).roundToInt()
                    val frame = Bitmap.createBitmap(original, left, top, right-left, bottom-top)
                    try {
                        val output = File(root, "trials/$id").also { it.mkdirs() }
                        val options = JSONArray()
                        val batch = renderer.render(frame, CloudCameraApi.proposals(plan))
                        for (trial in batch.trials) {
                            File(output, trial.candidateId + ".jpg").writeBytes(trial.jpeg)
                            options.put(JSONObject().put("candidate_id", trial.candidateId)
                                .put("filter_id", trial.recipe.presetId.name).put("strength", trial.recipe.intensity.toDouble())
                                .put("image_sha256", CloudFilterTrials.sha256(trial.jpeg))
                                .put("renderer_version", CloudFilterTrials.RENDERER_VERSION)
                                .put("source_frame_sha256", batch.sourceFrameSha256))
                        }
                        File(output, "options.json").writeText(options.toString())
                        val box = sample.getJSONArray("subject_box")
                        val projected = JSONArray()
                        // Use the actual raster bounds, rounded to whole pixels by Bitmap.createBitmap.
                        for (edge in 0..3) {
                            val x = edge % 2 == 0
                            val offset = if (x) left else top
                            val width = if (x) frame.width else frame.height
                            val source = box.getDouble(edge) * (if (x) original.width else original.height)
                            projected.put(((source - offset) / width).coerceIn(0.0, 1.0))
                        }
                        File(output, "frame.json").writeText(JSONObject().put("subject_box", projected)
                            .put("source_frame_sha256", batch.sourceFrameSha256)
                            .put("renderer_version", CloudFilterTrials.RENDERER_VERSION)
                            .put("actual_zoom", plan.getDouble("target_zoom")).put("stable", true).toString())
                    } finally { if (frame !== original) frame.recycle() }
                } finally { original.recycle() }
            }
        }
    }
}
