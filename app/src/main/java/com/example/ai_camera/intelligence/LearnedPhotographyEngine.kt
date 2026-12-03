package com.example.ai_camera.intelligence

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.example.ai_camera.ai.runtime.*
import com.example.ai_camera.filter.recommendation.*
import com.example.ai_camera.guidance.*
import kotlin.math.exp
import kotlin.math.roundToInt

data class PhotographyAssessment(
    val composition: RankedComposition,
    val rankingFeatures: RankingFeatures?,
    val recommendations: List<FilterRecommendation>,
    val sceneLabel: String,
    val sceneConfidence: Float,
    val modelDiagnostics: Map<String, String> = emptyMap(),
)

/** Detector-worker owner. All models share the original frame; filter candidates never run separate CNNs. */
class LearnedPhotographyEngine(context: Context, private val ranking: FilterRankingModel) : AutoCloseable {
    private val context = context.applicationContext
    private val encoder = VisualEncoder(this.context)
    private val router = BackendRouter(this.context)
    private val adaptive = AdaptiveLutModel(this.context)
    private var aesthetic: ModelRuntime? = null
    private var scene: ModelRuntime? = null
    private val labels = this.context.assets.open("models/categories_places365.txt").bufferedReader().useLines { lines ->
        lines.map { it.substringBefore(' ').drop(3) }.toList()
    }
    private val indoor = this.context.assets.open("models/IO_places365.txt").bufferedReader().useLines { lines ->
        lines.map { it.trim().substringAfterLast(' ') == "1" }.toList()
    }
    private val planner = FramingPlanner()
    private val ranker = CandidateRanker()
    private var failedUntilMs = 0L

    /** Bounded top-three association features; arbitrary regions remain LK-only until a real detection agrees. */
    fun enrich(bitmap: Bitmap, objects: List<DetectedObject>): List<DetectedObject> = objects.mapIndexed { i, item ->
        if (i >= 3) item else runCatching {
            val b = item.box
            val feature = encoder.encode(bitmap, RectF(b.left, b.top, b.right, b.bottom))
            item.copy(appearance = feature, appearanceModelId = encoder.modelId)
        }.getOrDefault(item)
    }

    fun assess(bitmap: Bitmap, objects: List<DetectedObject>, statistics: SceneFeatures,
               target: GuidanceState?, zoom: Float, minZoom: Float, maxZoom: Float,
               environment: Boolean, nowMs: Long): PhotographyAssessment? {
        if (nowMs < failedUntilMs) return null
        return try {
            val sourceScene = sceneProbabilities(bitmap)
            val dominant = sourceScene.indices.maxByOrNull { sourceScene[it] } ?: return null
            val sourceConfidence = sourceScene[dominant]
            val sourceAesthetic = aestheticDistribution(bitmap)
            val fullEmbedding = encoder.encode(bitmap)
            val sceneFeatures = sceneFeatures(sourceScene, objects)
            val rankingFeatures = ranking.features(fullEmbedding, sourceAesthetic, sceneFeatures, statistics)
            val adaptivePrediction = if (statistics.meanLuma >= .12f && statistics.p90Luma - statistics.p10Luma >= .15f)
                runCatching { adaptive.predict(bitmap) }.getOrNull() else null
            val focus = target?.target?.let { selected ->
                objects.filter { it.label == selected.label }.maxByOrNull { overlap(it.box, selected.box) }
                    ?.takeIf { overlap(it.box, selected.box) > .5f }?.box
                    ?: selected.box.takeIf { target.targetOrigin == TargetOrigin.USER_REGION && target.trackingStatus == TrackingStatus.TRACKING }
            }
            val proposals = planner.plan(FramingInput(focus, bitmap.width, bitmap.height,
                if (environment) FramingIntent.PRESERVE_ENVIRONMENT else FramingIntent.EMPHASIZE_SUBJECT,
                zoom.coerceIn(minZoom, maxZoom), minZoom, maxZoom))
            // Three feasible crops keep the UI and the model work bounded. Ignore geometric heuristic scores.
            val candidates = proposals.candidates.let { list ->
                if (list.size <= 3) list else listOf(list.first(), list[list.size / 2], list.last())
            }
            val plan = proposals.copy(candidates = candidates, recommended = candidates.first())
            val assessments = candidates.map { candidate ->
                if (candidate.action == FramingAction.KEEP) CandidateAssessment(candidate, mean(sourceAesthetic), 1f)
                else {
                    val crop = crop(bitmap, candidate.window)
                    try {
                        val distribution = aestheticDistribution(crop)
                        val semantics = sceneProbabilities(crop)
                        val retained = SceneConsistency.overlap(sourceScene, semantics)
                        CandidateAssessment(candidate, mean(distribution), retained)
                    } finally { if (crop !== bitmap) crop.recycle() }
                }
            }
            var composition = ranker.rank(plan, assessments, nowMs, target?.trackId, environment, sourceConfidence)
            if (!environment && (target?.trackingStatus != TrackingStatus.TRACKING || focus == null)) {
                composition = composition.copy(advice = CompositionAdvice(CompositionAction.KEEP, zoom,
                    confidence = .8f, timestampMs = nowMs, trackId = target?.trackId,
                    window = NormalizedBox(0f, 0f, 1f, 1f)))
            }
            composition = composition.copy(advice = composition.advice.copy(referenceSubject = focus))
            PhotographyAssessment(composition, rankingFeatures, ranking.recommend(rankingFeatures, nowMs, adaptivePrediction, statistics),
                labels.getOrElse(dominant) { "unknown" }, sourceConfidence,
                mapOf("appearance" to encoder.diagnostics().toString(), "aesthetic" to aesthetic?.diagnostics().toString(),
                    "scene" to scene?.diagnostics().toString(), "adaptiveLut" to adaptive.diagnostics().toString()))
        } catch (error: Exception) {
            failedUntilMs = nowMs + 5000L
            android.util.Log.w("PhotographyModels", "Model assessment unavailable; keeping current frame", error)
            null
        } catch (error: LinkageError) {
            failedUntilMs = Long.MAX_VALUE
            android.util.Log.w("PhotographyModels", "Runtime unavailable; photography remains usable", error)
            null
        }
    }

