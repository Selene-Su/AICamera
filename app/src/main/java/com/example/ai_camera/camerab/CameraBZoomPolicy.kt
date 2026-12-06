package com.example.ai_camera.camerab

import com.example.ai_camera.guidance.NormalizedBox
import kotlin.math.abs

data class CameraBZoomCandidate(val zoomRatio: Float, val compositionScore: Float?)

/** Chooses among the SDK's ranked absolute zooms for a subject explicitly selected at 1×. */
object CameraBZoomPolicy {
    // The SDK tests 480 actual source pixels on the shorter crop axis.
    private const val MIN_CROP_PIXELS = 480
    private const val CROP_MARGIN = .04f
    private const val TARGET_EXTENT = .65f

    fun choose(candidates: List<CameraBZoomCandidate>, subject: NormalizedBox, shortSidePixels: Int): Float? {
        val original = candidates.firstOrNull { it.zoomRatio == 1f } ?: return null
        val extent = maxOf(subject.width, subject.height)
        if (shortSidePixels < MIN_CROP_PIXELS || !(subject.width > 0f && subject.height > 0f) ||
            subject.left !in 0f..1f || subject.top !in 0f..1f || subject.right !in 0f..1f ||
            subject.bottom !in 0f..1f || extent >= .80f) return original.zoomRatio

        val safe = candidates.filter { candidate ->
            val zoom = candidate.zoomRatio
            zoom == 1f || (zoom.isFinite() && zoom > 1f && shortSidePixels / zoom >= MIN_CROP_PIXELS &&
                hasSafeMargin(subject, zoom))
        }
        val sdkChoice = safe.first()
        if (sdkChoice.zoomRatio != 1f || extent >= TARGET_EXTENT) return sdkChoice.zoomRatio
        var bestZoom = original.zoomRatio
        var bestScore = original.compositionScore?.takeIf { it in 0f..100f } ?: return bestZoom
        for (candidate in safe) {
            val score = candidate.compositionScore?.takeIf { it in 0f..100f } ?: continue
            // A detail tap should still count when the subject is so small that its
            // absolute growth occupies only a few percent of the original view.
            val gain = TARGET_EXTENT - extent - abs(TARGET_EXTENT - extent * candidate.zoomRatio)
            val relativeGain = gain / extent
            val adjusted = score + (40f * relativeGain).coerceIn(0f, 16f)
            if (relativeGain >= .10f && adjusted > bestScore) {
                bestScore = adjusted
                bestZoom = candidate.zoomRatio
            }
        }
        return bestZoom
    }

    /** Recheck on the live box before offering a previously scored centered zoom. */
    fun hasSafeMargin(box: NormalizedBox, relativeZoom: Float): Boolean {
        val sourceMargin = minOf(box.left, box.top, 1f - box.right, 1f - box.bottom)
        // A centered crop insets each source edge by (1 - 1/z) / 2.
        return relativeZoom.isFinite() && relativeZoom >= 1f &&
            (sourceMargin - (1f - 1f / relativeZoom) / 2f) * relativeZoom >= CROP_MARGIN - .000001f
    }
}
