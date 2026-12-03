package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import org.junit.Assert.*
import org.junit.Test

class SceneFeatureExtractorTest {
    @Test fun featureStatisticsAreBoundedAndSamplingNeverExceeds4096Pixels() {
        val extractor = SceneFeatureExtractor()
        var samples = 0
        val features = extractor.extractSamples(4000, 3000, 0, emptyList(), SceneMode.SUBJECT) { _, _ ->
            samples++; 0xff808080.toInt()
        }!!
        assertTrue(samples in 1..4096)
        assertTrue(features.isValid())
        assertEquals(128f / 255f, features.meanLuma, .00001f)
        assertEquals(0f, features.meanSaturation, 0f)
        assertEquals(0f, features.warmth, 0f)
        assertFalse(features.deviceStable)
    }

    @Test fun frequencyIsAtMostOneSamplePerSecondAndNoPixelReadOccursWhenThrottled() {
        val extractor = SceneFeatureExtractor()
        var samples = 0
        val reader: (Int, Int) -> Int = { _, _ -> samples++; 0xff808080.toInt() }
        assertNotNull(extractor.extractSamples(64, 64, 0, emptyList(), SceneMode.SUBJECT, pixelAt = reader))
        val afterFirst = samples
        for (time in listOf(1L, 120L, 500L, 999L))
            assertNull(extractor.extractSamples(64, 64, time, emptyList(), SceneMode.SUBJECT, pixelAt = reader))
        assertEquals(afterFirst, samples)
        assertTrue(extractor.extractSamples(64, 64, 1000, emptyList(), SceneMode.SUBJECT, pixelAt = reader)!!.deviceStable)
    }

    @Test fun spatialChangeWithIdenticalGlobalLuminanceRemainsUnstable() {
        val extractor = SceneFeatureExtractor()
        val leftWhite: (Int, Int) -> Int = { x, _ -> if (x < 32) -1 else 0xff000000.toInt() }
        val rightWhite: (Int, Int) -> Int = { x, _ -> if (x >= 32) -1 else 0xff000000.toInt() }
        extractor.extractSamples(64, 64, 0, emptyList(), SceneMode.SUBJECT, pixelAt = leftWhite)
        assertTrue(extractor.extractSamples(64, 64, 1000, emptyList(), SceneMode.SUBJECT, pixelAt = leftWhite)!!.deviceStable)
        assertFalse(extractor.extractSamples(64, 64, 2000, emptyList(), SceneMode.SUBJECT, pixelAt = rightWhite)!!.deviceStable)
    }

    @Test fun epochOrSessionChangeInvalidatesHistoryButPreservesGlobalThrottle() {
        val extractor = SceneFeatureExtractor()
        var samples = 0
        val reader: (Int, Int) -> Int = { _, _ -> samples++; 0xff808080.toInt() }
        extractor.extractSamples(64, 64, 0, emptyList(), SceneMode.SUBJECT, 1L, 1, reader)
        assertTrue(extractor.extractSamples(64, 64, 1000, emptyList(), SceneMode.SUBJECT, 1L, 1, reader)!!.deviceStable)
        val beforeEpochChange = samples
        assertNull(extractor.extractSamples(64, 64, 1100, emptyList(), SceneMode.SUBJECT, 2L, 1, reader))
        assertEquals(beforeEpochChange, samples)
        assertFalse(extractor.extractSamples(64, 64, 2000, emptyList(), SceneMode.SUBJECT, 2L, 1, reader)!!.deviceStable)
        val beforeSessionChange = samples
        assertNull(extractor.extractSamples(64, 64, 2001, emptyList(), SceneMode.SUBJECT, 2L, 2, reader))
        assertEquals(beforeSessionChange, samples)
        assertFalse(extractor.extractSamples(64, 64, 3000, emptyList(), SceneMode.SUBJECT, 2L, 2, reader)!!.deviceStable)
    }

    @Test fun personAreaAndWarmthUseCurrentUnfilteredSamples() {
        val person = DetectedObject("person", .9f, NormalizedBox(.1f, .1f, .6f, .9f))
        val features = SceneFeatureExtractor().extractSamples(64, 64, 0, listOf(person), SceneMode.SUBJECT) { _, _ -> 0xffe08060.toInt() }!!
        assertEquals(.4f, features.personAreaRatio, .0001f)
        assertTrue(features.warmth > 0)
        assertTrue(features.dominantLabels.contains("person"))
    }

    @Test fun sameFrameDetectionsCanCompleteAPreInferenceSampleWithoutReadingPixelsTwice() {
        val objects = listOf(DetectedObject("person", .8f, NormalizedBox(.25f, 0f, .75f, 1f)))
        val extractor = SceneFeatureExtractor()
        val read: (Int, Int) -> Int = { _, _ -> 0xff996633.toInt() }
        extractor.extractSamples(16, 16, 0, emptyList(), SceneMode.SUBJECT, pixelAt = read)
        val early = extractor.extractSamples(16, 16, 1000, emptyList(), SceneMode.SUBJECT, pixelAt = read)!!
        assertTrue(early.deviceStable)
        assertEquals(early.copy(personAreaRatio = .5f, dominantLabels = setOf("person")), early.withDetectedSubjects(objects))
        assertNull(extractor.extractSamples(16, 16, 1000, objects, SceneMode.SUBJECT) { _, _ ->
            throw AssertionError("sensor image sampled twice")
        })
    }

    @Test fun sampleReadFailureIsIsolatedAndConsumesTheRateLimitInterval() {
        val extractor = SceneFeatureExtractor()
        assertNull(extractor.extractSamples(64, 64, 0, emptyList(), SceneMode.SUBJECT) { _, _ -> error("unavailable") })
        var called = false
        assertNull(extractor.extractSamples(64, 64, 500, emptyList(), SceneMode.SUBJECT) { _, _ -> called = true; 0 })
        assertFalse(called)
        assertNotNull(extractor.extractSamples(64, 64, 1000, emptyList(), SceneMode.SUBJECT) { _, _ -> 0xff808080.toInt() })
    }
}
