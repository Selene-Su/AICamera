package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class AppearanceTemplate(val modelId: String, val values: List<Float>) {
    companion object {
        fun from(detection: DetectedObject): AppearanceTemplate? {
            val id = detection.appearanceModelId?.takeIf { it.isNotBlank() } ?: return null
            val values = detection.appearance?.takeIf { it.size >= 4 && it.all(Float::isFinite) } ?: return null
            val norm = sqrt(values.sumOf { it.toDouble() * it })
            if (!norm.isFinite() || norm < 1e-6) return null
            return AppearanceTemplate(id, values.map { (it / norm).toFloat() })
        }
    }
}

data class AssociationResult(val detection: DetectedObject?, val confidence: Float, val reason: String)

/** Motion is a spatial gate. Appearance is required after identity ambiguity for a manual selection. */
class AssociationEngine {
    fun associate(previous: DetectedObject, predicted: NormalizedBox, candidates: List<DetectedObject>,
                  elapsedMs: Long, manual: Boolean, template: AppearanceTemplate?,
                  requireAppearance: Boolean, gallery: List<AppearanceTemplate> = listOfNotNull(template),
                  lastFullBox: NormalizedBox? = null): AssociationResult {
        val allowance = max(.12f + .45f * (elapsedMs.coerceIn(0L, 1000L) / 1000f),
            min(.40f, max(previous.box.width, previous.box.height) * .55f))
        data class Ranked(val detection: DetectedObject, val rank: Float, val overlap: Float, val appearance: Float?)
        val ranked = candidates.asSequence().filter { it.label == previous.label }.mapNotNull { candidate ->
            val widthRatio = candidate.box.width / previous.box.width
            val heightRatio = candidate.box.height / previous.box.height
            if (widthRatio !in .4f..2.5f || heightRatio !in .4f..2.5f) {
                // A narrow visible sliver is not the physical size of the object that re-enters.
                if (lastFullBox == null || !requireAppearance || !manual || !candidate.box.fullyInside() ||
                    candidate.box.width / lastFullBox.width !in .8f..1.25f ||
                    candidate.box.height / lastFullBox.height !in .8f..1.25f) return@mapNotNull null
                if (!compatibleAxis(widthRatio, previous.box.left, previous.box.right) ||
                    !compatibleAxis(heightRatio, previous.box.top, previous.box.bottom)) return@mapNotNull null
            }
            val distance = hypot(candidate.box.centerX - predicted.centerX, candidate.box.centerY - predicted.centerY)
            if (distance > allowance) return@mapNotNull null
            val overlap = iou(candidate.box, predicted)
            val anchorSimilarity = template?.let { cosine(it, candidate) }
            val appearance = gallery.mapNotNull { cosine(it, candidate) }.maxOrNull()
            if ((requireAppearance || (manual && template != null)) &&
                (appearance == null || appearance < if (requireAppearance) .90f else .82f)) return@mapNotNull null
            // A contradictory embedding vetoes even a perfect box overlap.
            if (appearance != null && appearance < .72f) return@mapNotNull null
            // A recently learned angle cannot erase disagreement with the immutable user anchor.
            if (anchorSimilarity != null && anchorSimilarity < .68f) return@mapNotNull null
            if (manual && !requireAppearance && overlap < .30f) return@mapNotNull null
            val size = min(widthRatio, 1f / widthRatio) * min(heightRatio, 1f / heightRatio)
            val rank = 2f * overlap + 1f - distance / allowance + .25f * size +
                .03f * candidate.score + (appearance ?: 0f) * 2f
            Ranked(candidate, rank, overlap, appearance)
        }.sortedWith(compareByDescending<Ranked> { it.rank }.thenBy { it.detection.box.left }
            .thenBy { it.detection.box.top }).toList()
        val best = ranked.firstOrNull() ?: return AssociationResult(null, 0f,
            if (requireAppearance) "appearance_unconfirmed" else "no_spatial_match")
        val second = ranked.getOrNull(1)
        if (second != null) {
            val ambiguous = if (requireAppearance) {
                // Same-class semantic encoders can confuse two near-identical objects.
                (best.appearance!! - second.appearance!!) < .06f || best.rank - second.rank < .20f
            } else if (manual) best.overlap - second.overlap < .20f else best.rank - second.rank < .12f
            if (ambiguous) return AssociationResult(null, 0f, "ambiguous_candidates")
        }
        return AssociationResult(best.detection, best.appearance ?: best.overlap.coerceIn(.3f, 1f),
            if (best.appearance != null) "appearance_motion_class" else "continuous_geometry")
    }

    fun cosine(template: AppearanceTemplate, candidate: DetectedObject): Float? {
        if (candidate.appearanceModelId != template.modelId) return null
        val values = candidate.appearance ?: return null
        if (values.size != template.values.size || values.any { !it.isFinite() }) return null
        val norm = sqrt(values.sumOf { it.toDouble() * it })
        if (norm < 1e-6 || !norm.isFinite()) return null
        return (values.indices.sumOf { values[it].toDouble() / norm * template.values[it] }).toFloat().coerceIn(-1f, 1f)
    }

    companion object {
        private const val EDGE = .01f
        internal fun NormalizedBox.fullyInside() = left > EDGE && right < 1f - EDGE && top > EDGE && bottom < 1f - EDGE
        private fun compatibleAxis(ratio: Float, start: Float, end: Float) = ratio in .4f..2.5f ||
            (ratio > 2.5f && (start <= EDGE || end >= 1f - EDGE))

        fun iou(a: NormalizedBox, b: NormalizedBox): Float {
            val intersection = max(0f, min(a.right, b.right) - max(a.left, b.left)) *
                max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
            val union = a.width * a.height + b.width * b.height - intersection
            return if (union > 0f) intersection / union else 0f
        }
    }
}
