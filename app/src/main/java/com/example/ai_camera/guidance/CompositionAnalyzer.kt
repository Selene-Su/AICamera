package com.example.ai_camera.guidance

import kotlin.math.abs
import kotlin.math.min

/** Distances from the visible subject box to each edge of the preview, in 0..1. */
data class SubjectEdgeDistances(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Geometric observations only; these values are not an aesthetic score. */
data class CompositionAnalysis(
    val centerOffsetX: Float,
    val centerOffsetY: Float,
    val subjectWidthFraction: Float,
    val subjectHeightFraction: Float,
    val subjectAreaFraction: Float,
    val edgeDistances: SubjectEdgeDistances,
    /** A visible box near an edge may be truncated; a box cannot prove completeness. */
    val touchesPreviewEdge: Boolean,
    val targetFrame: NormalizedBox,
    val currentZoom: Float,
    val recommendedZoom: Float,
    val framingAxis: FramingAxis,
    val zoomAtLimit: Boolean,
)

/** Pure geometry on the existing upright, mirrored-if-front, visible preview coordinates. */
class CompositionAnalyzer(private val safeAreaFraction: Float = .90f) {
    init {
        require(safeAreaFraction > 0f && safeAreaFraction < 1f)
    }

    fun analyze(box: NormalizedBox, currentZoom: Float, minZoom: Float, maxZoom: Float): CompositionAnalysis {
        require(box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite())
        require(box.left >= 0f && box.top >= 0f && box.right <= 1f && box.bottom <= 1f)
        require(box.width > 0f && box.height > 0f)
        require(minZoom.isFinite() && minZoom > 0f)
        require(maxZoom.isFinite() && maxZoom >= minZoom)
        require(currentZoom.isFinite() && currentZoom > 0f)
        val zoom = currentZoom.coerceIn(minZoom, maxZoom)
        val widthScale = safeAreaFraction / box.width
        val heightScale = safeAreaFraction / box.height
        val scale = min(widthScale, heightScale)
        val width = box.width * scale
        val height = box.height * scale
        val desiredZoom = zoom * scale
        val edges = SubjectEdgeDistances(box.left, box.top, 1f - box.right, 1f - box.bottom)
        val axis = when {
            abs(widthScale / heightScale - 1f) <= .03f -> FramingAxis.BOTH
            widthScale < heightScale -> FramingAxis.WIDTH
            else -> FramingAxis.HEIGHT
        }
        return CompositionAnalysis(
            centerOffsetX = box.centerX - .5f,
            centerOffsetY = box.centerY - .5f,
            subjectWidthFraction = box.width,
            subjectHeightFraction = box.height,
            subjectAreaFraction = box.width * box.height,
            edgeDistances = edges,
            touchesPreviewEdge = min(min(edges.left, edges.right), min(edges.top, edges.bottom)) <= .01f,
            targetFrame = NormalizedBox(.5f - width / 2, .5f - height / 2, .5f + width / 2, .5f + height / 2),
            currentZoom = zoom,
            recommendedZoom = desiredZoom.coerceIn(minZoom, maxZoom),
            framingAxis = axis,
            zoomAtLimit = desiredZoom < minZoom - .001f || desiredZoom > maxZoom + .001f,
        )
    }
}
