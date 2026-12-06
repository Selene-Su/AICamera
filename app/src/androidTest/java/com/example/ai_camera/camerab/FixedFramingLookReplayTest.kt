package com.example.ai_camera.camerab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.nio.ByteBuffer
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.recommendation.AlignedLookTrials
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint
import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackedAnchor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Replay upright SDR JPEGs locally. A crop of the original supplies the aligned view for this fixed test. */
@Suppress("DEPRECATION")
class FixedFramingLookReplayTest : InstrumentationTestCase() {
    fun testRankAndRenderFixedPhotos() {
        val runner = instrumentation as CompatibilityTestRunner
        if (runner.replayArguments.getString("fixedFramingLooks") != "true") return
        val context = runner.targetContext
        val root = File(context.filesDir, "framing-look-replay")
        val manifest = JSONArray(File(root, "manifest.json").readText())
        val audit = runner.replayArguments.getString("decisionTrace") == "true"
        CameraBEngine(context, diagnostics = audit).use { engine ->
            CpuLutCaptureRenderer(LutRepository(context.assets)).use { renderer ->
                val store = PhotoStore(context, renderer)
                for (index in 0 until manifest.length()) {
                    val item = manifest.getJSONObject(index)
                    val id = item.getString("id")
                    require(id.matches(Regex("[a-z0-9_-]+")))
                    val bytes = File(root, "$id.jpg").readBytes()
                    check(CloudFilterTrials.sha256(bytes) == item.getString("sha256"))
                    val source = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try {
                        val output = File(root, "results/$id").apply { mkdirs() }
                        val bounds = item.getJSONArray("subject_box")
                        val box = NormalizedBox(bounds.getDouble(0).toFloat(), bounds.getDouble(1).toFloat(),
                            bounds.getDouble(2).toFloat(), bounds.getDouble(3).toFloat())
                        replay(engine, store, id, index + 1L, source, box, item, output, 3f, audit)
                        if (audit) replay(engine, store, id, index + 1001L, source, box, item,
                            File(output, "fixed").apply { mkdirs() }, 1f, true)
                    } finally { source.recycle() }
                }
            }
        }
    }

    private fun exportPlanes(reference: Bitmap, crop: JSONObject, output: File) {
        val argb = IntArray(reference.width * reference.height)
        reference.getPixels(argb, 0, reference.width, 0, 0, reference.width, reference.height)
        val uri = Uri.Builder()
        for (key in listOf("x", "y", "width", "height")) uri.appendQueryParameter(key, crop.getDouble(key).toString())
        val bytes = checkNotNull(CameraBTrialBatch.render(instrumentation.targetContext.assets, argb, reference.width,
            reference.height, uri.build()) { true })
        val buffer = ByteBuffer.wrap(bytes)
        val w = buffer.int
        val h = buffer.int
        val pixels = IntArray(w*h)
        var index = 0
        while (buffer.hasRemaining()) {
            for (i in pixels.indices) pixels[i] = Integer.rotateRight(buffer.int, 8)
            val plane = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            try {
                File(output, "trial-${index++}.png").outputStream().use { check(plane.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { plane.recycle() }
        }
    }

    private fun replay(engine: CameraBEngine, store: PhotoStore, id: String, frame: Long, source: Bitmap,
                       subject: NormalizedBox, item: JSONObject, output: File, maxZoom: Float, audit: Boolean) {
        val started = SystemClock.elapsedRealtime()
        val scale = minOf(1.0, 480.0 / maxOf(source.width, source.height))
        val small = Bitmap.createScaledBitmap(source, (source.width * scale).roundToInt(), (source.height * scale).roundToInt(), true)
        val gray = GrayFrame(byteArrayOf(0), 1, 1, frame, started, 1, 1, frame)
        val anchor = TrackedAnchor(NormalizedPoint(subject.centerX, subject.centerY), 1f, 1L, 1f, subject, gray)
        val done = CountDownLatch(1)
        val shortSide = minOf(source.width, source.height)
        var geometry: CameraBFramingPlan? = null
        var graded: JSONObject? = null
        try {
            check(engine.submit(small, frame, started, id, item.optString("label", "object"), subject, maxZoom,
                sourceShortSide = shortSide, regionSelection = item.optString("scope") == "part", selectLookComposition = { response ->
                    geometry = CameraBFramingPlan.from(response, frame, anchor, subject, shortSide, maxZoom)
                    geometry?.composition?.getString("id")
                }) { graded = it; done.countDown() })
            check(done.await(90, TimeUnit.SECONDS)) { "$id analysis timeout" }
            if (audit && maxZoom > 1f) {
                File(output, "reference.png").outputStream().use { check(small.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                File(output, "variants.json").writeText(CameraBTrialBatch.manifest().toString())
            }
            if (audit) exportPlanes(small, checkNotNull(geometry?.composition).getJSONObject("crop"), output)
        } finally { if (small !== source) small.recycle() }
        val result = checkNotNull(graded)
        File(output, "response.json").writeText(result.toString())
        val plan = checkNotNull(geometry) { "$id: ${result.optString("reason")}" }
        val groupId = checkNotNull(plan.composition).getString("id")
        val groups = result.getJSONArray("compositions")
        val shifted = result.optJSONObject("guidance")?.optJSONObject("composition")
        val group = shifted?.takeIf { it.optString("id") == groupId }
            ?: (0 until groups.length()).map(groups::getJSONObject).first { it.getString("id") == groupId }
        val ranked = AlignedLookTrials.fromComposition(group)
        check(ranked.isNotEmpty()) { "$id has no graded native recipes" }
        val rect = plan.sourceCrop
        val left = (rect.left * source.width).roundToInt()
        val top = (rect.top * source.height).roundToInt()
        val crop = Bitmap.createBitmap(source, left, top, (rect.right * source.width).roundToInt() - left,
            (rect.bottom * source.height).roundToInt() - top)
        try {
            val verified = AlignedLookTrials.compare(crop, PhotoLook(), ranked, started)
            val winner = verified.first()
            val recipe = LookCatalog.recipe(winner.presetId, checkNotNull(winner.strength))
            fun export(bitmap: Bitmap, look: FilterRecipe, name: String) {
                val owned = checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, true))
                val image = store.renderReview(owned, look, PhotoLook(), false)
                try {
                    File(output, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                } finally { image.recycle() }
            }
            export(crop, recipe, "chosen.jpg")
            if (audit && maxZoom > 1f) {
                val original = LookCatalog.recipe(FilterPresetId.NATURAL)
                export(source, original, "full-original.jpg")
                export(source, recipe, "full-selected.jpg")
                export(crop, original, "crop-original.jpg")
            }
            val record = JSONObject().put("source_sha256", item.getString("sha256")).put("crop",
                JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom))).put("zoom", plan.targetZoom.toDouble())
                .put("group", groupId).put("ranked", group.getJSONArray("looks")).put("recipe", recipe.toShotRecipe())
                .put("verified", JSONArray(verified.map { it.presetId.name }))
                .put("elapsed_ms", SystemClock.elapsedRealtime() - started)
            File(output, "result.json").writeText(record.toString(2))
        } finally { if (crop !== source) crop.recycle() }
    }
}
