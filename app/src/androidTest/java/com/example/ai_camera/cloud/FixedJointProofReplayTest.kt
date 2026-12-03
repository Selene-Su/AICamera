package com.example.ai_camera.cloud

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.util.Base64
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Exports the production shortlist for explicit, host-provided public regression fixtures. */
@Suppress("DEPRECATION")
class FixedJointProofReplayTest : InstrumentationTestCase() {
    fun testExportShortlists() {
        val runner = instrumentation as CompatibilityTestRunner
        if (runner.replayArguments.getString("fixedJointProofs") != "true") return
        val root = File(runner.targetContext.filesDir, "cloud-eval")
        val manifest = JSONArray(File(root, "manifest.json").readText())
        CloudFilterTrials(runner.targetContext).use { renderer ->
            for (i in 0 until manifest.length()) {
                val row = manifest.getJSONObject(i)
                val id = row.getString("id")
                require(id.matches(Regex("[a-z0-9_-]+")))
                val plan = JSONObject(File(root, "plan/$id.json").readText())
                if (plan.optString("decision") != "compare") continue
                val imageBytes = File(root, "$id.jpg").readBytes()
                check(CloudFilterTrials.sha256(imageBytes) == plan.getString("source_sha256"))
                val image = checkNotNull(BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size))
                try {
                    val bounds = row.getJSONArray("subject_box")
                    val box = NormalizedBox(bounds.getDouble(0).toFloat(), bounds.getDouble(1).toFloat(),
                        bounds.getDouble(2).toFloat(), bounds.getDouble(3).toFloat())
                    val start = SystemClock.elapsedRealtime()
                    val proofs = JointProofs.render(image, plan, renderer, PhotoLook(), box, row.getString("label") == "person")
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val dest = File(root, "proofs/$id").also { it.mkdirs() }
                    for (j in 0 until proofs.length()) {
                        val proof = proofs.getJSONObject(j)
                        val bytes = Base64.decode(proof.remove("image_jpeg") as String, Base64.DEFAULT)
                        check(CloudFilterTrials.sha256(bytes) == proof.getString("image_sha256"))
                        val file = File(dest, "proof-$j.jpg")
                        file.writeBytes(bytes)
                        proof.put("file", file.name)
                    }
                    File(dest, "shortlist.json").writeText(JSONObject().put("proofs", proofs)
                        .put("render_ms", elapsed).toString())
                } finally { image.recycle() }
            }
        }
    }
}
