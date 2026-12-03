package com.example.ai_camera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LevelMathTest {
    @Test fun eachDisplayRotationUsesScreenRelativeAxes() {
        assertEquals(0f, LevelMath.rollDegrees(0f, 9.8f, 0f, 0)!!, .001f)
        // Physical quarter turn counterclockwise: device X points up, display rotation is 90.
        assertEquals(0f, LevelMath.rollDegrees(9.8f, 0f, 0f, 1)!!, .001f)
        assertEquals(0f, LevelMath.rollDegrees(0f, -9.8f, 0f, 2)!!, .001f)
        assertEquals(0f, LevelMath.rollDegrees(-9.8f, 0f, 0f, 3)!!, .001f)
    }

    @Test fun sameScreenTiltHasSameRollAcrossRotations() {
        val expected = LevelMath.rollDegrees(4f, 8.9f, 0f, 0)!!
        assertEquals(expected, LevelMath.rollDegrees(8.9f, -4f, 0f, 1)!!, .001f)
        assertEquals(expected, LevelMath.rollDegrees(-4f, -8.9f, 0f, 2)!!, .001f)
        assertEquals(expected, LevelMath.rollDegrees(-8.9f, 4f, 0f, 3)!!, .001f)
    }

    @Test fun nearFlatDeviceAndDynamicOrInvalidReadingsAreUnreliable() {
        assertNull(LevelMath.rollDegrees(.1f, .1f, 9.8f, 0))
        assertNull(LevelMath.rollDegrees(0f, 20f, 0f, 0))
        assertNull(LevelMath.rollDegrees(Float.NaN, 9.8f, 0f, 0))
        assertNull(LevelMath.rollDegrees(2.9f, 0f, 9.4f, 0))
        assertNull(LevelMath.rollDegrees(0f, 12f, 0f, 0, accelerometer = true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnknownRotation() { LevelMath.rollDegrees(0f, 9.8f, 0f, 4) }
}
