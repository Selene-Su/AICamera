package com.example.ai_camera.cloud

import android.content.Context
import com.example.ai_camera.camera.PhotoLook
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Base64
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.recommendation.SunnyFilmTrials
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import com.example.ai_camera.filter.render.CloudFilterBatch
import com.example.ai_camera.filter.render.CloudFilterProposal
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint
import com.example.ai_camera.guidance.TargetOrigin
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor
import kotlin.math.abs

internal data class CloudBinding(val subjectId: String, val referenceFrameId: String, val geometryVersion: String) {
    fun json() = JSONObject().put("subject_id", subjectId).put("reference_frame_id", referenceFrameId)
        .put("geometry_version", geometryVersion)

    fun verify(response: JSONObject) {
        require(response.getString("subject_id") == subjectId &&
            response.getString("reference_frame_id") == referenceFrameId &&
            response.getString("geometry_version") == geometryVersion) { "响应不属于当前参考帧" }
    }
}

internal data class CloudRequestIdentity(val sessionId: String, val requestId: String, val revision: Long) {
    fun write(json: JSONObject): JSONObject = json.put("session_id", sessionId)
        .put("request_id", requestId).put("revision", revision)

    fun verify(response: JSONObject) {
        require(response.getString("session_id") == sessionId && response.getString("request_id") == requestId &&
            response.get("revision") is Number && response.getDouble("revision") == revision.toDouble()) {
            "响应不属于当前请求"
        }
    }
}

internal data class PlanAnswer(val planId: String, val reason: String, val crop: NormalizedBox?,
                               val reasonCode: String, val proposals: List<CloudFilterProposal>)
internal data class SelectedLook(val recipe: FilterRecipe, val reason: String, val automatic: Boolean = true)
internal data class FilterAnswer(val looks: List<SelectedLook>, val reasonCode: String, val reason: String)
internal class CloudHttpException(val status: Int, val reasonCode: String = "", val detail: String = "") :
    IOException("服务返回 HTTP $status")

