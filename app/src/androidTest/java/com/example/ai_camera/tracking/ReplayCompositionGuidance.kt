package com.example.ai_camera.tracking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.example.ai_camera.camera.ZoomTransitionGate
import com.example.ai_camera.camerab.CameraBEngine
import com.example.ai_camera.camerab.CameraBFramingPlan
import com.example.ai_camera.cloud.CloudBinding
import com.example.ai_camera.cloud.CloudCameraApi
import com.example.ai_camera.cloud.CloudCameraSession
import com.example.ai_camera.cloud.CloudRequestIdentity
import com.example.ai_camera.cloud.PlanAnswer
import com.example.ai_camera.guidance.CloudCropGeometry
import com.example.ai_camera.guidance.GuidePoint
import com.example.ai_camera.guidance.GuideSource
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot

/** Step replay freezes source time during one real plan request; fixture optics then drive the guide. */
internal class ReplayCompositionGuidance(
    private val endpoint: String?, private val sequenceId: String, private val engine: CameraBEngine?,
) : AutoCloseable {
    init { require((endpoint == null) == (engine != null)) }
    val reportKey = if (engine == null) "cloud" else "deviceComposition"
    private var devicePlan: CameraBFramingPlan? = null
    private var deviceAction: String? = null
    private var framingStatus: String? = null
    private var automaticGain: Double? = null
    internal data class Reference(val record: ReplayFrame, val anchor: TrackedAnchor,
                                  val track: Long, val label: String, val origin: TargetOrigin, val binding: CloudBinding)
    private var stableStart: TrackedAnchor? = null
    private var reference: Reference? = null
    private var answer: PlanAnswer? = null
    private var geometry: CloudCropGeometry? = null
    private var failure: String? = null
    private var invalidated = false
    private var elapsed = 0L
    private var alignedSince: Long? = null
    private var lastSampleMs: Long? = null
    private var offeredZoomAt: Float? = null
    private var applyingZoomSince: Long? = null
    private val zoomGate = ZoomTransitionGate()
    private var zoomToken: Long? = null
    private var lastZoom = 1f

    fun select(record: ReplayFrame, anchor: TrackedAnchor?, state: GuidanceState?): Reference? {
        if (reference != null) return null
        val track = state?.trackId
        val label = state?.target?.label
        if (anchor == null || track == null || label == null) {
            stableStart = null
            return null
        }
        val start = stableStart
        if (start == null || start.seedId != anchor.seedId ||
            hypot(start.point.x - anchor.point.x, start.point.y - anchor.point.y) > .025f ||
            abs(start.zoomRatio / anchor.zoomRatio - 1f) > .02f) {
            stableStart = anchor
            return null
        }
        if (anchor.frame.appUptimeMs - start.frame.appUptimeMs < 120L) return null
        val ids = CloudBinding("$sequenceId-$track", "frame-${record.index}-${record.sensorTimestampNs}",
            "replay-upright-v1-${anchor.frame.width}x${anchor.frame.height}")
        return Reference(record, anchor, track, label, state.targetOrigin, ids).also { reference = it }
    }

    fun request(ref: Reference) {
        val started = SystemClock.elapsedRealtime()
        try {
            val bitmap = checkNotNull(BitmapFactory.decodeFile(ref.record.path.path))
            try {
                if (engine != null) requestDevicePlan(engine, bitmap, ref)
                else {
                    val identity = CloudRequestIdentity(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 1L)
                    val response = CloudCameraApi(checkNotNull(endpoint)).plan(ref.binding, bitmap, ref.anchor.box,
                        ref.anchor.point, ref.anchor.zoomRatio, .5f, 5f, ref.label, false, identity, ref.origin)
                    answer = response
                    check(response.reasonCode !in CloudCameraApi.DEGRADED) { "Cloud planning failed: ${response.reasonCode}" }
                    geometry = response.crop?.let { rect ->
                        checkNotNull(CloudCropGeometry.create(rect, ref.anchor, ref.anchor.zoomRatio, .5f, 5f)) {
                            "unreachable cloud crop"
                        }
                    }
                }
            } finally { bitmap.recycle() }
        } catch (e: Exception) {
            failure = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
        } finally {
            elapsed = SystemClock.elapsedRealtime() - started
        }
    }

    private fun requestDevicePlan(engine: CameraBEngine, bitmap: Bitmap, ref: Reference) {
        val result = CompletableFuture<JSONObject?>()
        val frame = ref.anchor.frame
        val referenceZoom = ref.anchor.zoomRatio
        val shortSide = (minOf(bitmap.width, bitmap.height) / maxOf(1f, referenceZoom)).toInt().coerceAtLeast(1)
        check(engine.submit(bitmap, frame.frameId, frame.appUptimeMs, ref.track.toString(),
            ref.label, ref.anchor.box, 5f, referenceZoom = referenceZoom, sourceShortSide = shortSide,
            selectLookComposition = { framing ->
                CameraBFramingPlan.from(framing, frame.frameId, ref.anchor, ref.anchor.box, shortSide, 5f)
                    ?.composition?.optString("id")?.takeIf(String::isNotEmpty)
            }) { result.complete(it) }) { "B SDK rejected input" }
        val response = checkNotNull(result.get(75, TimeUnit.SECONDS)) { "B SDK did not return a result" }
        framingStatus = response.optString("framingStatus").takeIf { it.isNotEmpty() }
        devicePlan = checkNotNull(CameraBFramingPlan.from(response, frame.frameId, ref.anchor, ref.anchor.box,
            shortSide, 5f)) { "B SDK did not return an executable composition" }
        val guidance = response.optJSONObject("guidance")
        deviceAction = guidance?.optString("direction")
        automaticGain = guidance?.optDouble("scoreGain")?.takeIf(Double::isFinite)
    }

    private val planId: String? get() = answer?.planId ?: devicePlan?.let { "b-${reference?.binding?.referenceFrameId}" }
    private val targetZoom: Float? get() = devicePlan?.targetZoom ?: geometry?.targetZoom
    private fun atTargetZoom(actual: Float) = devicePlan?.atZoom(actual)
        ?: geometry?.let { abs(actual / it.targetZoom - 1f) <= .012f } ?: false

    /** Use reported optics and two fresh detector frames to admit identity evidence again, as in CameraX. */
    fun beforeFrame(record: ReplayFrame, sourceTime: Long): Boolean {
        val target = targetZoom
        val offered = offeredZoomAt
        // Infer a simulated tap only after a zoom suggestion and observed lens movement toward it.
        if (offered != null && target != null && abs(record.zoom - offered) > .001f &&
            abs(record.zoom - target) < abs(offered - target)) {
            applyingZoomSince = record.timestampMs
            zoomToken = zoomGate.beginRequest()
        }
        offeredZoomAt = null
        val changed = abs(record.zoom - lastZoom) > .001f
        lastZoom = record.zoom
        if (zoomGate.isBlocking && changed) zoomGate.onZoomReported(sourceTime)
        zoomToken?.let { token ->
            if (atTargetZoom(record.zoom)) {
                zoomGate.completeRequest(token, sourceTime, true)
                zoomToken = null
            } else if (record.timestampMs - checkNotNull(applyingZoomSince) > CloudCameraSession.ZOOM_TIMEOUT_MS) {
                failure = "Zoom did not reach its recommended value"
                zoomGate.completeRequest(token, sourceTime, false)
                zoomToken = null
            }
        }
        return changed && zoomGate.isBlocking
    }

    val zoomSettling get() = zoomGate.isBlocking
    fun acceptDetectorFrame(time: Long) = zoomGate.acceptFrame(time)

    fun sample(record: ReplayFrame, anchor: TrackedAnchor?, state: GuidanceState?): Pair<GuidancePresentation, JSONObject> {
        val ref = reference
        var projected: NormalizedBox? = null
        val pause = when {
            failure != null -> "request_failed"
            invalidated -> "plan_invalidated"
            ref == null -> "awaiting_stable_reference"
            geometry == null && devicePlan == null -> "need_reframe"
            state?.trackId != null && state.trackId != ref.track -> "subject_changed"
            zoomSettling -> "zoom_settling"
            anchor == null || state?.trackId == null -> "tracking_unavailable"
            anchor.seedId != ref.anchor.seedId -> "anchor_changed"
            else -> {
                projected = devicePlan?.project(anchor) ?: geometry?.project(anchor, record.zoom)
                if (projected == null) "geometry_mismatch" else null
            }
        }
        if (pause == "subject_changed" || pause == "anchor_changed" ||
            (engine == null && pause == "geometry_mismatch")) invalidated = true
        val rect = projected
        val offset = rect?.let { hypot(it.centerX - .5f, it.centerY - .5f) }
        val aligned = rect != null && (devicePlan?.aligned(rect) ?: (checkNotNull(offset) <= .032f))
        val ready = aligned && (devicePlan == null || (anchor != null && devicePlan?.safeToZoom(anchor) == true))
        val gap = lastSampleMs?.let { record.timestampMs - it }
        if (!ready) alignedSince = null
        else if (alignedSince == null || (devicePlan != null && (gap == null || gap !in 0L..600L)))
            alignedSince = record.timestampMs
        lastSampleMs = record.timestampMs
        val held = alignedSince?.let { record.timestampMs - it >= 450L } == true
        val phase = when {
            pause == "awaiting_stable_reference" -> GuideVisualPhase.ANALYZING
            pause == "zoom_settling" -> GuideVisualPhase.SETTLING
            pause == "tracking_unavailable" || pause == "geometry_mismatch" -> GuideVisualPhase.RECOVERING
            pause != null -> GuideVisualPhase.PAUSED
            !aligned -> GuideVisualPhase.ALIGN
            !held -> if (devicePlan != null) GuideVisualPhase.HOLD_STILL else GuideVisualPhase.ALIGN
            !atTargetZoom(record.zoom) -> GuideVisualPhase.ZOOM
            else -> GuideVisualPhase.ALIGNED
        }
        if (phase == GuideVisualPhase.ZOOM) offeredZoomAt = record.zoom
        val ui = GuidancePresentation(phase, subjectBox = state?.target?.box, cropFrame = rect,
            destination = rect?.let { GuidePoint(it.centerX, it.centerY) },
            recommendedZoom = targetZoom?.takeIf { phase == GuideVisualPhase.ZOOM },
            source = GuideSource.MODEL_FRAMING, message = pause ?: phase.name)
        val json = JSONObject().put("actualZoom", record.zoom.toDouble())
            .put("planId", planId ?: JSONObject.NULL)
            .put("targetZoom", targetZoom?.toDouble() ?: JSONObject.NULL)
            .put("anchor", anchor?.let { pair(it.point.x, it.point.y) } ?: JSONObject.NULL)
            .put("anchorScale", anchor?.scale?.toDouble() ?: JSONObject.NULL)
            .put("virtualCenter", ui.destination?.let { pair(it.x, it.y) } ?: JSONObject.NULL)
            .put("cropRect", rect?.json() ?: JSONObject.NULL)
            .put("reticle", pair(ui.reticle.x, ui.reticle.y))
            .put("alignmentError", offset?.toDouble() ?: JSONObject.NULL)
            .put("phase", ui.phase.name).put("pauseReason", pause ?: JSONObject.NULL)
            .put("invalidated", invalidated)
        return ui to json
    }

    fun report(): JSONObject = JSONObject().put("planningRequests", if (reference == null) 0 else 1)
        .put(if (engine == null) "httpElapsedMs" else "analysisElapsedMs", elapsed).put("failure", failure ?: JSONObject.NULL)
        .put("reason", answer?.reason ?: JSONObject.NULL).put("reasonCode", answer?.reasonCode ?: JSONObject.NULL)
        .put("planId", planId ?: JSONObject.NULL)
        .put("referenceIndex", reference?.record?.index ?: JSONObject.NULL)
        .put("subjectId", reference?.binding?.subjectId ?: JSONObject.NULL)
        .put("referenceFrameId", reference?.binding?.referenceFrameId ?: JSONObject.NULL)
        .put("geometryVersion", reference?.binding?.geometryVersion ?: JSONObject.NULL)
        .put("referenceZoom", reference?.anchor?.zoomRatio?.toDouble() ?: JSONObject.NULL)
        .put("referenceSubjectBox", reference?.anchor?.box?.json() ?: JSONObject.NULL)
        .put("referenceCrop", (devicePlan?.sourceCrop ?: geometry?.rect)?.json() ?: JSONObject.NULL)
        .put("referenceAnchor", reference?.anchor?.let { pair(it.point.x, it.point.y) } ?: JSONObject.NULL)
        .also { report ->
            if (engine != null) report.put("offset", devicePlan?.offset ?: JSONObject.NULL)
                .put("direction", deviceAction ?: JSONObject.NULL).put("scoreGain", automaticGain ?: JSONObject.NULL)
                .put("framingStatus", framingStatus ?: JSONObject.NULL)
        }

    override fun close() { engine?.close() }

    private fun pair(x: Float, y: Float) = JSONArray(listOf(x.toDouble(), y.toDouble()))
    private fun NormalizedBox.json() = JSONArray(listOf(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()))
}
