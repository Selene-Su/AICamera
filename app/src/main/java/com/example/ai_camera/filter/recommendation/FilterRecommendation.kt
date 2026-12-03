package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.filter.FilterPresetId

/** reasonCode is resolved into localized UI resources; no image or identity data is retained. */
data class FilterRecommendation(
    val presetId: FilterPresetId,
    val score: Float,
    val confidence: Float,
    val reasonCode: String,
    val reasonText: String = "",
    val createdAtMs: Long,
    /** Exact strength of a rendered native color-matrix trial, when one was compared. */
    val strength: Float? = null,
)
