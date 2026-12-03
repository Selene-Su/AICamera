package com.example.ai_camera.camerab

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.guidance.TrackingStatus
import com.example.ai_camera.guidance.hasRecentObservation
import com.example.ai_camera.tracking.AssociationEngine
import org.json.JSONObject
import kotlin.math.abs

/** Owns one frozen 1× analysis. A camera zoom can reuse only a group scored for that view. */
internal class CameraBGuidance(context: Context, private val isCurrent: (DetectionFrame, Long) -> Boolean,
                               private val refresh: () -> Unit) : AutoCloseable {
    private val engine = CameraBEngine(context)
    private data class Request(val frame: DetectionFrame, val track: Long, val box: NormalizedBox)
    private data class Advice(val request: Request, val preferred: Float, val groups: List<JSONObject>)
    private var running: Request? = null
    @Volatile private var advice: Advice? = null
    private var retryAfter = 0L
    private var closed = false

    @Synchronized fun offer(bitmap: Bitmap, frame: DetectionFrame, state: GuidanceState, flowBox: NormalizedBox?, maxZoom: Float) {
        if (closed || running != null || SystemClock.uptimeMillis() < retryAfter) return
        val track = state.trackId ?: return
        val target = state.target ?: return
        // For detector targets, match a unique same-frame observation. A manual region requires same-frame LK.
        val box = flowBox ?: if (state.targetOrigin == TargetOrigin.USER_OBJECT) frame.objects.singleOrNull {
            it.label == target.label && AssociationEngine.iou(target.box, it.box) >= .55f
        }?.box else null
        if (box == null) return
        val previous = advice
        if (previous != null && previous.request.track == track && previous.request.frame.selectionId == frame.selectionId &&
            previous.request.frame.cameraSessionId == frame.cameraSessionId && similar(previous.request.box, box)) return
        advice = null
        val request = Request(frame.copy(objects = emptyList()), track, box)
        val shortSide = minOf(bitmap.width, bitmap.height)
        val label = when (target.label) {
            "person" -> "person"
            "bird", "cat", "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe" -> "animal"
            else -> "object"
        }
        running = request
        if (!engine.submit(bitmap, frame.frameId, frame.timestampMs, track.toString(), label, box, maxZoom) { response ->
                finish(request, response, shortSide)
            }) running = null
    }

    private fun finish(request: Request, response: JSONObject?, shortSide: Int) {
        synchronized(this) {
            if (closed || running !== request) return
            running = null
            if (!isCurrent(request.frame, request.track)) return
            val array = response?.optJSONArray("compositions")
            val groups = if (response?.optString("status") == "ok" &&
                response.optString("sourceFrameId") == request.frame.frameId.toString() && array != null) {
                (0 until array.length()).mapNotNull(array::optJSONObject)
            } else emptyList()
            val preferred = CameraBZoomPolicy.choose(groups.map {
                CameraBZoomCandidate(it.optDouble("zoomRatio").toFloat(), it.optDouble("compositionScore").toFloat().takeIf(Float::isFinite))
            }, request.box, shortSide)
            if (preferred != null && groups.any { abs(it.optDouble("zoomRatio") - preferred) < .001 }) {
                advice = Advice(request, preferred, groups)
                Log.i("CameraBGuidance", "accepted frame=${request.frame.frameId} groups=${groups.size} preferred=$preferred")
            } else {
                retryAfter = SystemClock.uptimeMillis() + 15_000L
                Log.w("CameraBGuidance", "Native guidance active, SDK status=${response?.optString("status") ?: "unavailable"}")
            }
        }
        refresh()
    }

    private fun current(state: GuidanceState?, selection: Long, zoom: Float): Advice? {
        val result = advice ?: return null
        val box = state?.target?.box ?: return null
        if (!state.hasRecentObservation(SystemClock.uptimeMillis()) || state.trackingStatus != TrackingStatus.TRACKING || state.identityUncertainty != null ||
            state.trackId != result.request.track || selection != result.request.frame.selectionId) return null
        val reference = result.request.box
        fun project(x: Float) = (.5f + (x - .5f) * zoom).coerceIn(0f, 1f)
        val expected = NormalizedBox(project(reference.left), project(reference.top), project(reference.right), project(reference.bottom))
        return result.takeIf { similar(expected, box) && group(it, zoom) != null }
    }

    private fun similar(a: NormalizedBox, b: NormalizedBox) = AssociationEngine.iou(a, b) >= .5f
    private fun group(result: Advice, zoom: Float) = result.groups.firstOrNull { abs(it.optDouble("zoomRatio") - zoom) <= .015 }

    fun preferred(state: GuidanceState?, selection: Long, zoom: Float): Float? = current(state, selection, zoom)?.let { result ->
        val recommended = if (abs(zoom - 1f) <= .015f) result.preferred else zoom
        // Even a small movement can take a near-edge subject outside a tight crop after inference.
        val box = state?.target?.box ?: return null
        if (recommended <= zoom || CameraBZoomPolicy.hasSafeMargin(box, recommended / zoom)) recommended else zoom
    }
    fun composition(state: GuidanceState?, selection: Long, zoom: Float): JSONObject? = current(state, selection, zoom)?.let { group(it, zoom) }
    @Synchronized fun isAnalyzing(selection: Long) = running?.frame?.selectionId == selection
    @Synchronized fun clear(keepGroups: Boolean = false) {
        if (!keepGroups) advice = null
        retryAfter = 0L
        if (running != null) { running = null; engine.cancel() }
    }
    @Synchronized override fun close() { closed = true; running = null; advice = null; engine.close() }
}
