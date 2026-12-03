package com.example.ai_camera.camera

import androidx.camera.core.ImageProxy
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import java.util.concurrent.Executor

/** One running task plus one replaceable input; ownership moves to the consumer. */
class LatestImageDispatcher(private val executor: Executor, private val consume: (ImageProxy, Int, Long, Long) -> Unit) : AutoCloseable {
    private data class Input(val image: ImageProxy, val session: Int, val epoch: Long, val selection: Long)
    private var latest: Input? = null
    private var running = false
    private var closed = false

    fun submit(image: ImageProxy, session: Int, epoch: Long, selection: Long) = synchronized(this) {
        if (closed) { image.close(); return@synchronized }
        latest?.let { it.image.close(); PipelineDiagnostics.count("detector_input_replaced") }
        latest = Input(image, session, epoch, selection)
        PipelineDiagnostics.gauge("detector_pending", 1)
        if (!running) {
            running = true
            try { executor.execute { drain() } }
            catch (_: java.util.concurrent.RejectedExecutionException) {
                running = false; latest?.image?.close(); latest = null
                PipelineDiagnostics.gauge("detector_pending", 0)
            }
        }
    }

    private fun drain() {
        while (true) {
            val input = synchronized(this) {
                val value = latest
                latest = null
                PipelineDiagnostics.gauge("detector_pending", 0)
                if (value == null) running = false
                value
            } ?: return
            try { consume(input.image, input.session, input.epoch, input.selection) }
            catch (error: Exception) { input.image.close(); android.util.Log.w("AICamera", "Analysis input failed", error) }
        }
    }

    override fun close() = synchronized(this) {
        closed = true
        latest?.image?.close()
        latest = null
        PipelineDiagnostics.gauge("detector_pending", 0)
    }
}
