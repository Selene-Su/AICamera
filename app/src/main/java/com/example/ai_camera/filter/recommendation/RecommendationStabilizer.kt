package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.filter.FilterPresetId

/** Three distinct fresh observations, score margin, and minimum residence all must hold. */
class RecommendationStabilizer(
    private val requiredWins: Int = 3,
    private val minimumMargin: Float = .08f,
    private val minimumResidenceMs: Long = 5000L,
) {
    private var candidate: FilterPresetId? = null
    private var wins = 0
    private var lastObservationMs = Long.MIN_VALUE
    private var lastSwitchMs = Long.MIN_VALUE

    fun reset(nowMs: Long, resetResidence: Boolean = false) {
        candidate = null
        wins = 0
        lastObservationMs = Long.MIN_VALUE
        if (resetResidence) lastSwitchMs = nowMs
    }

    fun accept(recommendations: List<FilterRecommendation>, current: FilterPresetId,
               nowMs: Long, allowSwitch: Boolean = true): FilterPresetId? {
        val top = recommendations.firstOrNull() ?: run { reset(nowMs); return null }
        if (top.createdAtMs <= lastObservationMs || top.createdAtMs > nowMs || nowMs - top.createdAtMs > 2500L) return null
        lastObservationMs = top.createdAtMs
        if (!allowSwitch || top.presetId == current || top.presetId == FilterPresetId.SOFT_FILM || top.presetId == FilterPresetId.MONO) {
            candidate = null; wins = 0
            return null
        }
        val currentScore = recommendations.firstOrNull { it.presetId == current }?.score ?: 0f
        if (top.score - currentScore < minimumMargin) {
            candidate = null; wins = 0
            return null
        }
        if (candidate == top.presetId) wins++ else { candidate = top.presetId; wins = 1 }
        val residencePassed = lastSwitchMs == Long.MIN_VALUE || nowMs - lastSwitchMs >= minimumResidenceMs
        if (wins < requiredWins || !residencePassed) return null
        lastSwitchMs = nowMs
        candidate = null; wins = 0
        return top.presetId
    }
}