    private fun aestheticDistribution(bitmap: Bitmap): FloatArray {
        val model = aesthetic ?: router.open(VisionModelProfiles.AESTHETIC).also { aesthetic = it }
        val values = model.infer(ModelInput(preprocess(bitmap, nchw = false))).values
        require(values.size == 10 && values.all { it.isFinite() && it >= 0f })
        val sum = values.sum(); require(sum > .9f && sum < 1.1f)
        return FloatArray(10) { values[it] / sum }
    }
    private fun sceneProbabilities(bitmap: Bitmap): FloatArray {
        val model = scene ?: router.open(VisionModelProfiles.SCENE).also { scene = it }
        val logits = model.infer(ModelInput(preprocess(bitmap, nchw = true))).values
        require(logits.size == 365 && logits.all { it.isFinite() })
        val max = logits.max(); val p = FloatArray(logits.size) { exp((logits[it] - max).toDouble()).toFloat() }
        val sum = p.sum(); require(sum > 0f)
        return FloatArray(p.size) { p[it] / sum }
    }
    private fun sceneFeatures(probabilities: FloatArray, objects: List<DetectedObject>): FloatArray {
        // Class aggregation maps learned Places labels; it is not an invented seven-class trained head.
        val result = FloatArray(7)
        probabilities.forEachIndexed { i, p ->
            val name = labels.getOrElse(i) { "" }
            when {
                NATURAL_WORDS.any { it in name } -> result[1] += p
                ARCHITECTURE_WORDS.any { it in name } -> result[2] += p
                indoor.getOrElse(i) { false } -> result[6] += p
                else -> result[3] += p
            }
        }
        result[0] = objects.filter { it.label == "person" }.maxOfOrNull { it.score } ?: 0f
        result[4] = objects.filter { it.label in FOOD_LABELS }.maxOfOrNull { it.score } ?: 0f
        // Index 5 reserved for a future learned night classifier. Brightness is not scene confidence.
        return result
    }
    private fun preprocess(bitmap: Bitmap, nchw: Boolean): FloatArray {
        // Places365 upstream: resize to 256x256 then center-crop224; NIMA: full resize224.
        val intermediate = Bitmap.createScaledBitmap(bitmap, if (nchw) 256 else 224, if (nchw) 256 else 224, true)
        val resized = if (nchw) Bitmap.createBitmap(intermediate, 16, 16, 224, 224) else intermediate
        try {
            val pixels = IntArray(224 * 224); resized.getPixels(pixels, 0, 224, 0, 0, 224, 224)
            val out = FloatArray(pixels.size * 3)
            for (i in pixels.indices) {
                val color = pixels[i]
                for (c in 0..2) {
                    val channel = (color ushr (16 - c * 8)) and 255
                    if (nchw) out[c * pixels.size + i] = (channel / 255f - MEAN[c]) / STD[c]
                    else out[i * 3 + c] = channel / 127.5f - 1f
                }
            }
            return out
        } finally {
            if (resized !== bitmap) resized.recycle()
            if (intermediate !== resized && intermediate !== bitmap) intermediate.recycle()
        }
    }
    private fun mean(p: FloatArray): Float = p.indices.sumOf { ((it + 1) * p[it]).toDouble() }.toFloat()
    private fun overlap(a: NormalizedBox, b: NormalizedBox): Float {
        val area = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f) *
            (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        return area / (a.width * a.height + b.width * b.height - area).coerceAtLeast(.0001f)
    }
    private fun crop(bitmap: Bitmap, window: NormalizedBox): Bitmap {
        val left = (window.left * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
        val top = (window.top * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
        val right = (window.right * bitmap.width).roundToInt().coerceIn(left + 1, bitmap.width)
        val bottom = (window.bottom * bitmap.height).roundToInt().coerceIn(top + 1, bitmap.height)
        return Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    }
    fun diagnostics(): Map<String, Any> = mapOf("aesthetic" to (aesthetic?.diagnostics().toString()),
        "scene" to (scene?.diagnostics().toString()), "adaptiveLut" to adaptive.diagnostics().toString(), "ranking" to ranking.diagnostics())
    override fun close() { aesthetic?.close(); aesthetic = null; scene?.close(); scene = null; encoder.close(); adaptive.close() }
    companion object {
        private val MEAN = floatArrayOf(.485f, .456f, .406f)
        private val STD = floatArrayOf(.229f, .224f, .225f)
        private val NATURAL_WORDS = listOf("beach", "forest", "mountain", "ocean", "lake", "river", "field", "desert", "waterfall", "valley", "glacier", "garden", "snow", "canyon", "sky", "coast")
        private val ARCHITECTURE_WORDS = listOf("building", "tower", "skyscraper", "street", "bridge", "palace", "temple", "church", "castle", "facade", "plaza", "arch")
        private val FOOD_LABELS = setOf("banana", "apple", "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake")
    }
}
