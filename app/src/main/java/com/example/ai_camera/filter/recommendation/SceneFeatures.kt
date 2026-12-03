package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.guidance.DetectedObject

enum class SceneMode { SUBJECT, LANDSCAPE }

/** Luminance/saturation/ratios are [0,1]; warmth is (red-blue)/255 in [-1,1]. */
data class SceneFeatures(
    val timestampMs: Long,
    val meanLuma: Float,
    val p10Luma: Float,
    val p90Luma: Float,
    val meanSaturation: Float,
    val warmth: Float,
    val highlightClipRatio: Float,
    val shadowClipRatio: Float,
    val personAreaRatio: Float,
    val dominantLabels: Set<String> = emptySet(),
    val sceneMode: SceneMode = SceneMode.SUBJECT,
    val targetReliable: Boolean = true,
    val deviceStable: Boolean = true,
) {
    internal fun withDetectedSubjects(objects: List<DetectedObject>): SceneFeatures {
        val area = objects.sumOf {
            if (it.label.equals("person", ignoreCase = true)) (it.box.width * it.box.height).coerceIn(0f, 1f).toDouble()
            else 0.0
        }
        return copy(personAreaRatio = area.toFloat().coerceIn(0f, 1f), dominantLabels = objects.map { it.label }.toSet())
    }

    fun isValid(): Boolean = timestampMs >= 0 && listOf(meanLuma, p10Luma, p90Luma,
        meanSaturation, highlightClipRatio, shadowClipRatio, personAreaRatio).all {
        it.isFinite() && it in 0f..1f
    } && warmth.isFinite() && warmth in -1f..1f && p10Luma <= p90Luma
}
