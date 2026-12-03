package com.example.ai_camera.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameZoomTest {
    @Test fun nativeRatioSurvivesSensorBoundaryRounding() {
        val fileCameraCrop = 1280f / 1279f
        assertEquals(1f, sensorFrameZoom(1f, 1f, fileCameraCrop, fileCameraCrop)!!, 0f)
        assertEquals(.7f, sensorFrameZoom(.7f, .7f, 1f, 1f)!!, 0f)
    }

    @Test fun explicitScalerZoomUsesMeasuredCropOnLegacyHal() {
        assertEquals(2f, sensorFrameZoom(1f, 1f, 2f, 2f)!!, 0f)
        assertEquals(1.5f, sensorFrameZoom(null, null, 1.5f, 1.5f)!!, 0f)
        assertEquals(3f, sensorFrameZoom(3f, 3f, 1f, 1f)!!, 0f)
    }
}
