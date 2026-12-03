package com.example.ai_camera.camerab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.render.CameraBLook
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Render the actual locally ranked SDK candidates with the same code as the app's photo review. */
@Suppress("DEPRECATION")
class StaticDeviceLookReplayTest : InstrumentationTestCase() {
    fun testRenderRankedLooks() {
        if ((instrumentation as CompatibilityTestRunner).replayArguments.getString("renderRankedLooks") != "true") return
        val context = instrumentation.targetContext
        val root = File(context.filesDir, "cloud-eval")
        val manifest = JSONArray(File(root, "manifest.json").readText())
        val results = File(root, "legacy.jsonl").readLines().map(::JSONObject).associateBy { it.getString("id") }
        assertEquals(manifest.length(), results.size)
        val identity = FilterCatalog.recipe(FilterPresetId.NATURAL, 0f)
        CpuLutCaptureRenderer(LutRepository(context.assets)).use { renderer ->
            val store = PhotoStore(context, renderer)
            for (i in 0 until manifest.length()) {
                val sample = manifest.getJSONObject(i)
                val id = sample.getString("id")
                require(id.matches(Regex("[a-z0-9_-]+")))
                val source = File(root, "$id.jpg")
                val sha = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString("") { "%02x".format(it) }
                assertEquals(sample.getString("sha256"), sha)
                val result = results.getValue(id)
                val groups = result.getJSONArray("compositions")
                val output = File(root, "device-looks/$id").also { it.mkdirs() }
                val frame = checkNotNull(BitmapFactory.decodeFile(source.path))
                try {
                    val renderedGroups = JSONArray()
                    var selectedPath: String? = null
                    for (groupIndex in 0 until groups.length()) {
                        val group = groups.getJSONObject(groupIndex)
                        val crop = group.getJSONObject("crop")
                        val x = crop.getDouble("x")
                        val y = crop.getDouble("y")
                        val right = x + crop.getDouble("width")
                        val bottom = y + crop.getDouble("height")
                        val leftPx = (x * frame.width).roundToInt()
                        val topPx = (y * frame.height).roundToInt()
                        val width = (right * frame.width).roundToInt() - leftPx
                        val height = (bottom * frame.height).roundToInt() - topPx
                        val cropped = Bitmap.createBitmap(frame, leftPx, topPx, width, height)
                        val looks = group.getJSONArray("looks")
                        val options = JSONArray()
                        try {
                            for (lookIndex in 0 until looks.length()) {
                                val row = looks.getJSONObject(lookIndex)
                                val original = row.getString("role") == "original"
                                val recipe = if (original) null else checkNotNull(CameraBLook.fromRecommendation(row))
                                val fileName = "crop-${groupIndex + 1}-look-${lookIndex + 1}.jpg"
                                val owned = checkNotNull(cropped.copy(Bitmap.Config.ARGB_8888, true))
                                val image = store.renderReview(owned, identity, PhotoLook(), watermark = false, sdkLook = recipe)
                                try {
                                    File(output, fileName).outputStream().use {
                                        check(image.compress(Bitmap.CompressFormat.JPEG, 95, it))
                                    }
                                } finally { image.recycle() }
                                val variant = JSONObject(row.toString()).put("file", fileName)
                                    .put("appliedStrength", recipe?.intensity ?: 0.0)
                                options.put(variant)
                                if (result.getDouble("target_zoom") == group.getDouble("zoomRatio") &&
                                    row.getString("lookId") == group.getString("recommendedLookId")) selectedPath = fileName
                            }
                        } finally { if (cropped !== frame) cropped.recycle() }
                        renderedGroups.put(JSONObject(group.toString()).put("looks", options)
                            .put("crop_rect", JSONArray(listOf(x, y, right, bottom))))
                    }
                    val report = JSONObject().put("id", id).put("sourceSha256", sha)
                        .put("target_zoom", result.getDouble("target_zoom"))
                        .put("groups", renderedGroups).put("selectedFile", checkNotNull(selectedPath))
                    File(output, "render.json").writeText(report.toString(2))
                } finally { frame.recycle() }
            }
        }
    }
}
