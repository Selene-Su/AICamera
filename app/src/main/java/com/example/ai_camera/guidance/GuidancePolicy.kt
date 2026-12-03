package com.example.ai_camera.guidance

import kotlin.math.abs

data class GuidanceDecision(
    val phase: GuidancePhase,
    val horizontal: MoveDirection?,
    val vertical: MoveDirection?,
    val recommendedZoom: Float,
)

/** Stateful decisions on fresh observations, independent of detection and rendering. */
class GuidancePolicy(
    private val centerTolerance: Float = .05f,
    private val centerExitTolerance: Float = .08f,
    private val zoomTolerance: Float = .08f,
    private val zoomExitTolerance: Float = .12f,
    private val zoomDeviationHoldMs: Long = 300L,
    private val maxObservationGapMs: Long = 600L,
) {
    private var centered = false
    private var zoomReady = false
    private var lastObservationMs: Long? = null
    private var zoomDeviationSinceMs: Long? = null
    private var zoomDeviationDirection = 0

    init {
        require(centerTolerance > 0f && centerTolerance < .5f)
        require(centerExitTolerance >= centerTolerance && centerExitTolerance < .5f)
        require(zoomTolerance > 0f && zoomTolerance < 1f)
        require(zoomExitTolerance >= zoomTolerance && zoomExitTolerance < 1f)
        require(zoomDeviationHoldMs >= 0L)
        require(maxObservationGapMs > 0L)
    }

    fun reset() {
        centered = false
        onZoomChanged()
    }

    /** A changed camera scale needs a new measurement, with no pending pre-zoom action. */
    fun onZoomChanged() {
        zoomReady = false
        onObservationUnavailable()
    }

    /** Missing observations never contribute elapsed time towards a new zoom action. */
    fun onObservationUnavailable() {
        lastObservationMs = null
        clearZoomDeviation()
    }

    /** The caller supplies observations in strictly increasing timestamp order. */
    fun decide(analysis: CompositionAnalysis, timestampMs: Long): GuidanceDecision {
        val previousObservationMs = lastObservationMs
        if (previousObservationMs != null &&
            (timestampMs <= previousObservationMs || timestampMs - previousObservationMs > maxObservationGapMs)) {
            clearZoomDeviation()
        }
        lastObservationMs = timestampMs
        val dx = analysis.centerOffsetX
        val dy = analysis.centerOffsetY
        val tolerance = if (centered) centerExitTolerance else centerTolerance
        centered = abs(dx) <= tolerance + FLOAT_TOLERANCE && abs(dy) <= tolerance + FLOAT_TOLERANCE
        if (!centered) {
            clearZoomDeviation()
            val horizontal = when {
                dx < -centerTolerance - FLOAT_TOLERANCE -> MoveDirection.LEFT
                dx > centerTolerance + FLOAT_TOLERANCE -> MoveDirection.RIGHT
                else -> null
            }
            val vertical = when {
                dy < -centerTolerance - FLOAT_TOLERANCE -> MoveDirection.UP
                dy > centerTolerance + FLOAT_TOLERANCE -> MoveDirection.DOWN
                else -> null
            }
            return GuidanceDecision(GuidancePhase.CENTERING, horizontal, vertical, analysis.currentZoom)
        }

        val delta = analysis.recommendedZoom / analysis.currentZoom - 1f
        val error = abs(delta)
        if (!zoomReady) {
            // Preserve the first recommendation: an obviously small subject needs no wait.
            zoomReady = error <= zoomTolerance + FLOAT_TOLERANCE
            clearZoomDeviation()
        } else if (error <= zoomExitTolerance + FLOAT_TOLERANCE) {
            // The 8..12% band retains READY and cancels any interrupted deviation.
            clearZoomDeviation()
        } else {
            val direction = if (delta > 0f) 1 else -1
            if (zoomDeviationSinceMs == null || direction != zoomDeviationDirection) {
                zoomDeviationSinceMs = timestampMs
                zoomDeviationDirection = direction
            }
            if (timestampMs - checkNotNull(zoomDeviationSinceMs) >= zoomDeviationHoldMs) {
                zoomReady = false
                clearZoomDeviation()
            }
        }
        return GuidanceDecision(
            if (zoomReady) GuidancePhase.READY else GuidancePhase.ZOOMING,
            null, null, analysis.recommendedZoom,
        )
    }

    private fun clearZoomDeviation() {
        zoomDeviationSinceMs = null
        zoomDeviationDirection = 0
    }

    private companion object {
        // Normalized coordinates and zoom division can round exact 5/8/12% boundaries.
        const val FLOAT_TOLERANCE = .000001f
    }
}
