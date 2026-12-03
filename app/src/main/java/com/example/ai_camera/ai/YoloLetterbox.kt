package com.example.ai_camera.ai

import com.example.ai_camera.guidance.NormalizedBox
import kotlin.math.min
import kotlin.math.roundToInt

/** Pixel bounds used both to draw the upright preview into the model input and to undo that draw. */
internal class YoloLetterbox(width: Int, height: Int, private val size: Int) {
    init {
        require(width > 0 && height > 0 && size > 0)
    }

    private val scale = min(size.toDouble() / width, size.toDouble() / height)
    val contentWidth = (width * scale).roundToInt().coerceIn(1, size)
    val contentHeight = (height * scale).roundToInt().coerceIn(1, size)
    val left = (size - contentWidth) / 2
    val top = (size - contentHeight) / 2

    fun toPreview(box: NormalizedBox): NormalizedBox? =
        toPreview(box.left * size, box.top * size, box.right * size, box.bottom * size)

    fun toPreview(x1: Float, y1: Float, x2: Float, y2: Float): NormalizedBox? {
        if (!x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite()) return null
        val box = NormalizedBox(
            ((x1 - left) / contentWidth).coerceIn(0f, 1f),
            ((y1 - top) / contentHeight).coerceIn(0f, 1f),
            ((x2 - left) / contentWidth).coerceIn(0f, 1f),
            ((y2 - top) / contentHeight).coerceIn(0f, 1f),
        )
        return box.takeIf { it.width > 0f && it.height > 0f }
    }
}
