package com.example.ai_camera.intelligence

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.example.ai_camera.filter.recommendation.SceneFeatures
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidanceState
import java.util.concurrent.Executors
import kotlin.math.roundToInt

data class PhotographyContext(val target: GuidanceState?, val zoom: Float, val minZoom: Float,
    val maxZoom: Float, val environment: Boolean)
data class PhotographyResult(val bitmap: Bitmap, val assessment: PhotographyAssessment?,
    val timestampMs: Long, val epoch: Long, val session: Int, val selection: Long,
    val context: PhotographyContext)

/** One active image and one replaceable pending image. Heavy models never block detector/LK/camera ingress. */
class PhotographyPipeline(context: Context, ranking: FilterRankingModel,
                          private val slowAssessmentCooldownMs: Long = 0L,
                          private val onResult: (PhotographyResult) -> Unit) : AutoCloseable {
    private data class Input(val bitmap: Bitmap, val objects: List<DetectedObject>, val features: SceneFeatures,
        val timestampMs: Long, val epoch: Long, val session: Int, val selection: Long, val context: PhotographyContext)
    private val engine = LearnedPhotographyEngine(context, ranking)
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var closed = false
    private var running = false
    private var nextAssessmentAt = 0L
    private var pending: Input? = null

    /** Synchronous bounded copy. Caller continues to own and may immediately recycle the source. */
    fun submit(bitmap: Bitmap, objects: List<DetectedObject>, features: SceneFeatures, timestampMs: Long,
               epoch: Long, session: Int, selection: Long, context: PhotographyContext) {
        synchronized(lock) {
            if (closed || (slowAssessmentCooldownMs > 0 && (running || timestampMs < nextAssessmentAt))) return
            val scale = minOf(1f, 512f / maxOf(bitmap.width, bitmap.height))
            val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            val temporary = Bitmap.createScaledBitmap(bitmap, width, height, true)
            val owned = if (temporary === bitmap) bitmap.copy(Bitmap.Config.ARGB_8888, false) else temporary
            pending?.bitmap?.recycle()
            pending = Input(owned, objects, features.copy(timestampMs = timestampMs), timestampMs,
                epoch, session, selection, context)
            if (!running) { running = true; executor.execute { drain() } }
        }
    }

    private fun drain() {
        while (true) {
            val input = synchronized(lock) {
                if (closed) { running = false; return }
                pending.also { pending = null; if (it == null) running = false }
            } ?: return
            val started = SystemClock.uptimeMillis()
            var transferred = false
            try {
                val c = input.context
                val assessment = engine.assess(input.bitmap, input.objects, input.features, c.target, c.zoom,
                    c.minZoom, c.maxZoom, c.environment, input.timestampMs)
                val deliver = synchronized(lock) { !closed }
                if (deliver) {
                    // Receiver performs its own lifecycle/epoch check; never call it under this lock.
                    onResult(PhotographyResult(input.bitmap, assessment, input.timestampMs, input.epoch,
                        input.session, input.selection, input.context))
                    transferred = true
                }
            } catch (error: Exception) {
                android.util.Log.w("PhotographyPipeline", "Frame assessment failed", error)
            } catch (_: OutOfMemoryError) {
                android.util.Log.w("PhotographyPipeline", "Skipping visual assessment under memory pressure")
            } finally {
                if (!transferred && !input.bitmap.isRecycled) input.bitmap.recycle()
                if (slowAssessmentCooldownMs > 0) {
                    val finished = SystemClock.uptimeMillis()
                    // Give tracking time on a busy CPU. A fast assessment only yields its own runtime.
                    val cooldown = (finished - started).coerceIn(0L, slowAssessmentCooldownMs)
                    synchronized(lock) { nextAssessmentAt = finished + cooldown }
                }
            }
        }
    }

    fun clearPending() = synchronized(lock) { pending?.bitmap?.recycle(); pending = null }
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true; pending?.bitmap?.recycle(); pending = null
            executor.execute { engine.close() }
            executor.shutdown()
        }
    }
}
