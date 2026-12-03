package com.example.ai_camera.cloud

import android.net.Uri
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Exports a selected static crop from its full-resolution pixels through the photo store. */
@Suppress("DEPRECATION")
class FixedSelectedExportTest : InstrumentationTestCase() {
    fun testExportFrozenSelection() {
        val runner = instrumentation as CompatibilityTestRunner
        if (runner.replayArguments.getString("fixedSelectedExport") != "true") return
        val context = runner.targetContext
        val root = File(context.filesDir, "cloud-eval")
        val rows = JSONArray(File(root, "manifest.json").readText())
        CpuLutCaptureRenderer(LutRepository(context.assets)).use { renderer ->
            val store = PhotoStore(context, renderer)
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.getString("id")
                require(id.matches(Regex("[a-z0-9_-]+")))
                val preset = FilterPresetId.valueOf(row.getString("filter_id"))
                val strength = row.getDouble("strength").toFloat()
                val recipe = if (row.getBoolean("legacy")) FilterCatalog.recipe(preset, strength).copy(useColorMatrix = true)
                    else LookCatalog.recipe(preset, strength)
                val start = SystemClock.elapsedRealtime()
                val uri = store.saveReviewCopy(Uri.fromFile(File(root, "$id.jpg")), recipe, false, PhotoLook(), PhotoFormat.JPEG)
                try {
                    val saveMs = SystemClock.elapsedRealtime() - start
                    val dest = File(root, "final/$id").also { it.mkdirs() }
                    checkNotNull(context.contentResolver.openInputStream(uri)).use { source ->
                        File(dest, "photo.jpg").outputStream().use { output -> source.copyTo(output) }
                    }
                    File(dest, "export.json").writeText(JSONObject().put("filter_id", preset.name)
                        .put("strength", strength.toDouble()).put("save_ms", saveMs)
                        .put("bytes", File(dest, "photo.jpg").length()).toString())
                } finally { context.contentResolver.delete(uri, null, null) }
            }
        }
    }
}
