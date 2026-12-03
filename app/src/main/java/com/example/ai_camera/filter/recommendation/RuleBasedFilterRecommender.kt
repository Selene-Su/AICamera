package com.example.ai_camera.filter.recommendation

import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics

/** All tunable scores are declared together; these are conservative image-statistic heuristics. */
data class RecommendationWeights(
    val naturalBaseline: Float = .42f,
    val clearBaseline: Float = .48f,
    val lowContrastBonus: Float = .25f,
    val lowSaturationBonus: Float = .2f,
    val coolLightBonus: Float = .5f,
    val lowLightWarmBonus: Float = .08f,
    val warmPenalty: Float = .6f,
    val portraitBaseline: Float = .45f,
    val portraitPresenceBonus: Float = .45f,
    val portraitHighlightBonus: Float = .16f,
    val landscapeModeBonus: Float = .3f,
    val landscapeBaseline: Float = .25f,
    val portraitLandscapePenalty: Float = .75f,
    val highlightPenalty: Float = .6f,
    val shadowPenalty: Float = .25f,
    val oversaturationPenalty: Float = .4f,
    val filmBaseline: Float = .29f,
    val monoBaseline: Float = .24f,
    val portraitThreshold: Float = .06f,
    val extremeShadowRatio: Float = .65f,
    val extremeHighlightRatio: Float = .55f,
    val minimumMeanLumaForEnhancement: Float = .12f,
    val contrastRangeReference: Float = .6f,
    val saturationReference: Float = .6f,
    val oversaturationStart: Float = .7f,
    val oversaturationSpan: Float = .3f,
    val warmthReference: Float = .25f,
    val portraitAreaReference: Float = .35f,
    val lowLightThreshold: Float = .35f,
    val warmBaseline: Float = .3f,
    val filmContrastBonus: Float = .05f,
    val monoContrastBonus: Float = .1f,
    val monoColorComplexityBonus: Float = .1f,
)

class RuleBasedFilterRecommender(private val weights: RecommendationWeights = RecommendationWeights()) {
    fun recommend(features: SceneFeatures, limit: Int = 3): List<FilterRecommendation> {
        val started = System.nanoTime()
        val result = score(features).take(limit)
        FilterDiagnostics.event("filter_recommendation_generated", durationNs = System.nanoTime() - started)
        return result
    }

    private fun score(f: SceneFeatures): List<FilterRecommendation> {
        fun item(id: FilterPresetId, score: Float, reason: String) = FilterRecommendation(id,
            score.coerceIn(0f, 1f), if (id == FilterPresetId.NATURAL) 1f else .75f, reason, createdAtMs = f.timestampMs)
        if (!f.isValid() || !f.targetReliable || !f.deviceStable || f.meanLuma < weights.minimumMeanLumaForEnhancement ||
            f.shadowClipRatio > weights.extremeShadowRatio || f.highlightClipRatio > weights.extremeHighlightRatio) {
            return listOf(item(FilterPresetId.NATURAL, 1f, "UNRELIABLE"))
        }
        val range = f.p90Luma - f.p10Luma
        val lowContrast = (1f - range / weights.contrastRangeReference).coerceIn(0f, 1f)
        val lowSat = (1f - f.meanSaturation / weights.saturationReference).coerceIn(0f, 1f)
        val oversaturation = ((f.meanSaturation - weights.oversaturationStart) / weights.oversaturationSpan).coerceIn(0f, 1f)
        val coolness = (-f.warmth / weights.warmthReference).coerceIn(0f, 1f)
        val alreadyWarm = (f.warmth / weights.warmthReference).coerceIn(0f, 1f)
        val person = (f.personAreaRatio / weights.portraitAreaReference).coerceIn(0f, 1f)
        val highlights = f.highlightClipRatio * weights.highlightPenalty
        val shadows = f.shadowClipRatio * weights.shadowPenalty
        val candidates = mutableListOf(
            item(FilterPresetId.NATURAL, weights.naturalBaseline + highlights + shadows, "NATURAL_BASELINE"),
            item(FilterPresetId.CLEAR, weights.clearBaseline + lowContrast * weights.lowContrastBonus +
                lowSat * weights.lowSaturationBonus - highlights - shadows - oversaturation * weights.oversaturationPenalty, "CLEAR_BASELINE"),
            item(FilterPresetId.WARM_LIGHT, weights.warmBaseline + coolness * weights.coolLightBonus +
                ifLowLight(f.meanLuma) - alreadyWarm * weights.warmPenalty - highlights, "COOL_LIGHT"),
            item(FilterPresetId.VIVID_LANDSCAPE, weights.landscapeBaseline +
                (if (f.sceneMode == SceneMode.LANDSCAPE) weights.landscapeModeBonus else 0f) +
                lowSat * weights.lowSaturationBonus - person * weights.portraitLandscapePenalty - highlights -
                oversaturation * weights.oversaturationPenalty, "LANDSCAPE_LOW_SATURATION"),
            item(FilterPresetId.SOFT_FILM, weights.filmBaseline + lowContrast * weights.filmContrastBonus, "FILM_CANDIDATE"),
            item(FilterPresetId.MONO, weights.monoBaseline + range * weights.monoContrastBonus +
                oversaturation * weights.monoColorComplexityBonus, "MONO_CANDIDATE"),
        )
        if (f.personAreaRatio >= weights.portraitThreshold) {
            candidates += item(FilterPresetId.SOFT_PORTRAIT, weights.portraitBaseline + person * weights.portraitPresenceBonus +
                (f.p90Luma * weights.portraitHighlightBonus) - shadows, "PORTRAIT_HIGHLIGHTS")
        }
        // Film and mono can be candidates, but never lead an automatic recommendation.
        val winner = candidates.filter { it.presetId != FilterPresetId.SOFT_FILM && it.presetId != FilterPresetId.MONO }
            .sortedWith(order).first()
        return listOf(winner) + candidates.filter { it.presetId != winner.presetId }.map {
            if (it.presetId == FilterPresetId.MONO || it.presetId == FilterPresetId.SOFT_FILM)
                it.copy(score = minOf(it.score, (winner.score - .001f).coerceAtLeast(0f))) else it
        }.sortedWith(order)
    }

    private fun ifLowLight(luma: Float) = if (luma < weights.lowLightThreshold) weights.lowLightWarmBonus else 0f
    private val order = compareByDescending<FilterRecommendation> { it.score }.thenBy { it.presetId.ordinal }
}
