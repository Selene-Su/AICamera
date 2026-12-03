package com.example.ai_camera.ai

import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.assertEquals
import org.junit.Test

class YoloDetectionsTest {
    private val decoder = YoloDetections(List(80) { "class_$it" })
    private val portrait = YoloLetterbox(480, 640, 640)

    @Test fun sameClassNmsKeepsStrongestAndAllowsOverlappingOtherClass() {
        val raw = FloatArray(YoloDetections.ELEMENTS)
        put(raw, 0, 0, .4f)
        put(raw, 1, 0, .85f)
        put(raw, 2, 1, .9f)
        put(raw, 3, 2, .2f)
        val found = decoder.decode(raw, portrait)
        assertEquals(listOf("class_1", "class_0"), found.map { it.label })
        assertEquals(listOf(.9f, .85f), found.map { it.score })
        assertEquals(NormalizedBox(.25f, .25f, .75f, .75f), found.first().box)
    }

    @Test fun paddingOnlyPredictionDoesNotSuppressVisibleBoxAndScoresAreResetBetweenFrames() {
        val raw = FloatArray(YoloDetections.ELEMENTS)
        put(raw, 0, 0, .95f, cx = .05f, width = .04f)
        put(raw, 1, 0, .81f)
        val found = decoder.decode(raw, portrait)
        assertEquals(listOf(.81f), found.map { it.score })
        raw.fill(0f)
        assertEquals(emptyList<Any>(), decoder.decode(raw, portrait))
    }

    private fun put(raw: FloatArray, anchor: Int, label: Int, probability: Float,
                    cx: Float = .5f, width: Float = .375f) {
        val n = YoloDetections.ANCHORS
        raw[anchor] = cx
        raw[n + anchor] = .5f
        raw[2 * n + anchor] = width
        raw[3 * n + anchor] = .5f
        raw[(4 + label) * n + anchor] = probability
    }
}
