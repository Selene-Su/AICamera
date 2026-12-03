package com.example.ai_camera.camera

/**
 * Approximate zoom settling gate for use when per-frame zoom metadata is unavailable.
 * Two new frames after the control completion/report are a timing heuristic, not proof
 * that either image was captured at the requested zoom. All calls use one monotonic
 * clock and must be made on the same thread.
 */
class ZoomTransitionGate {
    private var generation = 0L
    private var requestPending = false
    private var blocking = false
    private var confirmationBoundaryMs = Long.MIN_VALUE
    private var firstFrameMs: Long? = null

    val isBlocking: Boolean get() = blocking
    val isRequestPending: Boolean get() = requestPending

    fun beginRequest(): Long {
        generation++
        requestPending = true
        blocking = true
        confirmationBoundaryMs = Long.MIN_VALUE
        firstFrameMs = null
        return generation
    }

    /** Returns false for obsolete or already-completed requests. */
    fun completeRequest(token: Long, completedAtMs: Long, success: Boolean): Boolean {
        if (token != generation || !requestPending) return false
        requestPending = false
        firstFrameMs = null
        if (success) {
            confirmationBoundaryMs = maxOf(confirmationBoundaryMs, completedAtMs)
            blocking = true
        } else {
            blocking = false
            confirmationBoundaryMs = Long.MIN_VALUE
        }
        return true
    }

    /** A reported zoom starts/restarts a confirmation window; it never completes a request. */
    fun onZoomReported(atMs: Long) {
        if (!blocking) confirmationBoundaryMs = atMs
        else confirmationBoundaryMs = maxOf(confirmationBoundaryMs, atMs)
        blocking = true
        firstFrameMs = null
    }

    /** Only the second consecutive increasing frame after the boundary is accepted. */
    fun acceptFrame(frameTimestampMs: Long, manualGestureActive: Boolean = false): Boolean {
        if (manualGestureActive) {
            firstFrameMs = null
            return false
        }
        if (!blocking) return true
        if (requestPending || frameTimestampMs <= confirmationBoundaryMs) {
            firstFrameMs = null
            return false
        }
        val previous = firstFrameMs
        if (previous == null) {
            firstFrameMs = frameTimestampMs
            return false
        }
        if (frameTimestampMs <= previous) {
            firstFrameMs = null
            return false
        }
        blocking = false
        firstFrameMs = null
        return true
    }

    /** Clears the gate and invalidates every previously issued request token. */
    fun reset() {
        generation++
        requestPending = false
        blocking = false
        confirmationBoundaryMs = Long.MIN_VALUE
        firstFrameMs = null
    }
}
