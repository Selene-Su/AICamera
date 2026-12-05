package com.example.ai_camera.camera

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.ai_camera.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.min

/** Debug AVD lens. Preview, analysis and capture all see the same emulator camera pose. */
class InteractiveLakeCamera private constructor() : AutoCloseable {
    // Normalized coordinates in the upright 1280 × 960 lake photograph.
    private data class Pose(val x: Float = 830f / 1280f, val y: Float = 480f / 960f, val zoom: Float = 1f) {
        val width get() = START_WIDTH / zoom
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var applied = Pose()
    private var desired = Pose()
    private var busy = false
    private var closed = false
    private var zoomCompletion: ((Boolean) -> Unit)? = null
    @Volatile var zoom = 1f
        private set

    init { move(Pose()) }

    fun pan(dx: Float, dy: Float, aspect: Float) {
        val width = desired.width
        move(desired.copy(x = desired.x + dx * min(1f, aspect * 4f / 3f) * width,
            y = desired.y + dy * min(4f / 3f, 1f / aspect) * width * PHOTO_ASPECT))
    }

    fun setZoom(value: Float, complete: (Boolean) -> Unit) {
        zoomCompletion?.invoke(false)
        zoomCompletion = complete
        move(desired.copy(zoom = value.coerceIn(1f, MAX_ZOOM)))
    }

    fun reset(complete: (Boolean) -> Unit) {
        zoomCompletion?.invoke(false)
        zoomCompletion = complete
        move(Pose())
    }

    private fun move(pose: Pose) {
        // Clamp the full sensor to the lake poster, including when zooming back out.
        val halfWidth = pose.width / 2f
        val halfHeight = halfWidth * (4f / 3f) * PHOTO_ASPECT
        desired = pose.copy(x = pose.x.coerceIn(halfWidth + BORDER, 1f - halfWidth - BORDER),
            y = pose.y.coerceIn(halfHeight + BORDER, 1f - halfHeight - BORDER))
        if (!closed && !busy) sendNext()
    }

    private fun sendNext() {
        if (closed) return
        busy = true
        val requested = desired
        // Feed small, measured scale steps to optical flow when the user adopts a crop.
        val nextZoom = if (requested == Pose()) 1f else requested.zoom.coerceIn(zoom / 1.04f, zoom * 1.04f)
        val pose = requested.copy(zoom = nextZoom)
        worker.execute {
            val success = runCatching {
                val url = URL("http://127.0.0.1:8798/pose?x=${pose.x}&y=${pose.y}&width=${pose.width}")
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 1000
                    connection.readTimeout = 1800
                    connection.responseCode == HttpURLConnection.HTTP_NO_CONTENT
                } finally {
                    connection.disconnect()
                }
            }.getOrDefault(false)
            if (success) zoom = pose.zoom
            main.post {
                if (closed) return@post
                if (success) applied = pose else if (desired == requested) {
                    desired = applied
                    Log.w("AICameraLake", "Virtual camera pose was not applied")
                }
                val finished = desired == applied
                busy = !finished
                if (finished) {
                    val completed = zoomCompletion
                    zoomCompletion = null
                    completed?.invoke(success)
                } else {
                    main.postDelayed(::sendNext, if (success && pose.zoom != desired.zoom) 48L else 0L)
                }
            }
        }
    }

    override fun close() {
        closed = true
        zoomCompletion = null
        worker.shutdown()
    }

    companion object {
        const val MAX_ZOOM = 1.5f
        // At 1× leave room to reach any 1.5× crop centre before applying zoom.
        private const val START_WIDTH = 528f / 1280f
        private const val PHOTO_ASPECT = 1280f / 960f
        private const val BORDER = .005f
        fun create(): InteractiveLakeCamera? = if (BuildConfig.DEBUG &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Log.isLoggable("AICameraLake", Log.DEBUG))
            InteractiveLakeCamera() else null
    }
}
