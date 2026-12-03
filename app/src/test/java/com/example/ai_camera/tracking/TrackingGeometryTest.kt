package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.*
import org.junit.Test

class TrackingGeometryTest {
    private val box = NormalizedBox(.2f, .25f, .5f, .6f)

    private val source = checkNotNull(TrackingFootprint.from(box, 320, 240))

    @Test fun appliesPixelTranslationWithDifferentAxes() {
        val moved = source.transform(1.0, 0.0, 32.0, 0.0, 1.0, -24.0)
        assertNotNull(moved)
        assertEquals(.3f, moved!!.box.left, .0001f)
        assertEquals(.15f, moved.box.top, .0001f)
    }

    @Test fun rejectsLargeScaleAndOutOfFrameAndInvalidNumbers() {
        assertNull(source.transform(2.0, 0.0, 0.0, 0.0, 2.0, 0.0))
        assertNull(source.transform(1.0, 0.0, 250.0, 0.0, 1.0, 0.0))
        assertNull(source.transform(Double.NaN, 0.0, 0.0, 0.0, 1.0, 0.0))
        assertFalse(TrackingGeometry.validBox(NormalizedBox(0f, 0f, Float.NaN, 1f)))
    }

    @Test fun inverseRotationsPreserveTheOriginalExtentAndRejectPointsOutsideTheRotatedCorners() {
        fun rotate(region: TrackingFootprint, angle: Double): TrackingFootprint {
            val c = kotlin.math.cos(angle)
            val s = kotlin.math.sin(angle)
            val cx = box.centerX * 320.0
            val cy = box.centerY * 240.0
            return checkNotNull(region.transform(c, -s, cx - c * cx + s * cy, s, c, cy - s * cx - c * cy))
        }
        var region = source
        repeat(100) {
            region = rotate(region, .04)
            assertFalse(region.contains(region.box.left * 320.0, region.box.top * 240.0))
            region = rotate(region, -.04)
        }
        assertEquals(box.left, region.box.left, .00001f)
        assertEquals(box.top, region.box.top, .00001f)
        assertEquals(box.right, region.box.right, .00001f)
        assertEquals(box.bottom, region.box.bottom, .00001f)
    }

    @Test fun clippedZoomKeepsTheOffscreenPartForItsReturn() {
        val clipped = checkNotNull(source.transform(1.0, 0.0, -80.0, 0.0, 1.0, 0.0, allowClipping = true))
        assertEquals(0f, clipped.box.left, 0f)
        val returned = checkNotNull(clipped.transform(1.0, 0.0, 80.0, 0.0, 1.0, 0.0))
        assertEquals(box.left, returned.box.left, .00001f)
        assertEquals(box.right, returned.box.right, .00001f)
    }
}
