package com.example.ai_camera.filter.recommendation

import android.graphics.Bitmap
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics
import com.example.ai_camera.guidance.DetectedObject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Sequential worker only: samples the borrowed upright bitmap, never retains or copies it. */
class SceneFeatureExtractor {
    private val histogram = IntArray(256)
    // A tiny numerical spatial signature catches pans with unchanged global colour averages.
    private val tileSums = FloatArray(64)
    private val tileCounts = IntArray(64)
    private val previousTiles = FloatArray(64)
    private var tilesValid = false
    private var lastSampleMs = Long.MIN_VALUE
    private var lastEpoch = Long.MIN_VALUE
    private var lastSession = Int.MIN_VALUE
    private var previous: SceneFeatures? = null

    fun extract(bitmap: Bitmap, timestampMs: Long, objects: List<DetectedObject>, sceneMode: SceneMode,
                requestEpoch: Long = 0L, cameraSessionId: Int = -1): SceneFeatures? {
        if (bitmap.isRecycled) return null
        return extractSamples(bitmap.width, bitmap.height, timestampMs, objects, sceneMode,
            requestEpoch, cameraSessionId, bitmap::getPixel)
    }

    /** Numerical core permits JVM verification of frequency and bounded sampling. */
    internal fun extractSamples(width: Int, height: Int, timestampMs: Long, objects: List<DetectedObject>,
                                sceneMode: SceneMode, requestEpoch: Long = 0L, cameraSessionId: Int = -1,
                                pixelAt: (Int, Int) -> Int): SceneFeatures? {
        if (requestEpoch != lastEpoch || cameraSessionId != lastSession) {
            // Stream changes invalidate scene history, but must never bypass the global 1 Hz cap.
            previous = null; tilesValid = false
            lastEpoch = requestEpoch; lastSession = cameraSessionId
        }
        if (timestampMs < 0 || (lastSampleMs != Long.MIN_VALUE && timestampMs - lastSampleMs < SAMPLE_INTERVAL_MS)) return null
        // An unsuccessful attempt also consumes the interval: failures cannot make this a hot path.
        lastSampleMs = timestampMs
        val started = System.nanoTime()
        return try {
            if (width <= 0 || height <= 0) return null
            histogram.fill(0)
            tileSums.fill(0f)
            tileCounts.fill(0)
            val step = ceil(sqrt(width.toDouble() * height / MAX_SAMPLES)).toInt().coerceAtLeast(1)
            var count = 0
            var lumaSum = 0.0
            var saturationSum = 0.0
            var warmthSum = 0.0
            var highlightCount = 0
            var shadowCount = 0
            var y = (step / 2).coerceAtMost(height - 1)
            while (y < height && count < MAX_SAMPLES) {
                var x = (step / 2).coerceAtMost(width - 1)
                while (x < width && count < MAX_SAMPLES) {
                    val pixel = pixelAt(x, y)
                    val red = (pixel ushr 16) and 255
                    val green = (pixel ushr 8) and 255
                    val blue = pixel and 255
                    val luma = ((54 * red + 183 * green + 19 * blue) ushr 8).coerceIn(0, 255)
                    val high = max(red, max(green, blue))
                    val low = min(red, min(green, blue))
                    histogram[luma]++
                    val tile = (y * 8 / height).coerceAtMost(7) * 8 + (x * 8 / width).coerceAtMost(7)
                    tileSums[tile] += luma / 255f
                    tileCounts[tile]++
                    lumaSum += luma / 255.0
                    saturationSum += if (high > 0) (high - low).toDouble() / high else 0.0
                    warmthSum += (red - blue) / 255.0
                    if (high >= 250) highlightCount++
                    if (luma <= 5) shadowCount++
                    count++
                    x += step
                }
                y += step
            }
            if (count == 0) return null
            PipelineDiagnostics.gauge("filter_feature_samples", count)
            val raw = SceneFeatures(timestampMs, (lumaSum / count).toFloat(), percentile(count, .1f), percentile(count, .9f),
                (saturationSum / count).toFloat(), (warmthSum / count).toFloat(), highlightCount.toFloat() / count,
                shadowCount.toFloat() / count, 0f, sceneMode = sceneMode).withDetectedSubjects(objects)
            if (!raw.isValid()) return null
            var tileDifference = 0f
            var comparedTiles = 0
            for (tile in tileSums.indices) {
                if (tileCounts[tile] == 0) continue
                val value = tileSums[tile] / tileCounts[tile]
                if (tilesValid) { tileDifference += kotlin.math.abs(value - previousTiles[tile]); comparedTiles++ }
                previousTiles[tile] = value
            }
            val spatiallyQuiet = tilesValid && comparedTiles > 0 && tileDifference / comparedTiles < .07f
            tilesValid = true
            val old = previous
            // This is an image-change proxy, not a physical motion-sensor measurement.
            val stable = spatiallyQuiet && old != null && timestampMs - old.timestampMs <= 2500L &&
                kotlin.math.abs(raw.meanLuma - old.meanLuma) < .14f &&
                kotlin.math.abs(raw.warmth - old.warmth) < .16f &&
                kotlin.math.abs(raw.meanSaturation - old.meanSaturation) < .2f
            // Statistics EMA reduces threshold chatter; current clipping and person presence remain current.
            val result = if (old == null || !stable || old.sceneMode != sceneMode) raw.copy(deviceStable = false)
            else raw.copy(meanLuma = ema(old.meanLuma, raw.meanLuma), p10Luma = ema(old.p10Luma, raw.p10Luma),
                p90Luma = ema(old.p90Luma, raw.p90Luma), meanSaturation = ema(old.meanSaturation, raw.meanSaturation),
                warmth = ema(old.warmth, raw.warmth), deviceStable = true)
            previous = result
            result.takeIf { it.isValid() }
        } catch (_: RuntimeException) {
            FilterDiagnostics.event("filter_recommendation_suppressed", error = "FEATURE_EXTRACTION")
            null
        } catch (_: OutOfMemoryError) {
            FilterDiagnostics.event("filter_recommendation_suppressed", error = "FEATURE_MEMORY")
            null
        } finally {
            FilterDiagnostics.event("filter_feature_extraction_end", durationNs = System.nanoTime() - started)
        }
    }

    private fun percentile(count: Int, percentile: Float): Float {
        val rank = ceil(count * percentile.toDouble()).toInt().coerceAtLeast(1)
        var cumulative = 0
        histogram.forEachIndexed { index, value ->
            cumulative += value
            if (cumulative >= rank) return index / 255f
        }
        return 1f
    }

    private fun ema(old: Float, value: Float) = old * (1f - EMA_ALPHA) + value * EMA_ALPHA

    companion object {
        const val SAMPLE_INTERVAL_MS = 1000L
        const val MAX_SAMPLES = 4096
        const val EMA_ALPHA = .3f
    }
}
