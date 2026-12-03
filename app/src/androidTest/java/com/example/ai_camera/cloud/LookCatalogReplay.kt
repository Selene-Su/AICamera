package com.example.ai_camera.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.camera.ShotRecords
import com.example.ai_camera.camera.canonicalRecipe
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.CloudFilterProposal
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.filter.render.ColorMatrixPreviewRenderer
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import com.example.ai_camera.review.loadShotThumbnail
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Exercises the same frame, preview and publication entry points used by the camera. */
internal class LookCatalogReplay(private val context: Context) {
    private val root = File(context.filesDir, "cloud-eval")

    fun export() {
        val samples = JSONArray(File(root, "manifest.json").readText())
        CpuLutCaptureRenderer(LutRepository(context.assets)).use { capture ->
            val store = PhotoStore(context, capture)
            CloudFilterTrials(context).use { trials ->
                for (index in 0 until samples.length()) {
                    val sample = samples.getJSONObject(index)
                    val id = sample.getString("id")
                    require(id.matches(Regex("[a-z0-9_-]+")))
                    val source = File(root, "$id.jpg")
                    val hash = source.inputStream().use(::hashStream)
                    check(hash == sample.getString("sha256"))
                    val output = File(root, "catalog/$id").also { check(it.mkdirs()) }
                    val frame = checkNotNull(loadShotThumbnail(context, Uri.fromFile(source), 768, srgb = true))
                    val report = JSONObject().put("source_sha256", hash)
                        .put("renderer_version", LookCatalog.RENDERER_VERSION)
                    val probe = LookCatalog.recipe(FilterPresetId.valueOf(sample.getString("probe")))
                    try {
                        val looks = JSONArray()
                        for (preset in LookCatalog.presets) {
                            val recipe = LookCatalog.recipe(preset)
                            val started = SystemClock.elapsedRealtime()
                            val candidate = trials.renderCandidate(frame, recipe)
                            try {
                                val preview = ColorMatrixPreviewRenderer.renderOffscreen(frame, recipe)
                                val owned = checkNotNull(frame.copy(Bitmap.Config.ARGB_8888, true))
                                val exported = store.renderReview(owned, recipe, PhotoLook(), false)
                                try {
                                    firstDifference(candidate, preview)?.let { error("$id/$preset trial vs preview: $it") }
                                    firstDifference(candidate, exported)?.let { error("$id/$preset trial vs export: $it") }
                                } finally {
                                    if (preview !== frame) preview.recycle()
                                    exported.recycle()
                                }
                                check(trials.renderCandidate(frame, LookCatalog.recipe(preset, 0f)) === frame)
                                check((preset == FilterPresetId.NATURAL) == (firstDifference(frame, candidate) == null))
                                looks.put(recipeRecord(recipe).put("comparison_ms", SystemClock.elapsedRealtime() - started)
                                    .put("lossless_paths_equal", true).put("zero_strength_identity", true))
                                File(output, "${preset.name}.png").outputStream().use {
                                    check(candidate.compress(Bitmap.CompressFormat.PNG, 100, it))
                                }
                            } finally { if (candidate !== frame) candidate.recycle() }
                        }
                        report.put("looks", looks)
                        val batch = trials.render(frame, listOf(CloudFilterProposal(probe.presetId, probe.intensity)))
                        check(batch.trials.any { it.recipe == probe })
                        val offered = JSONArray()
                        for (trial in batch.trials) {
                            val pix = trials.renderCandidate(frame, trial.recipe)
                            try {
                                val encoded = ByteArrayOutputStream().use {
                                    check(pix.compress(Bitmap.CompressFormat.JPEG, 92, it))
                                    it.toByteArray()
                                }
                                check(encoded.contentEquals(trial.jpeg))
                                File(output, "${trial.candidateId}.jpg").writeBytes(trial.jpeg)
                                offered.put(recipeRecord(trial.recipe).put("candidate_id", trial.candidateId))
                            } finally { if (pix !== frame) pix.recycle() }
                        }
                        report.put("offered", offered).put("trial_source_sha256", batch.sourceFrameSha256)
                    } finally { frame.recycle() }
                    exportPhoto(source, output, sample, store, probe, report)
                    File(output, "render.json").writeText(report.toString(2))
                }
            }
        }
    }

    private fun exportPhoto(source: File, output: File, sample: JSONObject, store: PhotoStore,
                            recipe: FilterRecipe, report: JSONObject) {
        val owned = mutableListOf<Uri>()
        try {
            val start = SystemClock.elapsedRealtime()
            val saved = store.save(source, recipe)
            saved.originalUri?.let(owned::add)
            saved.filteredUri?.let(owned::add)
            check(saved.filteredSaved) { "Export failed: ${saved.error}" }
            report.put("capture_export_ms", SystemClock.elapsedRealtime() - start)
            val original = checkNotNull(saved.originalUri)
            val capture = checkNotNull(saved.filteredUri)
            check(uriHash(original) == sample.getString("sha256")) { "Original bytes changed" }
            val photo = File(output, "capture.jpg")
            read(capture).use { input -> photo.outputStream().use { input.copyTo(it) } }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photo.path, bounds)
            check(bounds.outWidth == sample.getInt("width") && bounds.outHeight == sample.getInt("height"))
            val beforeCopy = SystemClock.elapsedRealtime()
            // Even when review opens the derivative directly it must resolve its neutral source.
            val copy = store.saveReviewCopy(capture, recipe, false, PhotoLook(), PhotoFormat.JPEG)
            owned += copy
            val copyMillis = SystemClock.elapsedRealtime() - beforeCopy
            val hash = photo.inputStream().use(::hashStream)
            check(uriHash(copy) == hash) { "Shot and copy from original differ" }
            val stored = checkNotNull(ShotRecords(context).read(copy))
            check(stored.getString("original_uri") == original.toString())
            check(stored.getJSONObject("recipe").canonicalRecipe() == recipe)
            report.put("capture_recipe", stored.getJSONObject("recipe")).put("capture_sha256", hash)
                .put("copy_matches_capture", true).put("copy_export_ms", copyMillis)
                .put("width", bounds.outWidth).put("height", bounds.outHeight)
        } finally {
            owned.forEach { uri ->
                if (uri.scheme == "file") File(checkNotNull(uri.path)).delete()
                else context.contentResolver.delete(uri, null, null)
                ShotRecords(context).remove(uri)
            }
        }
    }

    /** Compare decoded SDR RGBA values independently of Bitmap row padding and opaque-alpha flags. */
    private fun firstDifference(first: Bitmap, second: Bitmap): String? {
        if (first.width != second.width || first.height != second.height) return "different dimensions"
        val left = IntArray(first.width)
        val right = IntArray(first.width)
        for (y in 0 until first.height) {
            first.getPixels(left, 0, first.width, 0, y, first.width, 1)
            second.getPixels(right, 0, second.width, 0, y, second.width, 1)
            if (!left.contentEquals(right)) {
                val x = left.indices.first { left[it] != right[it] }
                return "($x, $y): ${left[x].toUInt().toString(16)} vs ${right[x].toUInt().toString(16)}"
            }
        }
        return null
    }

    private fun recipeRecord(recipe: FilterRecipe) = recipe.toShotRecipe().put("preset", recipe.presetId.name)

    private fun read(uri: Uri) = checkNotNull(context.contentResolver.openInputStream(uri))
    private fun uriHash(uri: Uri) = read(uri).use(::hashStream)
    private fun hashStream(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
