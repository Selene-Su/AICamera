package com.example.ai_camera.ui

import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.roundToInt

internal val photoRatios = listOf("3:4", "1:1", "9:16")
internal fun photoRatioLabel(value: String, landscape: Boolean) =
    if (landscape) value.substringAfter(':') + ":" + value.substringBefore(':') else value

/** Keeps the detector and overlay on the same selected viewport without stretching the preview. */
class PreviewFrame(context: Context) : FrameLayout(context) {
    var portraitRatio: Float = 3f / 4f
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    private val ratio get() =
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 1f / portraitRatio else portraitRatio
    val matchesSelectedRatio get() = width > 0 && height > 0 && abs(width - height * ratio) <= maxOf(1f, ratio)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultWidth = (320f * resources.displayMetrics.density).roundToInt()
        val availableWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            defaultWidth
        } else MeasureSpec.getSize(widthMeasureSpec)
        val availableHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            (availableWidth / ratio).roundToInt()
        } else MeasureSpec.getSize(heightMeasureSpec)
        val fittedWidth = min(availableWidth.toFloat(), availableHeight * ratio).roundToInt().coerceAtLeast(0)
        val fittedHeight = min(availableHeight.toFloat(), fittedWidth / ratio).roundToInt().coerceAtLeast(0)
        // Let FrameLayout honor each floating child's size, margins and gravity.
        // Preview and detection overlay still fill the exact same fitted viewport.
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(fittedWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(fittedHeight, MeasureSpec.EXACTLY),
        )
    }
}
