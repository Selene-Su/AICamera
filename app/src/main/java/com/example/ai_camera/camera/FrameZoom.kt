package com.example.ai_camera.camera

/** Camera2 can report both controls, including a one-pixel trim at native field of view. */
internal fun sensorFrameZoom(ratio: Float?, requestedRatio: Float?, requestedCropZoom: Float?, cropZoom: Float?): Float? {
    val requestedDigitalCrop = requestedCropZoom != null && requestedCropZoom > 1.01f
    val applied = if (ratio != null && requestedRatio != null && (requestedRatio != 1f || !requestedDigitalCrop))
        ratio else cropZoom ?: ratio
    return applied?.takeIf { it.isFinite() && it > 0f }
}
