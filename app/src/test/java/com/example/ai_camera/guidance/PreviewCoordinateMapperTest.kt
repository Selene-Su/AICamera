package com.example.ai_camera.guidance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewCoordinateMapperTest {
    @Test fun horizontalBarsAreRejectedAndVisibleEdgesMapToNormalizedBounds() {
        val mapper = PreviewCoordinateMapper(400f, 400f, 2f)
        assertNull(mapper.tap(200f, 99f))
        assertEquals(NormalizedPoint(0f, 0f), mapper.tap(0f, 100f))
        assertEquals(NormalizedPoint(1f, 1f), mapper.tap(400f, 300f))
        assertNull(mapper.tap(200f, 301f))
    }

    @Test fun verticalBarsAndInvalidCoordinatesAreRejected() {
        val mapper = PreviewCoordinateMapper(400f, 400f, .5f)
        assertNull(mapper.tap(99f, 200f))
        assertNull(mapper.tap(301f, 200f))
        assertNull(mapper.tap(Float.NaN, 200f))
        assertEquals(NormalizedPoint(.5f, .5f), mapper.tap(200f, 200f))
    }

    @Test fun reversedDragAndBlackBarEndpointsAreHandled() {
        val mapper = PreviewCoordinateMapper(400f, 400f, 2f)
        assertEquals(NormalizedBox(.25f, .25f, .75f, .75f), mapper.drag(300f, 250f, 100f, 150f))
        assertNull(mapper.drag(100f, 150f, 100f, 90f))
        assertNull(mapper.drag(100f, 150f, 100f, 150f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidImageRatioIsRejected() {
        PreviewCoordinateMapper(400f, 400f, 0f)
    }
}
