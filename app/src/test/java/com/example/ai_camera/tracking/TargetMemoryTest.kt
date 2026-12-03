package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.*
import org.junit.Test

class TargetMemoryTest {
    private fun view(x: Float = .4f, vector: List<Float> = listOf(1f, 0f, 0f, 0f), model: String = "roi-encoder") =
        DetectedObject("关注区域", 1f, NormalizedBox(x - .1f, .3f, x + .1f, .5f), vector, model)

    @Test fun verifiedGalleryRetainsImmutableAnchorAndRejectsLowQualityOrIncompatibleViews() {
        val memory = TargetMemory(2)
        assertTrue(memory.setAnchor(view(), 100))
        val anchor = memory.anchorTemplate
        assertFalse(memory.setAnchor(view(vector = listOf(0f, 1f, 0f, 0f)), 600))
        assertFalse(memory.learnVerifiedView(view(vector = listOf(.9f, .3f, 0f, 0f)), 700, .5f))
        assertFalse(memory.learnVerifiedView(view(model = "another-model"), 700, 1f))
        assertTrue(memory.learnVerifiedView(view(vector = listOf(.94f, .34f, 0f, 0f)), 700, .9f))
        assertTrue(memory.learnVerifiedView(view(vector = listOf(.86f, .5f, 0f, 0f)), 1300, .9f))
        assertTrue(memory.learnVerifiedView(view(vector = listOf(.78f, .62f, 0f, 0f)), 1900, .9f))
        assertEquals(3, memory.viewCount)
        assertEquals(anchor, memory.anchorTemplate)
        assertEquals(1f, memory.anchorSimilarity(view())!!, .0001f)
        assertFalse(memory.learnVerifiedView(view(vector = listOf(0f, 1f, 0f, 0f)), 2500, 1f))
    }

    @Test fun adjacentScaleAndDiagonalProbesAreOneHypothesisButSeparatedLookalikeCompetes() {
        val memory = TargetMemory()
        val original = view()
        memory.setAnchor(original, 100)
        val probes = TargetMemory.regionSearchWindows(original.box).map { original.copy(box = it) }
        assertEquals(1, TargetMemory.distinctRegionHypotheses(probes, memory::similarity).size)
        val distinct = TargetMemory.distinctRegionHypotheses(probes + view(.85f), memory::similarity)
        assertEquals(2, distinct.size)
    }

    @Test fun recoveryProposalsRemainBoundedAndVisibleAtImageEdges() {
        for (box in listOf(NormalizedBox(0f, 0f, .1f, .2f), NormalizedBox(.7f, .7f, 1f, 1f))) {
            val windows = TargetMemory.regionSearchWindows(box)
            assertTrue(windows.size in 1..9)
            assertTrue(windows.all { it.left >= 0f && it.top >= 0f && it.right <= 1f && it.bottom <= 1f &&
                it.width > 0f && it.height > 0f })
        }
    }
}
