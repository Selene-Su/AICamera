package com.example.ai_camera.camerab

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.example.ai_camera.camera.formatZoom
import com.example.ai_camera.guidance.*
import com.example.ai_camera.tracking.TrackedAnchor
import org.json.JSONObject
import kotlin.math.abs

/** A selected effect stays fixed in its source frame while the visual anchor transports it. */
internal class CameraBGuidance(context: Context, private val isCurrent: (DetectionFrame, Long) -> Boolean,
                               private val refresh: () -> Unit) : AutoCloseable {
    private val engine = CameraBEngine(context)
    private data class Request(val frame: DetectionFrame, val track: Long, val anchor: TrackedAnchor)
    private data class Advice(val request: Request, val plan: CameraBFramingPlan, val graded: JSONObject? = null)
    private data class View(val plan: CameraBFramingPlan, val crop: NormalizedBox, val anchor: TrackedAnchor)
    private var running: Request? = null
    private var advice: Advice? = null
    private var latest: TrackedAnchor? = null
    private var heldSince = -1L
    @Volatile var calibrated = false
        private set
    private var retryAfter = 0L
    @Volatile var applyingZoom = false
        private set
    private var closed = false

    @Synchronized fun offer(bitmap: Bitmap, frame: DetectionFrame, state: GuidanceState, anchor: TrackedAnchor, maxZoom: Float,
                            captureViewportShortSide: Int = minOf(bitmap.width, bitmap.height)) {
        if (closed || running != null || SystemClock.uptimeMillis() < retryAfter) return
        val track = state.trackId ?: return
        val target = state.target ?: return
        if (anchor.frame.sensorTimestampNs != frame.sensorTimestampNs || anchor.frame.epoch != frame.requestEpoch ||
            anchor.frame.cameraSessionId != frame.cameraSessionId || !anchor.zoomRatio.isFinite() ||
            anchor.zoomRatio <= 0f || anchor.zoomRatio > maxZoom) return
        val previous = advice
        if (previous != null && previous.request.track == track && previous.request.frame.selectionId == frame.selectionId &&
            (calibrated || previous.plan.project(anchor) != null)) return
        advice = null
        calibrated = false
        heldSince = -1L
        applyingZoom = false
        val request = Request(frame.copy(objects = emptyList()), track, anchor)
        // CameraX may deliver the same JPEG dimensions at digital zoom. Estimate the
        // available source detail at the reference zoom before testing further crop sizes.
        val shortSide = (captureViewportShortSide / maxOf(1f, anchor.zoomRatio)).toInt().coerceAtLeast(1)
        running = request
        if (!engine.submit(bitmap, frame.frameId, frame.timestampMs, track.toString(), target.label, anchor.box, maxZoom,
                referenceZoom = anchor.zoomRatio, sourceShortSide = shortSide, regionSelection = state.targetOrigin == TargetOrigin.USER_REGION,
                selectLookComposition = { publishFraming(request, it, shortSide, maxZoom) }) {
            finish(request, it)
        }) {
            running = null
            retryAfter = SystemClock.uptimeMillis() + RETRY_MS
        }
    }

    private fun publishFraming(request: Request, response: JSONObject, shortSide: Int, maxZoom: Float): String? {
        val id = synchronized(this) {
            if (closed || running !== request || !isCurrent(request.frame, request.track)) return null
            val plan = CameraBFramingPlan.from(response, request.frame.frameId, request.anchor,
                request.anchor.box, shortSide, maxZoom, request.frame.sensorTimestampNs) ?: return null
            val id = plan.composition?.optString("id")?.takeIf(String::isNotEmpty) ?: return null
            advice = Advice(request, plan)
            heldSince = -1L
            Log.i("CameraBGuidance", "accepted frame=${request.frame.frameId} offset=${plan.offset} crop=${plan.sourceCrop} zoom=${plan.targetZoom}")
            id
        }
        refresh()
        return id
    }

    private fun finish(request: Request, response: JSONObject?) {
        synchronized(this) {
            if (closed || running !== request) return
            running = null
            val current = advice
            if (current?.request === request) {
                // The photographer can already be moving or applying zoom. Preserve the tracked
                // geometry and its hold timer. Only attach measured film for this exact group.
                val id = current.plan.composition?.optString("id")
                val shifted = response?.optJSONObject("guidance")?.optJSONObject("composition")
                val groups = response?.optJSONArray("compositions")
                val graded = shifted?.takeIf { it.optString("id") == id }
                    ?: (0 until (groups?.length() ?: 0)).firstNotNullOfOrNull { index ->
                        groups?.optJSONObject(index)?.takeIf { it.optString("id") == id }
                    }
                advice = current.copy(graded = graded)
            } else if (isCurrent(request.frame, request.track)) {
                retryAfter = SystemClock.uptimeMillis() + RETRY_MS
                Log.w("CameraBGuidance", "Native guidance active, SDK status=${response?.optString("status")}")
            }
        }
        refresh()
    }

    @Synchronized fun observe(anchor: TrackedAnchor?) {
        val last = latest
        if (anchor != null && last != null && anchor.seedId == last.seedId &&
            anchor.frame.sensorTimestampNs < last.frame.sensorTimestampNs) return
        latest = anchor
        val plan = advice?.plan
        if (anchor == null || plan == null || !plan.safeToZoom(anchor)) {
            heldSince = -1L
            return
        }
        val time = anchor.frame.appUptimeMs
        if (heldSince < 0 || last == null || last.seedId != anchor.seedId || time - last.frame.appUptimeMs !in 0..600L)
            heldSince = time
    }

    private fun view(state: GuidanceState?, selection: Long, zoom: Float, now: Long): View? {
        val advice = advice ?: return null
        val anchor = latest ?: return null
        if (state?.trackingStatus != TrackingStatus.TRACKING || state.identityUncertainty != null ||
            !state.hasRecentObservation(now) || state.trackId != advice.request.track ||
            selection != advice.request.frame.selectionId || now - anchor.frame.appUptimeMs !in 0..650L ||
            abs(zoom / anchor.zoomRatio - 1f) > .015f) return null
        val crop = advice.plan.project(anchor) ?: return null
        return View(advice.plan, crop, anchor)
    }

    @Synchronized fun present(state: GuidanceState?, selection: Long, zoom: Float, now: Long): GuidancePresentation? {
        val active = advice ?: return null
        if (active.request.frame.selectionId != selection) return null
        if (calibrated) {
            if (!active.plan.atZoom(zoom)) return calibratedZoom(active.plan.targetZoom, state?.target?.box, zoom)
            applyingZoom = false
            return GuidancePresentation(GuideVisualPhase.ALIGNED, subjectBox = state?.target?.box,
                message = "已采用建议取景，可以拍摄", source = GuideSource.MODEL_FRAMING, recommendedZoom = active.plan.targetZoom)
        }
        if (state?.trackId != active.request.track) return null
        if (state.trackingStatus != TrackingStatus.TRACKING || state.identityUncertainty != null) return null
        val view = view(state, selection, zoom, now) ?: return GuidancePresentation(GuideVisualPhase.RECOVERING,
            subjectBox = state.target?.box, message = "正在确认取景位置", uncertain = true)
        val point = GuidePoint(view.crop.centerX, view.crop.centerY)
        if (applyingZoom && view.plan.atZoom(zoom)) applyingZoom = false
        val ready = view.plan.safeToZoom(view.anchor)
        val stable = ready && heldSince >= 0 && view.anchor.frame.appUptimeMs - heldSince >= HOLD_MS
        val phase = when {
            !view.plan.aligned(view.crop) -> GuideVisualPhase.ALIGN
            !ready || !stable -> GuideVisualPhase.HOLD_STILL
            !view.plan.atZoom(zoom) -> GuideVisualPhase.ZOOM
            else -> GuideVisualPhase.ALIGNED
        }
        if (phase == GuideVisualPhase.ZOOM || phase == GuideVisualPhase.ALIGNED) calibrated = true
        if (phase == GuideVisualPhase.ZOOM) return calibratedZoom(view.plan.targetZoom, state.target?.box, zoom)
        val message = when (phase) {
            GuideVisualPhase.ALIGN -> "对准彩环，建议取景 ${formatZoom(view.plan.targetZoom)}"
            GuideVisualPhase.ZOOM -> "已对齐，点按应用 ${formatZoom(view.plan.targetZoom)}"
            GuideVisualPhase.ALIGNED -> "已对齐，可以拍摄"
            else -> if (ready) "保持一下，正在确认对齐" else "请微调取景，保留主体边缘"
        }
        return GuidancePresentation(phase, destination = point, subjectBox = view.anchor.box,
            cropFrame = view.crop, source = GuideSource.MODEL_FRAMING, message = message,
            recommendedZoom = view.plan.targetZoom)
    }

    @Synchronized fun composition(state: GuidanceState?, selection: Long, zoom: Float): JSONObject? {
        val active = advice ?: return null
        return active.graded.takeIf { calibrated && active.request.frame.selectionId == selection &&
            active.plan.atZoom(zoom) && state?.trackId == active.request.track }
    }

    /** Null for native fallback, false if a tap raced a stale/out-of-alignment observation. */
    @Synchronized fun requestZoom(state: GuidanceState?, selection: Long, zoom: Float, ratio: Float): Boolean? {
        if (advice == null) return null
        val p = present(state, selection, zoom, SystemClock.uptimeMillis())
        applyingZoom = p?.phase == GuideVisualPhase.ZOOM && abs((p.recommendedZoom ?: 0f) - ratio) < .015f
        return applyingZoom
    }

    @Synchronized fun zoomFailed() {
        applyingZoom = false
        heldSince = -1L
    }

    @Synchronized fun isAnalyzing(selection: Long) = running?.frame?.selectionId == selection
    @Synchronized fun coolingDown() = SystemClock.uptimeMillis() < retryAfter
    @Synchronized fun clear() {
        advice = null
        calibrated = false
        heldSince = -1L
        latest = null
        applyingZoom = false
        retryAfter = 0L
        if (running != null) { running = null; engine.cancel() }
    }
    @Synchronized override fun close() { closed = true; running = null; advice = null; engine.close() }

    private companion object {
        const val HOLD_MS = 450L
        const val RETRY_MS = 15_000L
    }
}
