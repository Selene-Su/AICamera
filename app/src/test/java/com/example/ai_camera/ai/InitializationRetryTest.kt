package com.example.ai_camera.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InitializationRetryTest {
    @Test fun failuresBackOffAndCapWhileResetCanExpediteRetry() {
        val retry = InitializationRetry(minimumDelayMs = 1_000, maximumDelayMs = 4_000)
        assertTrue(retry.shouldAttempt(0, 0))
        retry.attempted(0)
        retry.failed(0)
        assertFalse(retry.shouldAttempt(999, 0))
        assertTrue(retry.shouldAttempt(1_000, 0))
        retry.attempted(1_000)
        retry.failed(1_000)
        assertFalse(retry.shouldAttempt(2_999, 0))
        assertTrue(retry.shouldAttempt(3_000, 0))
        retry.attempted(3_000)
        retry.failed(3_000)
        assertFalse(retry.shouldAttempt(6_999, 0))
        assertTrue(retry.shouldAttempt(7_000, 0))
        retry.attempted(7_000)
        retry.failed(7_000)
        assertFalse(retry.shouldAttempt(7_999, 1))
        assertTrue(retry.shouldAttempt(8_000, 2))
    }

    @Test fun repeatedExplicitRequestsCannotCausePerFrameRetriesAndSuccessResetsDelay() {
        val retry = InitializationRetry()
        retry.attempted(100)
        retry.failed(100)
        for (serial in 1L..20L) assertFalse(retry.shouldAttempt(100 + serial * 20, serial))
        assertTrue(retry.shouldAttempt(1_100, 21))
        retry.attempted(1_100)
        retry.succeeded()
        retry.attempted(2_000)
        retry.failed(2_000)
        assertFalse(retry.shouldAttempt(2_999, 21))
        assertTrue(retry.shouldAttempt(3_000, 21))
    }
}
