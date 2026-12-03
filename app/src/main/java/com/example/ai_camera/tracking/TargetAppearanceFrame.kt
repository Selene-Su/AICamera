package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.DetectedObject

/** Real neural ROI observations with the original camera frame provenance. */
data class TargetAppearanceFrame(
    val trackId: Long,
    val timestampMs: Long,
    val sensorTimestampNs: Long,
    val epoch: Long,
    val cameraSessionId: Int,
    val selectionId: Long,
    val candidates: List<DetectedObject>,
    val wasSearching: Boolean,
    val recoverySource: GrayFrame?,
)
