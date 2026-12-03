package com.example.ai_camera.guidance

import kotlin.math.max
import kotlin.math.min

data class NormalizedPoint(val x: Float, val y: Float)

/** Maps a FIT_CENTER view to the displayed upright, already-mirrored image coordinates. */
class PreviewCoordinateMapper(
    viewWidth: Float,
    viewHeight: Float,
    imageAspect: Float,
) {
    private val left: Float
    private val top: Float
    private val contentWidth: Float
    private val contentHeight: Float

    init {
        require(viewWidth.isFinite() && viewWidth > 0f && viewHeight.isFinite() && viewHeight > 0f)
        require(imageAspect.isFinite() && imageAspect > 0f)
        if (viewWidth / viewHeight > imageAspect) {
            contentHeight = viewHeight
            contentWidth = viewHeight * imageAspect
        } else {
            contentWidth = viewWidth
            contentHeight = viewWidth / imageAspect
        }
        require(contentWidth.isFinite() && contentWidth > 0f && contentHeight.isFinite() && contentHeight > 0f)
        left = (viewWidth - contentWidth) / 2f
        top = (viewHeight - contentHeight) / 2f
    }

    /** Black-bar taps are rejected; the visible image edges map to exactly 0 and 1. */
    fun tap(x: Float, y: Float): NormalizedPoint? {
        if (!x.isFinite() || !y.isFinite() || x < left || x > left + contentWidth ||
            y < top || y > top + contentHeight) return null
        return NormalizedPoint(((x - left) / contentWidth).coerceIn(0f, 1f),
            ((y - top) / contentHeight).coerceIn(0f, 1f))
    }

    /** Both endpoints must lie inside the picture; reversed drags are supported. */
    fun drag(startX: Float, startY: Float, endX: Float, endY: Float): NormalizedBox? {
        val start = tap(startX, startY) ?: return null
        val end = tap(endX, endY) ?: return null
        val result = NormalizedBox(min(start.x, end.x), min(start.y, end.y),
            max(start.x, end.x), max(start.y, end.y))
        return result.takeIf { it.width >= .0001f && it.height >= .0001f }
    }
}
