package com.example.ai_camera.ai

import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoloLetterboxTest {
    @Test fun portraitPreviewRemovesSidePadding() {
        val mapping = YoloLetterbox(960, 1280, 640)
        assertEquals(80, mapping.left)
        assertEquals(0, mapping.top)
        assertEquals(NormalizedBox(.25f, .125f, .75f, .875f),
            mapping.toPreview(200f, 80f, 440f, 560f))
    }

    @Test fun oddHeightSharesTheSameIntegerRectangleAsTheRenderer() {
        val mapping = YoloLetterbox(960, 451, 640)
        assertEquals(301, mapping.contentHeight)
        assertEquals(169, mapping.top)
        assertEquals(NormalizedBox(0f, 0f, 1f, 1f), mapping.toPreview(0f, 169f, 640f, 470f))
    }

    @Test fun clippedBoxIsKeptAndPaddingOnlyOrInvalidBoxIsDropped() {
        val mapping = YoloLetterbox(1280, 960, 640)
        assertEquals(NormalizedBox(0f, 0f, .5f, .5f), mapping.toPreview(-8f, 60f, 320f, 320f))
        assertNull(mapping.toPreview(0f, 10f, 100f, 80f))
        assertNull(mapping.toPreview(400f, 80f, 300f, 300f))
        assertNull(mapping.toPreview(Float.NaN, 80f, 300f, 300f))
    }
}
