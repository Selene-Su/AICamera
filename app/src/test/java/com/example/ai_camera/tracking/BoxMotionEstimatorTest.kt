package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.*
import org.junit.Test

class BoxMotionEstimatorTest {
    private fun box(x: Float) = NormalizedBox(x - .05f, .3f, x + .05f, .4f)
    @Test fun consistentMotionPredictsForwardButPredictionHorizonIsBounded() {
        val estimator = BoxMotionEstimator()
        repeat(10) { i -> estimator.observe(box(.15f + i * .015f), i * 100L, .9f) }
        val last = estimator.predict(900)!!
        val future = estimator.predict(1100)!!
        assertTrue(future.centerX > last.centerX)
        assertEquals(estimator.predict(1300), estimator.predict(99_000))
        assertTrue(estimator.uncertainty(2000) > estimator.uncertainty(900))
    }
    @Test fun staleMeasurementCannotRewindThePredictionAndResetClearsIt() {
        val estimator = BoxMotionEstimator()
        estimator.observe(box(.5f), 1000)
        val before = estimator.predict(1100)
        estimator.observe(box(.1f), 900)
        assertEquals(before, estimator.predict(1100))
        estimator.reset()
        assertNull(estimator.predict(1100))
    }
    @Test fun predictionRemainsInsideTheVisibleFrame() {
        val estimator = BoxMotionEstimator()
        repeat(8) { i -> estimator.observe(box(.6f + i * .04f), i * 80L) }
        val result = estimator.predict(900)!!
        assertTrue(result.left >= 0f && result.right <= 1f)
        assertTrue(result.top >= 0f && result.bottom <= 1f)
    }
}
