package com.example.ai_camera.guidance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompositionAnalyzerTest {
    @Test fun exposesPositionOccupancyAndDistancesWithoutTreatingABoxAsAnAestheticScore() {
        val analysis = CompositionAnalyzer().analyze(NormalizedBox(.1f, .2f, .5f, .8f), 2f, .5f, 10f)
        assertEquals(-.2f, analysis.centerOffsetX, .00001f)
        assertEquals(0f, analysis.centerOffsetY, .00001f)
        assertEquals(.4f, analysis.subjectWidthFraction, .00001f)
        assertEquals(.6f, analysis.subjectHeightFraction, .00001f)
        assertEquals(.24f, analysis.subjectAreaFraction, .00001f)
        assertEquals(.1f, analysis.edgeDistances.left, .00001f)
        assertEquals(.2f, analysis.edgeDistances.top, .00001f)
        assertEquals(.5f, analysis.edgeDistances.right, .00001f)
        assertEquals(.2f, analysis.edgeDistances.bottom, .00001f)
        assertFalse(analysis.touchesPreviewEdge)
        assertEquals(3f, analysis.recommendedZoom, .00001f)
        assertEquals(FramingAxis.HEIGHT, analysis.framingAxis)
        assertEquals(.6f, analysis.targetFrame.width, .00001f)
        assertEquals(.9f, analysis.targetFrame.height, .00001f)
    }

    @Test fun wideSubjectPreservesAspectRatioAndCentersTheReference() {
        val analysis = CompositionAnalyzer().analyze(NormalizedBox(.025f, .12f, .975f, .88f), 1.4f, 1f, 8f)
        assertEquals(1.3263f, analysis.recommendedZoom, .0001f)
        assertEquals(FramingAxis.WIDTH, analysis.framingAxis)
        assertEquals(.9f, analysis.targetFrame.width, .00001f)
        assertEquals(.72f, analysis.targetFrame.height, .00001f)
        assertEquals(.5f, analysis.targetFrame.centerX, .00001f)
        assertEquals(.5f, analysis.targetFrame.centerY, .00001f)
        assertFalse(analysis.zoomAtLimit)
    }

    @Test fun distinguishesDeviceLimitFromBoxTouchingPreviewEdge() {
        val small = CompositionAnalyzer().analyze(NormalizedBox(.45f, .45f, .55f, .55f), 1f, 1f, 2f)
        assertEquals(2f, small.recommendedZoom, 0f)
        assertTrue(small.zoomAtLimit)
        assertFalse(small.touchesPreviewEdge)
        val nearEdge = CompositionAnalyzer().analyze(NormalizedBox(.005f, .05f, .995f, .95f), 1f, 1f, 8f)
        assertTrue(nearEdge.touchesPreviewEdge)
        assertTrue(nearEdge.zoomAtLimit)
        assertEquals(1f, nearEdge.recommendedZoom, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnnormalizedBoxesRatherThanSilentlyChangingCoordinateSpace() {
        CompositionAnalyzer().analyze(NormalizedBox(-.1f, .2f, .4f, .8f), 1f, 1f, 8f)
    }
}
