package com.example.ai_camera.intelligence

import org.junit.Assert.*
import org.junit.Test

class PairwisePreferenceModelTest {
    @Test fun coldStartIsUnknownAndSingleRepeatedChoiceDoesNotClaimReadiness() {
        val m = PairwisePreferenceModel(3, 2)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), m.scores(floatArrayOf(1f, 1f)), 0f)
        repeat(20) { m.observeCapture(floatArrayOf(1f, 1f), 0, setOf(0, 1, 2)) }
        assertFalse(m.ready)
        assertTrue(m.scores(floatArrayOf(1f, 1f))[0] > m.scores(floatArrayOf(1f, 1f))[1])
    }
    @Test fun contextChangesRankingAndWeightsRoundTrip() {
        val m = PairwisePreferenceModel(3, 2)
        repeat(12) {
            m.observeCapture(floatArrayOf(1f, 0f), 0, setOf(1))
            m.observeCapture(floatArrayOf(0f, 1f), 1, setOf(0))
        }
        assertTrue(m.ready)
        assertTrue(m.scores(floatArrayOf(1f, 0f))[0] > m.scores(floatArrayOf(1f, 0f))[1])
        assertTrue(m.scores(floatArrayOf(0f, 1f))[1] > m.scores(floatArrayOf(0f, 1f))[0])
        val restored = PairwisePreferenceModel(3, 2)
        assertTrue(restored.restore(m.snapshot()))
        assertArrayEquals(m.scores(floatArrayOf(.5f, 1f)), restored.scores(floatArrayOf(.5f, 1f)), 0f)
        assertFalse(restored.restore("v1:3:2:100:1,2,3:NaN"))
        restored.reset(); assertFalse(restored.ready)
    }
    @Test fun captureWithoutAnAlternativeIsNotPreferenceEvidence() {
        val m = PairwisePreferenceModel(3, 2)
        assertFalse(m.observeCapture(floatArrayOf(1f, 0f), 0, setOf(0)))
        assertEquals(0, m.acceptedCaptures)
    }
    @Test fun addedLooksKeepPriorScoresAndStartWithNeutralWeights() {
        val old = PairwisePreferenceModel(7, 2)
        val features = floatArrayOf(1f, .2f)
        old.observeCapture(features, 6, setOf(0))
        val expanded = PairwisePreferenceModel(10, 2)
        assertTrue(expanded.restore(old.snapshot()))
        assertEquals(1, expanded.acceptedCaptures)
        assertArrayEquals(old.scores(features) + FloatArray(3), expanded.scores(features), 0f)
    }
}
