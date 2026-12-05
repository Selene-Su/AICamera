package com.example.ai_camera.camerab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException

/** One frozen upright sRGB reference frame per invocation. The WebView and its ONNX sessions are lazy. */
class CameraBEngine(context: Context, private val legacyLooks: Boolean = false, private val diagnostics: Boolean = false) : AutoCloseable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private data class Job(
        val id: Long, val argb: IntArray, val request: JSONObject,
        val selectLookComposition: ((JSONObject) -> String?)?, val deliver: (JSONObject?) -> Unit
    )
    @Volatile private var active: Job? = null
    @Volatile private var closed = false
    private var serial = 0L
    // Only the main thread owns the WebView, channel and timeout.
    private var view: WebView? = null
    private var channel: WebMessagePort? = null
    private var ready = false
    private var sentId = 0L
    private var timeout: Runnable? = null

    /** Copies the borrowed bitmap before returning. A false return produces no callback. */
    @Synchronized fun submit(bitmap: Bitmap, frameId: Long, timestampMs: Long, trackId: String, label: String,
                             box: NormalizedBox, maxZoom: Float, enableGuidance: Boolean = true,
                             referenceZoom: Float = 1f, sourceShortSide: Int = minOf(bitmap.width, bitmap.height),
                             regionSelection: Boolean = false,
                             selectLookComposition: ((JSONObject) -> String?)? = null,
                             onResult: (JSONObject?) -> Unit): Boolean {
        if (closed || active != null || bitmap.isRecycled || !maxZoom.isFinite() || !referenceZoom.isFinite() ||
            referenceZoom <= 0f || referenceZoom > maxZoom || sourceShortSide <= 0 ||
            trackId.isBlank() || timestampMs < 0 || box.left !in 0f..1f || box.top !in 0f..1f ||
            box.right !in 0f..1f || box.bottom !in 0f..1f || box.width <= 0f || box.height <= 0f) return false
        val width = bitmap.width
        val height = bitmap.height
        val pixels = try {
            IntArray(Math.multiplyExact(width, height)).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Unavailable analysis bitmap", error)
            return false
        } catch (error: OutOfMemoryError) {
            Log.w(TAG, "Insufficient memory for camera snapshot", error)
            return false
        }
        val image = JSONObject().put("width", width).put("height", height).put("orientation", "upright")
            .put("colorSpace", "sRGB").put("zoomRatio", referenceZoom.toDouble()).put("maxZoomRatio", maxZoom.toDouble())
            .put("sourceShortSide", sourceShortSide)
        if (enableGuidance) image.put("continuousZoom", true)
        else image.put("supportedZoomRatios", JSONArray(listOf(1.0, 1.25, 1.5, 2.0, 3.0).filter { it <= maxZoom }))
        // Subtract in Double so a right or bottom edge of exactly 1 remains representable in JSON.
        val bbox = JSONObject().put("x", box.left.toDouble()).put("y", box.top.toDouble())
            .put("width", box.right.toDouble() - box.left).put("height", box.bottom.toDouble() - box.top)
        val subjectLabel = when (label) {
            "person" -> "person"
            "animal", "bird", "cat", "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe" -> "animal"
            else -> "object"
        }
        val subject = JSONObject().put("trackId", trackId).put("label", subjectLabel).put("bbox", bbox)
            .put("scope", if (regionSelection) "part" else "whole")
        val req = JSONObject().put("schemaVersion", "3.0").put("frameId", frameId.toString())
            .put("enableGuidance", enableGuidance).put("timestampMs", timestampMs).put("image", image).put("subject", subject)
        val job = Job(++serial, pixels, req, selectLookComposition, onResult)
        active = job
        main.post {
            if (active === job) {
                clearTimeout()
                timeout = Runnable { if (active === job) failRuntime("analysis timeout") }.also {
                    main.postDelayed(it, TIMEOUT_MS)
                }
                try {
                    if (view == null) openRuntime()
                    dispatch()
                } catch (error: RuntimeException) {
                    failRuntime("WebView unavailable: ${error.message}")
                } catch (error: LinkageError) {
                    failRuntime("WebView provider unavailable: ${error.message}")
                }
            }
        }
        return true
    }

    /** Invalidates the request immediately. Cancelled requests do not publish a result. */
    @Synchronized fun cancel() {
        val old = active ?: return
        active = null
        main.post {
            if (sentId == old.id && ready) {
                try { channel?.postMessage(WebMessage(JSONObject().put("id", old.id).put("cancel", true).toString())) }
                catch (_: IllegalStateException) { /* The renderer may already have been destroyed. */ }
            }
            if (active == null) clearTimeout()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openRuntime() {
        val browser = WebView(app)
        view = browser
        browser.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                localResource(request)

            override fun onPageFinished(view: WebView, url: String) {
                if (this@CameraBEngine.view !== view || url != START || channel != null) return
                try { bindChannel(view) } catch (error: RuntimeException) {
                    failRuntime("WebView message channels unavailable: ${error.message}")
                } catch (error: LinkageError) {
                    failRuntime("Incompatible WebView provider: ${error.message}")
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && this@CameraBEngine.view === view)
                    main.post { if (this@CameraBEngine.view === view) failRuntime(error.description.toString()) }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (this@CameraBEngine.view === view) failRuntime("WebView renderer ended")
                return true
            }
        }
        browser.loadUrl(START)
    }

    private fun bindChannel(view: WebView) {
        val ports = view.createWebMessageChannel()
        channel = ports[0]
        ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (ports[0] !== channel || closed) return
                try {
                    val reply = JSONObject(message.data ?: return)
                    if (reply.optBoolean("ready")) {
                        ready = true
                        dispatch()
                        return
                    }
                    val job = active ?: return
                    if (reply.optLong("id") != job.id) return
                    val framing = reply.optJSONObject("framing")
                    if (framing != null) {
                        val selected = job.selectLookComposition?.invoke(framing)
                        if (active === job) port.postMessage(WebMessage(JSONObject().put("id", job.id)
                            .put("lookCompositionId", selected ?: JSONObject.NULL).toString()))
                        return
                    }
                    val result = reply.optJSONObject("result")
                    if (result == null) Log.w(TAG, "Analysis failed: " + reply.optString("error"))
                    finish(job, result)
                } catch (error: Exception) {
                    failRuntime("bridge failure: ${error.message}")
                }
            }
        })
        view.postWebMessage(WebMessage("connect", arrayOf(ports[1])), ORIGIN)
    }

    private fun dispatch() {
        val job = active ?: return
        if (!ready || closed || sentId == job.id) return
        val payload = JSONObject().put("id", job.id).put("request", job.request)
        if (diagnostics) payload.put("diagnostics", true)
        if (!legacyLooks) {
            payload.put("variants", CameraBTrialBatch.manifest())
            payload.put("selectLookComposition", job.selectLookComposition != null)
        }
        channel?.postMessage(WebMessage(payload.toString()))
        sentId = job.id
    }

    private fun localResource(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        val path = uri.path ?: return missing()
        if (request.method != "GET" || uri.scheme != "https" || uri.host != ORIGIN.host || uri.port != -1 ||
            !path.startsWith("/camera-b/") || path.split('/').any { it == ".." || it == "." }) return missing()
        if (path.startsWith("/camera-b/frames/")) {
            val job = active ?: return missing()
            if (path != "/camera-b/frames/${job.id}") return missing()
            val bytes = ByteArray(job.argb.size * 4)
            var dst = 0
            for (p in job.argb) {
                bytes[dst++] = (p ushr 16).toByte()
                bytes[dst++] = (p ushr 8).toByte()
                bytes[dst++] = p.toByte()
                bytes[dst++] = (p ushr 24).toByte()
            }
            return WebResourceResponse("application/octet-stream", null, 200, "OK",
                mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
        }
        if (path.startsWith("/camera-b/trials/")) {
            val job = active ?: return missing()
            if (legacyLooks || path != "/camera-b/trials/${job.id}") return missing()
            val dimensions = job.request.getJSONObject("image")
            val bytes = try {
                CameraBTrialBatch.render(app.assets, job.argb, dimensions.getInt("width"), dimensions.getInt("height"),
                    uri) { active === job && !closed }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Native look trial unavailable", error)
                null
            } catch (error: OutOfMemoryError) {
                Log.w(TAG, "Native look trial allocation failed", error)
                null
            } ?: return missing()
            return WebResourceResponse("application/octet-stream", null, 200, "OK",
                mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
        }
        val type = when (path.substringAfterLast('.')) {
            "html" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "json" -> "application/json"
            "wasm" -> "application/wasm"
            "onnx", "rgb", "cube" -> "application/octet-stream"
            else -> return missing()
        }
        return try { WebResourceResponse(type, if (type.startsWith("text/")) "UTF-8" else null,
            app.assets.open(path.drop(1))) } catch (_: IOException) { missing() }
    }

    private fun missing() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
        emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun finish(job: Job, result: JSONObject?) {
        synchronized(this) {
            if (active !== job || closed) return
            active = null
        }
        clearTimeout()
        try { job.deliver(result) } catch (error: Exception) {
            Log.e(TAG, "Could not deliver SDK result", error)
        }
    }

    private fun clearTimeout() { timeout?.let(main::removeCallbacks); timeout = null }

    private fun failRuntime(reason: String) {
        Log.w(TAG, reason)
        val affected = active
        disposeBrowser()
        affected?.let { finish(it, null) }
    }

    private fun disposeBrowser() {
        clearTimeout()
        ready = false
        sentId = 0
        val oldPort = channel
        channel = null
        val oldView = view
        view = null
        try { oldPort?.close() } catch (error: RuntimeException) {
            Log.d(TAG, "Renderer message channel already unavailable", error)
        }
        try { oldView?.destroy() } catch (error: RuntimeException) {
            Log.d(TAG, "Renderer already unavailable", error)
        }
    }

    @Synchronized override fun close() {
        closed = true
        active = null
        main.post(::disposeBrowser)
    }

    companion object {
        private const val TAG = "CameraB"
        private const val START = "https://appassets.androidplatform.net/camera-b/bridge.html"
        private val ORIGIN = Uri.parse("https://appassets.androidplatform.net")
        private const val TIMEOUT_MS = 60_000L
    }
}
