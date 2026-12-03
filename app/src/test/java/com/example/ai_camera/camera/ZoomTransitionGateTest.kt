package com.example.ai_camera.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransitionGateTest {
    @Test fun requiresCompletionAndTwoIncreasingFramesAfterCompletion() {
        val gate = ZoomTransitionGate()
        val token = gate.beginRequest()
        assertFalse(gate.acceptFrame(110))
        assertTrue(gate.completeRequest(token, 100, true))
        assertFalse(gate.acceptFrame(100))
        assertFalse(gate.acceptFrame(101))
        assertTrue(gate.acceptFrame(102))
        assertFalse(gate.isBlocking)
    }

    @Test fun reportDuringPendingDoesNotCompleteTheControl() {
        val gate = ZoomTransitionGate()
        val token = gate.beginRequest()
        gate.onZoomReported(120)
        assertFalse(gate.acceptFrame(121))
        assertFalse(gate.acceptFrame(122))
        assertTrue(gate.completeRequest(token, 100, true))
        assertFalse(gate.acceptFrame(120))
        assertFalse(gate.acceptFrame(121))
        assertTrue(gate.acceptFrame(122))
    }

    @Test fun reportedZoomWithoutRequestUsesApproximateWindowAndRestartsIt() {
        val gate = ZoomTransitionGate()
        gate.onZoomReported(10)
        assertFalse(gate.acceptFrame(11))
        gate.onZoomReported(12)
        assertFalse(gate.acceptFrame(12))
        assertFalse(gate.acceptFrame(13))
        assertTrue(gate.acceptFrame(14))
    }

    @Test fun staleCompletionAndResetCannotUnlockNewRequest() {
        val gate = ZoomTransitionGate()
        val old = gate.beginRequest()
        val current = gate.beginRequest()
        assertFalse(gate.completeRequest(old, 10, false))
        assertTrue(gate.isBlocking)
        gate.reset()
        val next = gate.beginRequest()
        assertFalse(gate.completeRequest(current, 11, true))
        assertFalse(gate.acceptFrame(12))
        assertTrue(gate.completeRequest(next, 12, false))
        assertFalse(gate.isBlocking)
        assertTrue(gate.acceptFrame(13))
    }

    @Test fun manualGestureAndNonIncreasingFramesDoNotAccumulateConfirmations() {
        val gate = ZoomTransitionGate()
        gate.onZoomReported(10)
        assertFalse(gate.acceptFrame(11))
        assertFalse(gate.acceptFrame(12, manualGestureActive = true))
        assertFalse(gate.acceptFrame(13))
        assertFalse(gate.acceptFrame(13))
        assertFalse(gate.acceptFrame(14))
        assertTrue(gate.acceptFrame(15))
    }

    @Test fun failedRequestReleasesGateAndCompletionCannotRepeat() {
        val gate = ZoomTransitionGate()
        val token = gate.beginRequest()
        assertTrue(gate.completeRequest(token, 10, false))
        assertFalse(gate.completeRequest(token, 11, true))
        assertFalse(gate.isBlocking)
        assertTrue(gate.acceptFrame(12))
        assertFalse(gate.acceptFrame(13, manualGestureActive = true))
    }
}
