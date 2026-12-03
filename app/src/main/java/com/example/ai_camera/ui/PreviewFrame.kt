package com.example.ai_camera.ui

import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import kotlin.math.min
import kotlin.math.roundToInt

/** Keeps the detector and overlay on the same selected viewport without stretching the preview. */
class PreviewFrame(context: Context) : FrameLayout(context) {
    var portraitRatio: Float = 3f / 4f
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val ratio = if (landscape) 1f / portraitRatio else portraitRatio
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
