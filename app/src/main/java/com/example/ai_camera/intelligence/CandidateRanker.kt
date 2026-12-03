package com.example.ai_camera.intelligence

import com.example.ai_camera.guidance.*
import kotlin.math.abs
import kotlin.math.sqrt

data class CandidateAssessment(
    val candidate: FramingCandidate,
    val aestheticMean: Float,
    /** Similarity between all Places365 probabilities in source and proposed crop. */
    val semanticRetention: Float,
)

data class RankedComposition(val plan: FramingPlan, val advice: CompositionAdvice)

/** Learned image quality and scene preservation rank feasible geometry; neither authorizes a camera command alone. */
class CandidateRanker {
    fun rank(plan: FramingPlan, assessments: List<CandidateAssessment>, nowMs: Long,
             trackId: Long?, environment: Boolean, sourceSceneConfidence: Float): RankedComposition {
        val original = plan.candidates.first { it.action == FramingAction.KEEP }
        fun keep() = RankedComposition(plan.copy(recommended = original), CompositionAdvice(
            CompositionAction.KEEP, original.targetZoom, confidence = .8f, timestampMs = nowMs,
            trackId = trackId, window = original.window))
        if (assessments.size != plan.candidates.size || assessments.map { it.candidate }.toSet() != plan.candidates.toSet() ||
            !sourceSceneConfidence.isFinite() || sourceSceneConfidence !in 0f..1f) return keep()
        if (assessments.any { !it.aestheticMean.isFinite() || it.aestheticMean !in 1f..10f ||
            !it.semanticRetention.isFinite() || it.semanticRetention !in 0f..1f }) return keep()
        val base = assessments.firstOrNull { it.candidate == original } ?: return keep()
        // Low top-one confidence often means a plausible mixture (window + desk + foliage),
        // not an invalid scene. Preserve that full mixture and demand a larger quality gain.
        val threshold = (if (environment) .45f else .25f) + if (sourceSceneConfidence < .2f) .15f else 0f
        val safe = assessments.filter { a -> a.candidate in plan.candidates &&
            a.semanticRetention >= if (environment) .85f else .65f }
        val best = safe.maxByOrNull { .75f * it.aestheticMean / 10f + .25f * it.semanticRetention } ?: return keep()
        val gain = best.aestheticMean - base.aestheticMean
        if (best.candidate.action == FramingAction.KEEP || gain < threshold ||
            best.semanticRetention < base.semanticRetention * .65f) return keep()
        // Scores are model outputs; confidence is a conservative control confidence, not calibrated accuracy.
        val confidence = (.65f + (gain - threshold) * .1f).coerceIn(.65f, .85f)
        val candidate = best.candidate
        val window = candidate.window
        val dx = window.centerX - .5f; val dy = window.centerY - .5f
        val move = candidate.action == FramingAction.TURN_THEN_ZOOM
        // The pan target can have both horizontal and vertical displacement.
        val horizontal = if (move && abs(dx) > .025f)
            if (dx > 0) MoveDirection.RIGHT else MoveDirection.LEFT else null
        val vertical = if (move && abs(dy) > .025f)
            if (dy > 0) MoveDirection.DOWN else MoveDirection.UP else null
        val advice = CompositionAdvice(if (move) CompositionAction.REFRAME else CompositionAction.ZOOM,
            candidate.targetZoom, horizontal, vertical, confidence, nowMs, trackId, window)
        val scored = plan.candidates.map { c -> c.copy(score = assessments.first { it.candidate == c }.aestheticMean / 10f) }
        return RankedComposition(plan.copy(candidates = scored, recommended = scored[plan.candidates.indexOf(candidate)]), advice)
    }
}

/** Bhattacharyya overlap preserves a mixed scene without depending on one fragile top label. */
internal object SceneConsistency {
    fun overlap(source: FloatArray, crop: FloatArray): Float {
        require(source.isNotEmpty() && source.size == crop.size)
        require(source.all { it.isFinite() && it >= 0f } && crop.all { it.isFinite() && it >= 0f })
        val sourceSum = source.sum(); val cropSum = crop.sum()
        require(sourceSum.isFinite() && cropSum.isFinite() && sourceSum > 0f && cropSum > 0f)
        return source.indices.sumOf { sqrt((source[it] / sourceSum * (crop[it] / cropSum)).toDouble()) }
            .toFloat().coerceIn(0f, 1f)
    }
}
