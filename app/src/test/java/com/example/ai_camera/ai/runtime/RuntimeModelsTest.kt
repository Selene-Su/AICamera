package com.example.ai_camera.ai.runtime

import org.junit.Assert.*
import org.junit.Test

class RuntimeModelsTest {
    private fun evidence() = BackendEvidence(ComputeBackend.GPU, 110, 110, 1,
        3.0, 4.0, 6.0, 8.0, 0.9999, "native GPU partitions and synchronized output")

    @Test fun partialDelegationCannotEnableDefaultAcceleration() {
        assertTrue(evidence().eligible)
        assertFalse(evidence().copy(delegatedOperators = 109).eligible)
        assertFalse(evidence().copy(partitions = 2).eligible)
        assertFalse(evidence().copy(totalOperators = 0).eligible)
    }
    @Test fun outputAgreementAndLatencyAreRequiredTogether() {
        assertFalse(evidence().copy(outputCosine = 0.9).eligible)
        assertFalse(evidence().copy(inferenceP50Ms = 6.1).eligible)
        assertFalse(evidence().copy(inferenceP95Ms = 9.0).eligible)
        assertFalse(evidence().copy(outputCosine = Double.NaN).eligible)
        assertFalse(evidence().copy(outputRelativeError = .2).eligible)
        assertFalse(evidence().copy(outputRelativeError = Double.NaN).eligible)
    }
    @Test fun percentilesHaveDefinedNearestRankAndEmptyBehavior() {
        assertEquals(0.0, RuntimeStatistics.percentile(emptyList(), 0.95), 0.0)
        assertEquals(50.0, RuntimeStatistics.percentile((1..100).map { it.toDouble() }, 0.5), 0.0)
        assertEquals(95.0, RuntimeStatistics.percentile((1..100).map { it.toDouble() }, 0.95), 0.0)
    }
    @Test fun incompatibleOrZeroEmbeddingsNeverConfirmIdentity() {
        assertTrue(RuntimeStatistics.cosine(floatArrayOf(0f), floatArrayOf(0f)).isNaN())
        assertTrue(RuntimeStatistics.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)).isNaN())
        assertEquals(1.0, RuntimeStatistics.cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-6)
    }
    @Test(expected = IllegalArgumentException::class)
    fun malformedModelContractIsRejectedBeforeNativeAllocation() {
        ModelProfile("bad", "bad.tflite", "0".repeat(64), listOf(1, -1, 224, 3), 10)
    }
}
