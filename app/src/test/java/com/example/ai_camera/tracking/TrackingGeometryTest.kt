package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.*
import org.junit.Test

class TrackingGeometryTest {
    private val box = NormalizedBox(.2f, .25f, .5f, .6f)

    @Test fun appliesPixelTranslationWithDifferentAxes() {
        val moved = TrackingGeometry.transform(box, 320, 240, 1.0, 0.0, 32.0, 0.0, 1.0, -24.0)
        assertNotNull(moved)
        assertEquals(.3f, moved!!.left, .0001f)
        assertEquals(.15f, moved.top, .0001f)
    }

    @Test fun rejectsLargeScaleAndOutOfFrameAndInvalidNumbers() {
        assertNull(TrackingGeometry.transform(box, 320, 240, 2.0, 0.0, 0.0, 0.0, 2.0, 0.0))
        assertNull(TrackingGeometry.transform(box, 320, 240, 1.0, 0.0, 250.0, 0.0, 1.0, 0.0))
        assertNull(TrackingGeometry.transform(box, 320, 240, Double.NaN, 0.0, 0.0, 0.0, 1.0, 0.0))
        assertFalse(TrackingGeometry.validBox(NormalizedBox(0f, 0f, Float.NaN, 1f)))
    }
}
