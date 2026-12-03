package com.example.ai_camera.guidance

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class FramingIntent { PRESERVE_ENVIRONMENT, EMPHASIZE_SUBJECT }
enum class FramingAction { KEEP, CENTERED_ZOOM, TURN_THEN_ZOOM }

/** Focus is in the upright, visible preview; null means no identified focus region. */
data class FramingInput(
    val focus: NormalizedBox?,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val intent: FramingIntent,
    val currentZoom: Float,
    val minZoom: Float,
    val maxZoom: Float,
)

/**
 * Window coordinates refer to the current preview, not to a future camera frame.
 * For TURN_THEN_ZOOM, center offsets indicate the direction to reorient the camera;
 * the crop is only an approximation and must be recalculated after the view changes.
 */
data class FramingCandidate(
    val window: NormalizedBox,
    val action: FramingAction,
    val targetZoom: Float,
    val score: Float,
) {
    val turnOffsetX: Float get() = window.centerX - .5f
    val turnOffsetY: Float get() = window.centerY - .5f
}

data class FramingPlan(
    val candidates: List<FramingCandidate>,
    val recommended: FramingCandidate,
    val sourceWidth: Int,
    val sourceHeight: Int,
)

/** Fixed-ratio geometric proposals; scores are heuristics, not aesthetic ratings. */
class FramingPlanner {
    fun plan(input: FramingInput): FramingPlan {
        require(input.sourceWidth > 0 && input.sourceHeight > 0)
        require(input.minZoom.isFinite() && input.minZoom > 0f)
        require(input.maxZoom.isFinite() && input.maxZoom >= input.minZoom)
        require(input.currentZoom.isFinite() && input.currentZoom in input.minZoom..input.maxZoom)
        input.focus?.let { box ->
            require(box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite())
            require(box.left >= 0f && box.top >= 0f && box.right <= 1f && box.bottom <= 1f)
            require(box.left < box.right && box.top < box.bottom)
        }

        val original = candidate(input, NormalizedBox(0f, 0f, 1f, 1f))
        val result = mutableListOf(original)
        val minimumSize = max(input.currentZoom / input.maxZoom,
            input.focus?.let { max(it.width, it.height) } ?: 0f)
        // Stay just inside the legal boundary to avoid rounding a focus edge out.
        val lowerSize = max(.5f, minimumSize + EPSILON)
        // Square in normalized coordinates is the same aspect ratio as the source in pixels.
        val sizes = if (lowerSize >= 1f - EPSILON) emptyList() else
            listOf(.25f, .5f, .75f, 1f).map { 1f - (1f - lowerSize) * it }
        for (size in sizes) {
            val focus = input.focus
            val left = if (focus == null) (1f - size) / 2f else
                ((1f - size) / 2f).coerceIn(max(0f, focus.right - size), min(focus.left, 1f - size))
            val top = if (focus == null) (1f - size) / 2f else
                ((1f - size) / 2f).coerceIn(max(0f, focus.bottom - size), min(focus.top, 1f - size))
            val window = NormalizedBox(left, top, left + size, top + size)
            result.add(candidate(input, window))
        }
        val best = result.maxByOrNull { it.score } ?: original
        // Small heuristic differences do not justify asking the user to change the framing.
        val recommended = if (best.score - original.score >= MIN_GAIN) best else original
        return FramingPlan(result, recommended, input.sourceWidth, input.sourceHeight)
    }

    private fun candidate(input: FramingInput, window: NormalizedBox): FramingCandidate {
        val size = window.width
        val centered = abs(window.centerX - .5f) < EPSILON && abs(window.centerY - .5f) < EPSILON
        val action = when {
            size >= 1f - EPSILON -> FramingAction.KEEP
            centered -> FramingAction.CENTERED_ZOOM
            else -> FramingAction.TURN_THEN_ZOOM
        }
        val focus = input.focus
        val subjectSize = focus?.let { max(it.width, it.height) / size } ?: 0f
        val subjectCenter = focus?.let {
            val dx = abs((it.centerX - window.left) / size - .5f)
            val dy = abs((it.centerY - window.top) / size - .5f)
            (1f - (dx + dy)).coerceIn(0f, 1f)
        } ?: 0f
        val score = when (input.intent) {
            FramingIntent.PRESERVE_ENVIRONMENT -> .85f * size + .15f * subjectCenter
            FramingIntent.EMPHASIZE_SUBJECT -> if (focus == null) size else
                .7f * min(subjectSize / .55f, 1f) + .2f * subjectCenter + .1f * size
        }
        return FramingCandidate(window, action,
            (input.currentZoom / size).coerceIn(input.minZoom, input.maxZoom), score)
    }

    companion object {
        private const val EPSILON = .00001f
        private const val MIN_GAIN = .05f
    }
}
