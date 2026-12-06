package com.example.ai_camera.intelligence

import android.content.Context
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.filter.recommendation.SceneFeatures
import kotlin.math.exp
import kotlin.math.sqrt

data class RankingFeatures(val values: FloatArray, val timestampMs: Long, val modelId: String)

/** One shared visual encoding and a single small head produce all seven scores on CPU. */
class FilterRankingModel(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("filter_preference_v1", Context.MODE_PRIVATE)
    private val head = PairwisePreferenceModel(FilterPresetId.MUTED_NATURAL.ordinal + 1, DIMENSIONS)
    init {
        if (preferences.getString("featureVersion", null) == FEATURE_VERSION)
            preferences.getString("weights", null)?.let { head.restore(it) }
        else preferences.edit().clear().apply()
    }

    fun features(embedding: List<Float>, aesthetic: FloatArray, scene: FloatArray, statistics: SceneFeatures): RankingFeatures? {
        if (embedding.isEmpty() || embedding.any { !it.isFinite() } || aesthetic.size != 10 ||
            aesthetic.any { !it.isFinite() } || scene.size != 7 || scene.any { !it.isFinite() } || !statistics.isValid()) return null
        val x = FloatArray(DIMENSIONS)
        // Fixed pooling is a feature adapter; the weights below are learned from accepted comparisons.
        for (i in embedding.indices) x[i % 32] += embedding[i]
        val norm = sqrt(x.take(32).sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(.00001f)
        for (i in 0 until 32) x[i] /= norm
        for (i in 0 until 10) x[32 + i] = aesthetic[i].coerceIn(0f, 1f)
        for (i in 0 until 7) x[42 + i] = scene.getOrElse(i) { 0f }.coerceIn(0f, 1f)
        x[49] = statistics.meanLuma; x[50] = statistics.meanSaturation; x[51] = statistics.warmth
        x[52] = statistics.p90Luma - statistics.p10Luma; x[53] = statistics.personAreaRatio; x[54] = 1f
        return RankingFeatures(x, statistics.timestampMs, FEATURE_VERSION)
    }

    fun recommend(features: RankingFeatures?, timestampMs: Long, prior: AdaptiveLutPrediction? = null,
                  statistics: SceneFeatures? = null): List<FilterRecommendation> {
        if (statistics != null && (!statistics.isValid() || statistics.meanLuma < .12f ||
            statistics.p90Luma - statistics.p10Luma < .15f || statistics.shadowClipRatio > .6f ||
            statistics.highlightClipRatio > .5f)) {
            return listOf(FilterRecommendation(FilterPresetId.NATURAL, 1f, 0f, "UNRELIABLE", createdAtMs = timestampMs))
        }
        val validPrior = prior?.takeIf { it.numericallyValid && it.clippedChannelRatio <= .35f &&
            it.presetScores.keys.containsAll(LookCatalog.presets) && it.presetScores.values.all { s -> s.isFinite() && s in 0f..1f } }
        val personalized = features != null && head.ready
        if (!personalized && validPrior == null) {
            // Cold-start choices carry no aesthetic ordering or invented confidence.
            return listOf(FilterPresetId.NATURAL, FilterPresetId.CLEAR, FilterPresetId.SOFT_FILM).map {
                FilterRecommendation(it, .5f, 0f, "PREFERENCE_WARMUP", createdAtMs = timestampMs)
            }
        }
        val personalScores = if (personalized) head.scores(checkNotNull(features).values) else FloatArray(FilterPresetId.MUTED_NATURAL.ordinal + 1)
        val logits = LookCatalog.presets.map { id ->
            // Learned expert-enhancement similarity is a prior, not a human preference probability.
            val distance = validPrior?.presetDistances?.get(id)
            (if (distance != null && distance.isFinite()) -distance / .08f else 0f) + personalScores[id.ordinal]
        }
        val maximum = logits.max()
        val probabilities = logits.map { exp((it - maximum).toDouble()) }
        val sum = probabilities.sum()
        return LookCatalog.presets.mapIndexed { i, id ->
            FilterRecommendation(id, (probabilities[i] / sum).toFloat(), if (personalized) .6f else .5f,
                if (personalized) "LOCAL_PREFERENCE" else "ADAPTIVE_LUT_PRIOR", createdAtMs = timestampMs)
        }.sortedByDescending { it.score }.take(3)
    }

    fun observeCapture(features: RankingFeatures, selected: FilterPresetId, compared: Set<FilterPresetId>) {
        if (features.modelId != FEATURE_VERSION || selected.isFilmStock) return
        if (head.observeCapture(features.values, selected.ordinal, compared.filterNot { it.isFilmStock }.map { it.ordinal }.toSet())) {
            // Only model coefficients and aggregate counts persist. No image/embedding/event history.
            preferences.edit().putString("featureVersion", FEATURE_VERSION).putString("weights", head.snapshot()).apply()
        }
    }
    fun clear() { head.reset(); preferences.edit().clear().apply() }
    fun diagnostics() = mapOf("featureVersion" to FEATURE_VERSION, "acceptedCaptures" to head.acceptedCaptures,
        "ready" to head.ready, "pretrainedPreferenceHead" to false,
        "coldStartPrior" to "Image-Adaptive-3DLUT FiveK expert enhancement; LUT-distance ranking")
    companion object {
        const val DIMENSIONS = 55
        const val FEATURE_VERSION = "mobilenet-b3ad0401+nima-09b69bc5+places-8eb6c7ee/pool32-v1"
    }
}
