package com.example.ai_camera.camerab

import com.example.ai_camera.guidance.CloudCropGeometry
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.tracking.TrackedAnchor
import org.json.JSONObject
import kotlin.math.abs

/** A B decision in the original camera viewport, bound to the same-frame visual anchor by the caller. */
class CameraBFramingPlan private constructor(
    private val geometry: CloudCropGeometry,
    val targetZoom: Float,
    val offset: Boolean,
    val composition: JSONObject?,
) {
    val sourceCrop get() = geometry.rect

    fun project(current: TrackedAnchor): NormalizedBox? = geometry.project(current)

    fun aligned(projected: NormalizedBox) =
        abs(projected.centerX - .5f) <= .055f * projected.width &&
        abs(projected.centerY - .5f) <= .055f * projected.height

    fun atZoom(zoom: Float) = abs(zoom / targetZoom - 1f) <= .015f

    /** Check the field the physical lens will actually see, using the live tracked subject. */
    fun safeToZoom(current: TrackedAnchor): Boolean {
        val crop = project(current) ?: return false
        if (!aligned(crop)) return false
        val relative = targetZoom / current.zoomRatio
        return sourceCrop.width == 1f || CameraBZoomPolicy.hasSafeMargin(current.box, relative.coerceAtLeast(1f))
    }

    companion object {
        fun from(response: JSONObject, frameId: Long, reference: TrackedAnchor, subject: NormalizedBox,
                 shortSide: Int, maxZoom: Float, sourceSensorTimestampNs: Long? = null): CameraBFramingPlan? {
            // Live tracking and detection allocate separate diagnostic IDs for a shared sensor exposure.
            // Replay uses one ID for both streams when no separate sensor timestamp is supplied.
            if (sourceSensorTimestampNs != null) {
                if (sourceSensorTimestampNs != reference.frame.sensorTimestampNs) return null
            } else if (reference.frame.frameId != frameId) return null
            val base = reference.zoomRatio
            if (response.optString("status") != "ok" || response.optString("sourceFrameId") != frameId.toString() ||
                !base.isFinite() || !maxZoom.isFinite() || base <= 0f || base > maxZoom || shortSide < 1) return null
            val groups = response.optJSONArray("compositions") ?: return null
            val center = (0 until groups.length()).mapNotNull(groups::optJSONObject)
            val guide = response.optJSONObject("guidance")
            val coords = guide?.optJSONArray("targetBox")
            if (guide != null && coords?.length() == 4 && guide.optDouble("scoreGain") > 0) {
                val x = coords.optDouble(0).toFloat()
                val y = coords.optDouble(1).toFloat()
                val w = coords.optDouble(2).toFloat()
                val h = coords.optDouble(3).toFloat()
                val target = guide.optDouble("targetZoomRatio").toFloat()
                val rect = NormalizedBox(x, y, x + w, y + h)
                val margin = .04f * w - .00001f
                if (target > base && target <= maxZoom && abs(w*target/base - 1f) <= .001f && shortSide * w >= 480f - .0001f &&
                    subject.left - x >= margin && subject.top - y >= margin &&
                    rect.right - subject.right >= margin && rect.bottom - subject.bottom >= margin) {
                    val geometry = CloudCropGeometry.create(rect, reference, base, base, maxZoom + .00001f)
                    if (geometry != null) return CameraBFramingPlan(geometry, target, true, guide.optJSONObject("composition"))
                }
            }
            val valid = center.filter { it.optDouble("zoomRatio").toFloat() in base..maxZoom }
            // The SDK returns ranked, absolute camera settings. Compare their effect on the
            // selected subject in the current viewport (which may already be zoomed).
            val candidates = valid.map {
                CameraBZoomCandidate(it.optDouble("zoomRatio").toFloat() / base,
                    it.optDouble("compositionScore").toFloat().takeIf(Float::isFinite))
            }
            val relative = CameraBZoomPolicy.choose(candidates, subject, shortSide) ?: return null
            val choice = valid[candidates.indexOfFirst { it.zoomRatio == relative }]
            val zoom = choice.optDouble("zoomRatio").toFloat()
            val inset = (1f - base/zoom) / 2f
            val rect = NormalizedBox(inset, inset, 1f-inset, 1f-inset)
            val geometry = CloudCropGeometry.create(rect, reference, base, base, maxZoom + .00001f) ?: return null
            return CameraBFramingPlan(geometry, zoom, false, choice)
        }
    }
}
