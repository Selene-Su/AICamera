package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import kotlin.math.abs

/** Immutable cross-thread request. Windows are image ROI proposals, never detector observations. */
data class TargetAppearanceRequest(
    val trackId: Long,
    val origin: TargetOrigin,
    val target: DetectedObject,
    val referenceTimestampMs: Long,
    val searching: Boolean,
    val searchWindows: List<NormalizedBox>,
    val hasMemory: Boolean,
    val flowSeedId: Long = 0L,
)

/**
 * Session-only visual memory: an immutable selection anchor plus a small trusted view gallery.
 * A generic image encoder is not a trained person-ReID model. Never learn from predictions,
 * low-quality flow, ambiguous search windows or an unconfirmed recovery candidate.
 */
class TargetMemory(private val maximumRecentViews: Int = 4) {
    private val association = AssociationEngine()
    private var anchor: AppearanceTemplate? = null
    private val recent = ArrayDeque<AppearanceTemplate>()
    private var lastLearnedAtMs = Long.MIN_VALUE
    val available: Boolean get() = anchor != null
    val viewCount: Int get() = (if (anchor == null) 0 else 1) + recent.size
    val anchorTemplate: AppearanceTemplate? get() = anchor
    val templates: List<AppearanceTemplate> get() = listOfNotNull(anchor) + recent

    fun clear() { anchor = null; recent.clear(); lastLearnedAtMs = Long.MIN_VALUE }

    fun setAnchor(target: DetectedObject, timestampMs: Long): Boolean {
        if (anchor != null) return false
        val encoded = AppearanceTemplate.from(target) ?: return false
        anchor = encoded; lastLearnedAtMs = timestampMs
        return true
    }

    fun similarity(target: DetectedObject): Float? = templates.mapNotNull { association.cosine(it, target) }.maxOrNull()
    fun anchorSimilarity(target: DetectedObject): Float? = anchor?.let { association.cosine(it, target) }

    /** Only verified continuous identity can add a view; the original anchor is never overwritten. */
    fun learnVerifiedView(target: DetectedObject, timestampMs: Long, continuousQuality: Float): Boolean {
        if (!continuousQuality.isFinite() || continuousQuality < .78f) return false
        if (anchor == null) return setAnchor(target, timestampMs)
        val feature = AppearanceTemplate.from(target) ?: return false
        val anchorCosine = anchorSimilarity(target) ?: return false
        val best = similarity(target) ?: return false
        if (anchorCosine < .72f || best < .86f || timestampMs - lastLearnedAtMs < 450L || best > .997f) return false
        if (recent.size == maximumRecentViews) recent.removeFirst()
        recent.addLast(feature); lastLearnedAtMs = timestampMs
        return true
    }

    companion object {
        /** Bounded spatial neighbourhood around the last real observation, including scale changes. */
        fun regionSearchWindows(reference: NormalizedBox): List<NormalizedBox> {
            fun window(dx: Float, dy: Float, scale: Float = 1f): NormalizedBox {
                val w = (reference.width * scale).coerceIn(.025f, .95f)
                val h = (reference.height * scale).coerceIn(.025f, .95f)
                val cx = (reference.centerX + dx * reference.width).coerceIn(w / 2f, 1f - w / 2f)
                val cy = (reference.centerY + dy * reference.height).coerceIn(h / 2f, 1f - h / 2f)
                return NormalizedBox(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            }
            return listOf(window(0f, 0f), window(-.4f, 0f), window(.4f, 0f),
                window(0f, -.4f), window(0f, .4f), window(0f, 0f, .82f), window(0f, 0f, 1.2f),
                window(-.35f, -.35f), window(.35f, .35f)).distinct()
        }

        /** Collapse adjacent overlapping probes; a separated look-alike remains a competing identity. */
        fun distinctRegionHypotheses(candidates: List<DetectedObject>, similarity: (DetectedObject) -> Float?): List<DetectedObject> {
            val remaining = candidates.sortedByDescending { similarity(it) ?: -1f }.toMutableList()
            val result = ArrayList<DetectedObject>()
            while (remaining.isNotEmpty()) {
                val cluster = mutableListOf(remaining.removeAt(0))
                // Connected overlap neighbourhoods are a single probe cluster even when the
                // strongest view is on one side and a weaker window bridges to the other side.
                var expanded: Boolean
                do {
                    expanded = false
                    val iterator = remaining.iterator()
                    while (iterator.hasNext()) {
                        val candidate = iterator.next()
                        if (cluster.any { AssociationEngine.iou(it.box, candidate.box) >= .25f &&
                                abs(it.box.centerX - candidate.box.centerX) < maxOf(it.box.width, candidate.box.width) * .65f &&
                                abs(it.box.centerY - candidate.box.centerY) < maxOf(it.box.height, candidate.box.height) * .65f }) {
                            cluster += candidate; iterator.remove(); expanded = true
                        }
                    }
                } while (expanded)
                result += cluster.maxBy { similarity(it) ?: -1f }
            }
            return result
        }
    }
}
