package com.example.ai_camera.camera

/** Extra center crop needed to keep every aspect inside this window's full-photo framing. */
internal fun photoFramingScale(
    sensorAspect: Float,
    streamAspects: List<Float>,
    rotationDegrees: Int,
    landscape: Boolean,
    selectedAspect: Float,
): Float {
    // CameraX centers each bound stream inside the active sensor array. Their
    // intersection is the source from which the shared ViewPort is cropped.
    // Use sensor height as the unit so stream resolutions can differ.
    val commonWidth = minOf(sensorAspect, streamAspects.min())
    val commonHeight = minOf(1f, sensorAspect / streamAspects.max())
    val uprightAspect = if (rotationDegrees % 180 == 0) commonWidth / commonHeight else commonHeight / commonWidth
    val fullAspect = if (landscape) 4f / 3f else 3f / 4f
    val fullWidth = minOf(uprightAspect, fullAspect)
    val fullHeight = fullWidth / fullAspect
    val selectedWidth = minOf(uprightAspect, selectedAspect)
    val widthWithinFull = minOf(fullWidth, fullHeight * selectedAspect)
    // Ignore subpixel differences from rounded, measured view dimensions.
    val scale = selectedWidth / widthWithinFull
    return if (scale > 1.001f) scale else 1f
}
