package com.example.ai_camera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LevelFilterTest {
    @Test fun sampleFrequencyDoesNotChangeResponseToDeliberateTurn() {
        fun estimate(intervalMs: Int): Float {
            val filter = LevelFilter()
            filter.update(0f, 0, 0L)
            var roll = 0f
            for (ms in intervalMs..600 step intervalMs) {
                roll = filter.update(10f, 0, ms * 1_000_000L)!!
            }
            return roll
        }
        assertTrue(estimate(20) in 9f..10f)
        assertEquals(estimate(20), estimate(100), .01f)
    }

    @Test fun handTremorIsDampedAndShortDropoutsDoNotBreakTheEstimate() {
        val filter = LevelFilter()
        filter.update(0f, 0, 0L)
        for (i in 1..20) {
            val raw = if (i % 2 == 0) 4f else -4f
            assertTrue(abs(filter.update(raw, 0, i * 50_000_000L)!!) < 1f)
        }
        val prior = filter.update(0f, 0, 1_050_000_000L)!!
        assertEquals(prior, filter.update(null, 0, 1_150_000_000L)!!, 0f)
        assertNull(filter.update(null, 0, 1_300_000_000L))
        assertEquals(-8f, filter.update(-8f, 0, 1_350_000_000L)!!, 0f)
    }

    @Test fun rotationResetAndLateSamplesNeverPullInTheOldOrientation() {
        val filter = LevelFilter()
        filter.update(80f, 0, 0L)
        assertEquals(0f, filter.update(0f, 1, 50_000_000)!!, 0f)
        assertEquals(0f, filter.update(80f, 0, 20_000_000)!!, 0f)
        assertEquals(12f, filter.update(12f, 1, 2_000_000_000)!!, 0f)
        filter.reset()
        assertNull(filter.update(null, 1, 2_010_000_000))
    }

    @Test fun rollRemainsContinuousAcrossTheAngleWrap() {
        val filter = LevelFilter()
        filter.update(179f, 0, 0)
        assertTrue(abs(filter.update(-179f, 0, 100_000_000)!!) > 178f)
    }
}
