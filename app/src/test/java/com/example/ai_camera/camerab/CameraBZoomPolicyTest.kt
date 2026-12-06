package com.example.ai_camera.camerab

import com.example.ai_camera.camera.formatZoom
import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraBZoomPolicyTest {
    private val detail = NormalizedBox(.39f, .42f, .65f, .60f)

    @Test fun modestEnlargementOfSelectedStillLifeDetailCanWinACloseComparison() {
        // still-life.png at 960×1280, same fixed manual region and candidate scores from SDK 3.1.0.
        val candidates = listOf(CameraBZoomCandidate(1f, 49.72f),
            CameraBZoomCandidate(1.25f, 43.06f), CameraBZoomCandidate(1.5f, 33.11f))
        val zoom = CameraBZoomPolicy.choose(candidates, detail, 960)
        assertEquals(1.25f, zoom)
        assertEquals("1.25×", formatZoom(requireNotNull(zoom)))
    }

    @Test fun smallSelectedSubjectCanBenefitFromAQuarterStep() {
        val small = NormalizedBox(.45f, .46f, .55f, .54f)
        val candidates = listOf(CameraBZoomCandidate(1f, 73f), CameraBZoomCandidate(1.25f, 65f))
        assertEquals(1.25f, CameraBZoomPolicy.choose(candidates, small, 960))
    }

    @Test fun respectsModelPreferenceForWiderCompositionAndForAlreadyGoodZoom() {
        val wide = listOf(CameraBZoomCandidate(1f, 80f), CameraBZoomCandidate(1.5f, 60f))
        assertEquals(1f, CameraBZoomPolicy.choose(wide, detail, 960))
        val book = NormalizedBox(.285f, .485f, .775f, .615f)
        val candidates = listOf(CameraBZoomCandidate(1.5f, 52.77f),
            CameraBZoomCandidate(1f, 52.77f), CameraBZoomCandidate(1.25f, 51.59f))
        assertEquals(1.5f, CameraBZoomPolicy.choose(candidates, book, 960))
    }

    @Test fun keepsRoomAtFrameEdgesAndPreservesAnAlreadyLargeSubject() {
        val choices = listOf(CameraBZoomCandidate(1.25f, 90f), CameraBZoomCandidate(1f, 89f))
        val person = NormalizedBox(.495f, .22f, .745f, .90f)
        assertEquals(1f, CameraBZoomPolicy.choose(choices, person, 960))
        val nearFullHeight = NormalizedBox(.30f, .09f, .70f, .91f)
        assertEquals(1f, CameraBZoomPolicy.choose(choices, nearFullHeight, 960))
    }

    @Test fun cannotInventAnAbsentZoomOrUseAThumbnailForHigherZoom() {
        val original = CameraBZoomCandidate(1f, 50f)
        val close = CameraBZoomCandidate(2f, 55f)
        assertEquals(1f, CameraBZoomPolicy.choose(listOf(original), detail, 960))
        assertEquals(1f, CameraBZoomPolicy.choose(listOf(close, original), detail, 959))
        assertEquals(2f, CameraBZoomPolicy.choose(listOf(close, original), detail, 960))
        assertNull(CameraBZoomPolicy.choose(listOf(close), detail, 960))
    }
}