/** One bounded, cancelable request. Images and the provider credential never enter logs. */
internal class CloudCameraApi(private val baseUrl: String, private val context: Context? = null,
                             private val teamUserId: String? = null) {
    @Volatile private var active: HttpURLConnection? = null
    @Volatile private var cancelled = false

    fun cancel(executor: Executor) {
        cancelled = true
        // Change ownership before returning to the UI. Disconnect can block on the socket.
        active?.let { connection -> executor.execute { connection.disconnect() } }
    }

    fun plan(binding: CloudBinding, image: Bitmap, box: NormalizedBox, anchor: NormalizedPoint,
             zoom: Float, minZoom: Float, maxZoom: Float, label: String, flipForPhoto: Boolean,
             identity: CloudRequestIdentity? = null, origin: TargetOrigin = TargetOrigin.USER_OBJECT,
             mirrored: Boolean = false, jointContext: Context? = null, look: PhotoLook = PhotoLook(),
             captureShortSide: Int? = null): PlanAnswer {
        val pixels = photoOrientation(image, flipForPhoto)
        val bytes = try {
            ByteArrayOutputStream().use { out ->
                check(pixels.compress(Bitmap.CompressFormat.JPEG, 90, out))
                out.toByteArray()
            }
        } finally { if (pixels !== image) pixels.recycle() }
        val subject = if (flipForPhoto) mirror(box) else box
        val x = if (flipForPhoto) 1f - anchor.x else anchor.x
        val request = binding.json().put("image_jpeg", encoded(bytes)).put("subject_label", label)
            .put("image_width", image.width).put("image_height", image.height)
            .put("image_orientation", "upright").put("mirrored", mirrored)
            .put("selection_source", if (origin == TargetOrigin.USER_OBJECT) "object" else "region")
            .put("selection_scope", when (origin) {
                TargetOrigin.USER_OBJECT -> "whole"
                TargetOrigin.USER_REGION -> "part"
                TargetOrigin.AUTOMATIC -> "uncertain"
            })
            .put("subject_box", boxArray(subject))
            .put("anchor", array(x, anchor.y)).put("reference_zoom", zoom.toDouble())
            .put("zoom_range", array(minZoom, maxZoom)).put("photo_aspect", image.width.toDouble() / image.height)
        if (identity != null) identity.write(request.put("render_capabilities", capabilities(image, look, label, context)))
        captureShortSide?.let { request.put("capture_short_side", it) }
        if (jointContext != null) request.put("selection_strategy", "joint")
        var response = post("/v1/composition", request, PLAN_TIMEOUT_MS)
        binding.verify(response)
        identity?.verify(response)
        if (response.optString("decision") == "compare") {
            checkNotNull(jointContext)
            val draftId = response.getString("plan_id")
            val crops = response.getJSONArray("candidates")
            val hash = CloudFilterTrials.sha256(bytes)
            require(response.getString("source_sha256") == hash)
            val upright = photoOrientation(image, flipForPhoto)
            val proofs = try {
                CloudFilterTrials(jointContext).use { JointProofs.render(upright, response, it, look, subject, label == "person") }
            } finally { if (upright !== image) upright.recycle() }
            val select = binding.json().put("plan_id", draftId).put("candidates", proofs)
                .put("renderer_version", CloudFilterTrials.RENDERER_VERSION).put("recipe_version", LookCatalog.RECIPE_VERSION)
                .put("source_sha256", hash)
            val selection = checkNotNull(identity).copy(requestId = java.util.UUID.randomUUID().toString())
            response = post("/v1/composition/select", selection.write(select), FILTER_TIMEOUT_MS)
            selection.verify(response)
            require(response.getString("draft_id") == draftId && response.getString("source_sha256") == hash)
            val cropId = response.getString("candidate_id")
            val lookId = response.getString("filter_id")
            require(response.getString("composite_id") == "$cropId/$lookId" &&
                (0 until proofs.length()).map(proofs::getJSONObject).any {
                    it.getString("crop_id") == cropId && it.getString("filter_id") == lookId
                })
            val expectedCrop = (0 until crops.length()).map(crops::getJSONObject).single {
                it.getString("candidate_id") == cropId
            }.getJSONArray("crop_rect")
            val finalCrop = response.getJSONArray("crop_rect")
            require((0..3).all { abs(finalCrop.getDouble(it) - expectedCrop.getDouble(it)) < .00001 })
        }
        binding.verify(response)
        val id = response.getString("plan_id").also { require(it.isNotBlank()) }
        val reason = response.getString("reason").take(240)
        val reasonCode = response.optString("reason_code")
        val decision = response.getString("decision")
        if (decision == "need_reframe") {
            require(response.isNull("candidate_id") && response.isNull("crop_rect") &&
                response.isNull("target_anchor") && response.isNull("target_zoom"))
            return PlanAnswer(id, reason, null, reasonCode, emptyList())
        }
        val candidate = response.getString("candidate_id")
        require((decision == "keep" && candidate == "c0") ||
            (decision == "refine" && candidate.isNotBlank() && candidate != "c0"))
        val rect = response.getJSONArray("crop_rect")
        require(rect.length() == 4)
        val crop = NormalizedBox(rect.number(0), rect.number(1), rect.number(2), rect.number(3))
        require(crop.width > 0f && crop.height > 0f && abs(crop.width - crop.height) < .001f &&
            x in crop.left..crop.right && anchor.y in crop.top..crop.bottom)
        if (captureShortSide != null && decision == "refine") {
            require(crop.width * captureShortSide / maxOf(1f, zoom) >= 480f - .001f)
        }
        if (decision == "keep") require(crop == NormalizedBox(0f, 0f, 1f, 1f))
        val center = response.getJSONArray("center")
        val computedZoom = zoom / crop.width
        require(center.length() == 2 && abs(center.number(0) - crop.centerX) < .001f &&
            abs(center.number(1) - crop.centerY) < .001f && computedZoom in minZoom..maxZoom &&
            abs(response.getDouble("target_zoom") / computedZoom - 1) < .001)
        if (identity != null || response.has("target_anchor")) {
            val point = response.getJSONArray("target_anchor")
            require(point.length() == 2 && abs(point.number(0) - (x - crop.left) / crop.width) < .001f &&
                abs(point.number(1) - (anchor.y - crop.top) / crop.height) < .001f) { "响应的目标锚点与取景框不一致" }
        }
        return PlanAnswer(id, reason, if (flipForPhoto) mirror(crop) else crop, reasonCode, proposals(response))
    }

    fun filters(binding: CloudBinding, identity: CloudRequestIdentity, planId: String, frameId: String,
                batch: CloudFilterBatch, box: NormalizedBox, actualZoom: Float,
                flipForPhoto: Boolean): FilterAnswer {
        val trials = batch.trials
        val candidates = JSONArray()
        trials.forEach { trial ->
            candidates.put(JSONObject().put("candidate_id", trial.candidateId).put("filter_id", trial.recipe.presetId.name)
                .put("strength", trial.recipe.intensity.toDouble()).put("image_jpeg", encoded(trial.jpeg))
                .put("image_sha256", CloudFilterTrials.sha256(trial.jpeg))
                .put("renderer_version", CloudFilterTrials.RENDERER_VERSION)
                .put("source_frame_sha256", batch.sourceFrameSha256))
        }
        val frameBox = if (flipForPhoto) mirror(box) else box
        val request = binding.json().put("plan_id", planId).put("frame_id", frameId).put("candidates", candidates)
            .put("subject_box", boxArray(frameBox)).put("actual_zoom", actualZoom.toDouble()).put("stable", true)
            .put("renderer_version", CloudFilterTrials.RENDERER_VERSION)
            .put("source_frame_sha256", batch.sourceFrameSha256)
        val response = post("/v1/filters", identity.write(request), FILTER_TIMEOUT_MS)
        binding.verify(response)
        identity.verify(response)
        require(response.getString("plan_id") == planId && response.getString("frame_id") == frameId &&
            response.getString("renderer_version") == CloudFilterTrials.RENDERER_VERSION)
        val selected = response.getJSONArray("selected")
        val reasonCode = response.optString("reason_code")
        val reason = response.optString("reason").take(240)
        if (selected.length() == 0) {
            require(reasonCode.isNotBlank())
            return FilterAnswer(emptyList(), reasonCode, reason)
        }
        require(response.getString("source_frame_sha256") == batch.sourceFrameSha256) { "响应不属于当前滤镜源帧" }
        require(selected.length() in 1..2)
        val candidateIds = mutableSetOf<String>()
        val looks = (0 until selected.length()).map { index ->
            val choice = selected.getJSONObject(index)
            val id = choice.getString("candidate_id")
            require(candidateIds.add(id))
            val trial = trials.single { it.candidateId == id }
            require(choice.getString("filter_id") == trial.recipe.presetId.name &&
                abs(choice.getDouble("strength") - trial.recipe.intensity) < .00001)
            SelectedLook(trial.recipe, choice.getString("reason").take(240))
        }
        // Controls identify filter cards by preset. Retain the first accepted strength per preset.
        return FilterAnswer(looks.distinctBy { it.recipe.presetId }, reasonCode, reason)
    }

    private fun post(path: String, payload: JSONObject, timeoutMs: Long): JSONObject {
        if (baseUrl == CloudBackendSettings.PERSONAL) {
            if (cancelled) throw IOException("请求已结束")
            return PersonalCloud.request(checkNotNull(context), path, payload)
        }
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        active = connection
        try {
            if (cancelled) throw IOException("请求已结束")
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val team = teamUserId?.let { userId ->
                context?.let(TeamAccountStore::current)?.takeIf { it.address == baseUrl && it.user.id == userId }
                    ?: throw CloudHttpException(401, "AUTH_REQUIRED")
            }
            team?.let { connection.setRequestProperty("Authorization", "Bearer " + it.token) }
            connection.connectTimeout = 8_000
            connection.readTimeout = timeoutMs.toInt()
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            if (code != 200) {
                if (code == 401 && team != null && context != null) TeamAccountStore.invalidate(context, team.token)
                val error = teamHttpError(connection, code)
                throw CloudHttpException(code, error.reasonCode, error.detail)
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally { active = null; connection.disconnect() }
    }

    companion object {
        const val PLAN_TIMEOUT_MS = 45_000L
        const val FILTER_TIMEOUT_MS = 32_000L
        val DEGRADED = setOf("UPSTREAM_TIMEOUT", "UPSTREAM_RATE_LIMITED", "UPSTREAM_UNAVAILABLE", "INVALID_MODEL_OUTPUT")

        fun photoOrientation(source: Bitmap, flip: Boolean): Bitmap = if (!flip) source else
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, Matrix().apply { setScale(-1f, 1f) }, false)

        fun proposals(response: JSONObject): List<CloudFilterProposal> {
            val rows = response.optJSONArray("filter_proposals") ?: return emptyList()
            return (0 until minOf(5, rows.length())).mapNotNull { index ->
                val item = rows.optJSONObject(index) ?: return@mapNotNull null
                val id = FilterPresetId.entries.firstOrNull { it.name == item.optString("filter_id") }
                val strength = (item.opt("strength") as? Number)?.toFloat() ?: return@mapNotNull null
                if (id != null && id in CloudFilterTrials.PRESETS && CloudFilterTrials.validStrength(strength)) {
                    CloudFilterProposal(id, strength)
                } else null
            }.distinct()
        }

        private fun capabilities(image: Bitmap, style: PhotoLook, label: String, context: Context?): JSONObject {
            val daylight = if (context != null && android.os.Build.VERSION.SDK_INT >= 33) {
                CpuLutCaptureRenderer(LutRepository(context.assets, 6)).use { renderer ->
                    SunnyFilmTrials.rank(image, style, renderer, 0L, label == "person")
                }
            } else emptyList()
            val offers = if (daylight.isEmpty()) LookCatalog.looks.filter { it.presetId != FilterPresetId.NATURAL }
                .map { it to it.defaultStrength } else daylight.map { LookCatalog.definition(it.presetId) to checkNotNull(it.strength) }
            val filters = JSONArray()
            for ((look, strength) in offers) {
                filters.put(JSONObject().put("filter_id", look.presetId.name).put("look_id", look.lookId)
                    .put("family", look.family).put("default_strength", strength.toDouble())
                    .put("strength_min", .001).put("strength_max", 1.0).put("strength_step", .001))
            }
            return JSONObject().put("renderer_version", CloudFilterTrials.RENDERER_VERSION)
                .put("recipe_version", LookCatalog.RECIPE_VERSION).put("filters", filters)
        }

        private fun mirror(box: NormalizedBox) = NormalizedBox(1f - box.right, box.top, 1f - box.left, box.bottom)
        private fun boxArray(box: NormalizedBox) = array(box.left, box.top, box.right, box.bottom)
        private fun array(vararg values: Float) = JSONArray().apply { values.forEach { put(it.toDouble()) } }
        private fun JSONArray.number(index: Int) = (get(index) as Number).toFloat().also { require(it.isFinite() && it in 0f..1f) }
        private fun encoded(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}
