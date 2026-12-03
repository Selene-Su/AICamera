package com.example.ai_camera.tracking

import android.graphics.BitmapFactory
import android.os.SystemClock
import com.example.ai_camera.cloud.CloudBinding
import com.example.ai_camera.cloud.CloudCameraApi
import com.example.ai_camera.cloud.PlanAnswer
import com.example.ai_camera.guidance.CloudCropGeometry
import com.example.ai_camera.guidance.GuidePoint
import com.example.ai_camera.guidance.GuideSource
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot

/** Step replay freezes source time during one real plan request; fixture optics then drive the guide. */
internal class CloudReplayGuidance(private val endpoint: String, private val sequenceId: String) {
    internal data class Reference(val record: ReplayFrame, val anchor: TrackedAnchor,
                                  val track: Long, val label: String, val binding: CloudBinding)
    private var stableStart: TrackedAnchor? = null
    private var reference: Reference? = null
    private var answer: PlanAnswer? = null
    private var geometry: CloudCropGeometry? = null
    private var failure: String? = null
    private var invalidated = false
    private var elapsed = 0L
    private var alignedSince: Long? = null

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
        return Reference(record, anchor, track, label, ids).also { reference = it }
    }

    fun request(ref: Reference) {
        val started = SystemClock.elapsedRealtime()
        try {
            val bitmap = checkNotNull(BitmapFactory.decodeFile(ref.record.path.path))
            val response = try {
                CloudCameraApi(endpoint).plan(ref.binding, bitmap, ref.anchor.box, ref.anchor.point,
                    ref.anchor.zoomRatio, .5f, 5f, ref.label, false)
            } finally { bitmap.recycle() }
            answer = response
            response.crop?.let { rect ->
                geometry = checkNotNull(CloudCropGeometry.create(rect, ref.anchor, ref.anchor.zoomRatio, .5f, 5f)) {
                    "unreachable cloud crop"
                }
            }
        } catch (e: Exception) {
            failure = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
        } finally {
            elapsed = SystemClock.elapsedRealtime() - started
        }
    }

    fun sample(record: ReplayFrame, anchor: TrackedAnchor?, state: GuidanceState?): Pair<GuidancePresentation, JSONObject> {
        val ref = reference
        val model = geometry
        val plan = answer
        var projected: NormalizedBox? = null
        val pause = when {
            failure != null -> "request_failed"
            invalidated -> "plan_invalidated"
            ref == null -> "awaiting_stable_reference"
            plan?.crop == null -> "need_reframe"
            state?.trackId != null && state.trackId != ref.track -> "subject_changed"
            anchor == null || state?.trackId == null -> "tracking_unavailable"
            anchor.seedId != ref.anchor.seedId -> "anchor_changed"
            else -> {
                projected = model?.project(anchor, record.zoom)
                if (projected == null) "geometry_mismatch" else null
            }
        }
        if (pause in listOf("subject_changed", "anchor_changed", "geometry_mismatch")) invalidated = true
        val rect = projected
        val offset = rect?.let { hypot(it.centerX - .5f, it.centerY - .5f) }
        val aligned = offset != null && offset <= .032f
        if (aligned) {
            if (alignedSince == null) alignedSince = record.timestampMs
        } else alignedSince = null
        val phase = when {
            pause == "awaiting_stable_reference" -> GuideVisualPhase.ANALYZING
            pause == "tracking_unavailable" -> GuideVisualPhase.RECOVERING
            pause != null -> GuideVisualPhase.PAUSED
            !aligned || record.timestampMs - checkNotNull(alignedSince) < 450L -> GuideVisualPhase.ALIGN
            model != null && abs(record.zoom / model.targetZoom - 1f) > .012f -> GuideVisualPhase.ZOOM
            else -> GuideVisualPhase.ALIGNED
        }
        val ui = GuidancePresentation(phase, subjectBox = state?.target?.box, cropFrame = rect,
            destination = rect?.let { GuidePoint(it.centerX, it.centerY) },
            recommendedZoom = model?.targetZoom?.takeIf { phase == GuideVisualPhase.ZOOM },
            source = GuideSource.MODEL_FRAMING, message = pause ?: phase.name)
        val json = JSONObject().put("actualZoom", record.zoom.toDouble())
            .put("planId", plan?.planId ?: JSONObject.NULL)
            .put("targetZoom", model?.targetZoom?.toDouble() ?: JSONObject.NULL)
            .put("anchor", anchor?.let { pair(it.point.x, it.point.y) } ?: JSONObject.NULL)
            .put("virtualCenter", ui.destination?.let { pair(it.x, it.y) } ?: JSONObject.NULL)
            .put("cropRect", rect?.json() ?: JSONObject.NULL)
            .put("reticle", pair(ui.reticle.x, ui.reticle.y))
            .put("alignmentError", offset?.toDouble() ?: JSONObject.NULL)
            .put("phase", ui.phase.name).put("pauseReason", pause ?: JSONObject.NULL)
            .put("invalidated", invalidated)
        return ui to json
    }

    fun report(): JSONObject = JSONObject().put("planningRequests", if (reference == null) 0 else 1)
        .put("httpElapsedMs", elapsed).put("failure", failure ?: JSONObject.NULL)
        .put("reason", answer?.reason ?: JSONObject.NULL).put("planId", answer?.planId ?: JSONObject.NULL)
        .put("referenceIndex", reference?.record?.index ?: JSONObject.NULL)
        .put("subjectId", reference?.binding?.subjectId ?: JSONObject.NULL)
        .put("referenceFrameId", reference?.binding?.referenceFrameId ?: JSONObject.NULL)
        .put("geometryVersion", reference?.binding?.geometryVersion ?: JSONObject.NULL)
        .put("referenceZoom", reference?.anchor?.zoomRatio?.toDouble() ?: JSONObject.NULL)
        .put("referenceCrop", geometry?.rect?.json() ?: JSONObject.NULL)
        .put("referenceAnchor", reference?.anchor?.let { pair(it.point.x, it.point.y) } ?: JSONObject.NULL)

    private fun pair(x: Float, y: Float) = JSONArray(listOf(x.toDouble(), y.toDouble()))
    private fun NormalizedBox.json() = JSONArray(listOf(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble()))
}
