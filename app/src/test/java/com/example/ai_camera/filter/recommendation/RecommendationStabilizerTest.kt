package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.filter.FilterPresetId
import org.junit.Assert.*
import org.junit.Test

class RecommendationStabilizerTest {
    private fun rec(id: FilterPresetId, now: Long, score: Float = .9f) =
        FilterRecommendation(id, score, .8f, "test", createdAtMs = now)
    private fun candidates(id: FilterPresetId, now: Long) = listOf(rec(id, now), rec(FilterPresetId.NATURAL, now, .4f))

    @Test fun requiresThreeConsecutiveDistinctObservations() {
        val stabilizer = RecommendationStabilizer()
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 1000), FilterPresetId.NATURAL, 1000))
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 2000), FilterPresetId.NATURAL, 2000))
        assertEquals(FilterPresetId.CLEAR, stabilizer.accept(candidates(FilterPresetId.CLEAR, 3000), FilterPresetId.NATURAL, 3000))
    }

    @Test fun repeatedTimestampDoesNotCountAsAnotherWin() {
        val stabilizer = RecommendationStabilizer()
        repeat(10) { assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 1000), FilterPresetId.NATURAL, 1000)) }
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 2000), FilterPresetId.NATURAL, 2000))
        assertEquals(FilterPresetId.CLEAR, stabilizer.accept(candidates(FilterPresetId.CLEAR, 3000), FilterPresetId.NATURAL, 3000))
    }

    @Test fun changingWinnerResetsConsecutiveWins() {
        val stabilizer = RecommendationStabilizer()
        stabilizer.accept(candidates(FilterPresetId.CLEAR, 1000), FilterPresetId.NATURAL, 1000)
        stabilizer.accept(candidates(FilterPresetId.WARM_LIGHT, 2000), FilterPresetId.NATURAL, 2000)
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 3000), FilterPresetId.NATURAL, 3000))
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 4000), FilterPresetId.NATURAL, 4000))
        assertEquals(FilterPresetId.CLEAR, stabilizer.accept(candidates(FilterPresetId.CLEAR, 5000), FilterPresetId.NATURAL, 5000))
    }

    @Test fun minimumResidencePreventsEarlySwitch() {
        val stabilizer = RecommendationStabilizer()
        for (time in listOf(1000L, 2000L, 3000L)) stabilizer.accept(candidates(FilterPresetId.CLEAR, time), FilterPresetId.NATURAL, time)
        for (time in listOf(4000L, 5000L, 6000L, 7000L)) assertNull(stabilizer.accept(candidates(FilterPresetId.WARM_LIGHT, time), FilterPresetId.CLEAR, time))
        assertEquals(FilterPresetId.WARM_LIGHT, stabilizer.accept(candidates(FilterPresetId.WARM_LIGHT, 8000), FilterPresetId.CLEAR, 8000))
    }

    @Test fun scoreMarginPreventsInsignificantChanges() {
        val stabilizer = RecommendationStabilizer()
        repeat(10) {
            val time = it * 1000L
            val recommendations = listOf(rec(FilterPresetId.CLEAR, time, .51f), rec(FilterPresetId.NATURAL, time, .5f))
            assertNull(stabilizer.accept(recommendations, FilterPresetId.NATURAL, time))
        }
    }

    @Test fun captureGestureOrTrackingBlockResetsWinSequence() {
        val stabilizer = RecommendationStabilizer()
        stabilizer.accept(candidates(FilterPresetId.CLEAR, 1000), FilterPresetId.NATURAL, 1000)
        stabilizer.accept(candidates(FilterPresetId.CLEAR, 2000), FilterPresetId.NATURAL, 2000)
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 3000), FilterPresetId.NATURAL, 3000, false))
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 4000), FilterPresetId.NATURAL, 4000))
        assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, 5000), FilterPresetId.NATURAL, 5000))
        assertEquals(FilterPresetId.CLEAR, stabilizer.accept(candidates(FilterPresetId.CLEAR, 6000), FilterPresetId.NATURAL, 6000))
    }

    @Test fun staleRecommendationsCannotBuildAWinSequence() {
        val stabilizer = RecommendationStabilizer()
        repeat(10) { assertNull(stabilizer.accept(candidates(FilterPresetId.CLEAR, it * 1000L), FilterPresetId.NATURAL, 20000)) }
    }
}
