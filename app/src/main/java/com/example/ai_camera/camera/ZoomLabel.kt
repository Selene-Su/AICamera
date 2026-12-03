package com.example.ai_camera.camera

import kotlin.math.roundToInt

/** Preserve fractional lens recommendations and avoid trailing zeros on the viewfinder ruler. */
internal fun formatZoom(value: Float): String =
    ((value * 100f).roundToInt() / 100f).toString().removeSuffix(".0") + "×"
