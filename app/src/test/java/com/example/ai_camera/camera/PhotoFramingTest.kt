package com.example.ai_camera.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoFramingTest {
    private val sensor = 4f / 3f
    private val usualStreams = listOf(sensor, sensor, sensor)

    @Test fun matchingSensorAndWindowNeedNoAdditionalCrop() {
        for (angle in listOf(0, 180)) for (aspect in listOf(sensor, 1f, 16f / 9f)) {
            assertEquals(1f, photoFramingScale(sensor, usualStreams, angle, true, aspect), .0001f)
        }
        for (angle in listOf(90, 270)) for (aspect in listOf(.75f, 1f, 9f / 16f)) {
            assertEquals(1f, photoFramingScale(sensor, usualStreams, angle, false, aspect), .0001f)
        }
    }

    @Test fun squareWithinWideWindowOnUprightSensorMatchesFullPhotoCenter() {
        for (angle in listOf(90, 270)) {
            assertEquals(4f / 3f, photoFramingScale(sensor, usualStreams, angle, true, 1f), .0001f)
            assertEquals(1f, photoFramingScale(sensor, usualStreams, angle, true, sensor), .0001f)
            assertEquals(1f, photoFramingScale(sensor, usualStreams, angle, true, 16f / 9f), .0001f)
        }
        assertEquals(4f / 3f, photoFramingScale(sensor, usualStreams, 0, false, 1f), .0001f)
    }

    @Test fun fallbackStreamLimitsTheCommonSensorArea() {
        // A square stream restricts the common width. A 16:9 stream also restricts
        // the common height, giving the three-stream combination a 4:3 intersection.
        assertEquals(sensor, photoFramingScale(sensor, listOf(sensor, 1f), 0, true, 1f), .0001f)
        assertEquals(1f, photoFramingScale(sensor, listOf(sensor, 1f, 16f / 9f), 0, true, 1f), .0001f)
    }
}
