package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint

/** A fixed point in the seed image transported by the verified foreground LK similarity.
 * Scale accumulates measured image magnification and does not depend on visible box extent. */
data class TrackedAnchor(
    val point: NormalizedPoint,
    val scale: Float,
    val seedId: Long,
    val zoomRatio: Float,
    val box: NormalizedBox,
    val frame: GrayFrame,
)
