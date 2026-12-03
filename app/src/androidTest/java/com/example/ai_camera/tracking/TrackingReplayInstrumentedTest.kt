package com.example.ai_camera.tracking

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.impl.TagBundle
import androidx.camera.core.impl.utils.ExifData
import com.example.ai_camera.BuildConfig
import com.example.ai_camera.camerab.CameraBEngine
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

@Suppress("DEPRECATION")
class TrackingReplayInstrumentedTest : InstrumentationTestCase() {
    fun testReplaySequence() {
        val args = (instrumentation as CompatibilityTestRunner).replayArguments
        val input = args.getString("replayManifest") ?: return // Explicit opt-in in the host runner.
        val context = instrumentation.targetContext
        val roots = listOfNotNull(context.filesDir, context.getExternalFilesDir(null)).map { it.canonicalFile }
        val manifest = checkedFile(roots, File(input))
        val output = checkedFile(roots, File(requireNotNull(args.getString("replayOutput"))))
        require(manifest != output) { "Replay output must be distinct from its manifest" }
        val mode = requireNotNull(args.getString("replayMode"))
        require(mode == "step" || mode == "realtime")
        val realtime = mode == "realtime"
        val sequence = ReplaySequence.read(manifest)
        val endpoint = args.getString("cloudReplayBackend")
        val device = args.getString("deviceComposition") == "true"
        require(endpoint == null || !device)
        val composition = if (endpoint != null || device) {
            require(!realtime) { "Use step mode to freeze source time during composition analysis" }
            ReplayCompositionGuidance(endpoint, sequence.id, if (device) CameraBEngine(context) else null)
        } else null
        val prepareStartNs = SystemClock.elapsedRealtimeNanos()
        val cache = if (realtime) ReplayRgbaCache.prepare(context.cacheDir, sequence.frames) else null
        cache.use {
            val preparationMs = if (cache != null) elapsedMs(prepareStartNs, SystemClock.elapsedRealtimeNanos()) else 0.0
            runSequence(sequence, mode, composition, cache, preparationMs, output)
        }
    }

    private fun runSequence(sequence: ReplaySequence, mode: String, composition: ReplayCompositionGuidance?,
                            cache: ReplayRgbaCache?, preparationMs: Double, output: File) {
        val realtime = cache != null
        val context = instrumentation.targetContext
        val wallOrigin = SystemClock.elapsedRealtimeNanos()
        TrackingReplayPipeline(context, sequence, mode, wallOrigin, composition).use { pipeline ->
            val first = sequence.frames.first()
            val setupStartedNs = SystemClock.elapsedRealtimeNanos()
            (cache?.read(first) ?: decodeReplay(first)).use { image ->
                pipeline.feed(first, image, force = true)
                pipeline.awaitIdle()
                ui { pipeline.tapFirst(first, image.getWidth(), image.getHeight()) }
                pipeline.awaitIdle()
            }
            val playbackStartNs = SystemClock.elapsedRealtimeNanos()
            pipeline.beginPlayback(playbackStartNs)
            val setupMs = elapsedMs(setupStartedNs, playbackStartNs)
            ui { pipeline.sample(first, playbackStartNs, first.timestampMs) }
            for (index in 1 until sequence.frames.size) {
                val frame = sequence.frames[index]
                val durationMs = sequence.frameDurationMs(index)
                val targetNs = playbackStartNs + (frame.timestampMs - first.timestampMs) * NS_PER_MS
                val endNs = targetNs + durationMs * NS_PER_MS
                if (composition != null) ui { pipeline.reportOptics(frame) }
                // Skip the disk read for frames whose time slot has already elapsed.
                val prepared = if (realtime && SystemClock.elapsedRealtimeNanos() >= endNs) null
                    else cache?.read(frame) ?: decodeReplay(frame)
                prepared.use { image ->
                    if (realtime) {
                        sleepUntil(targetNs)
                        if (index > 1) ui { pipeline.sample(sequence.frames[index - 1], targetNs, frame.timestampMs) }
                    }
                    val ingressNs = SystemClock.elapsedRealtimeNanos()
                    frame.scheduledAtNs = if (realtime) targetNs else ingressNs
                    if (image == null || (realtime && ingressNs >= endNs)) {
                        frame.scheduleDropped = true
                    } else {
                        pipeline.feed(frame, image)
                    }
                }
                if (!realtime) {
                    pipeline.awaitIdle()
                    if (composition != null) {
                        ui { pipeline.compositionReference(frame) }?.let(composition::request)
                    }
                    val cutoff = SystemClock.elapsedRealtimeNanos()
                    ui { pipeline.sample(frame, cutoff, frame.timestampMs) }
                } else if (index == sequence.frames.lastIndex) {
                    sleepUntil(endNs)
                    ui { pipeline.sample(frame, endNs, frame.timestampMs + durationMs) }
                }
            }
            pipeline.awaitIdle()
            val report = pipeline.report(setupMs).put("sourceSnapshotSha256", BuildConfig.SOURCE_SNAPSHOT_SHA256)
                .put("inputPreparationMs", preparationMs)
                .put("inputCacheBytes", cache?.length ?: 0L)
                .put("appVersion", BuildConfig.VERSION_NAME)
                .put("device", JSONObject().put("model", Build.MODEL).put("api", Build.VERSION.SDK_INT))
            output.parentFile?.mkdirs()
            output.writeText(report.toString(2))
        }
    }

    fun testOpaqueBitmapExposesCameraRgbaChannelOrderAndStride() {
        val colors = intArrayOf(0xff2195d1.toInt(), 0xff278242.toInt(), 0xffde1204.toInt(), 0xff0000ff.toInt())
        val bitmap = Bitmap.createBitmap(colors, 2, 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setHasAlpha(false)
            ReplayImage(bitmap, 1L).use { image ->
                val plane = image.planes.single()
                for (i in colors.indices) {
                    val offset = i / 2 * plane.rowStride + i % 2 * plane.pixelStride
                    val bytes = plane.buffer
                    for ((j, shift) in listOf(16, 8, 0, 24).withIndex()) {
                        assertEquals((colors[i] ushr shift) and 255, bytes[offset + j].toInt() and 255)
                    }
                }
            }
        } finally { bitmap.recycle() }
    }

    fun testRealtimeRgbaCacheMatchesStepPixelsWhenFramesAreSkipped() {
        val root = File(instrumentation.targetContext.cacheDir, "replay-pixels-${SystemClock.elapsedRealtimeNanos()}")
        assertTrue(root.mkdir())
        try {
            val frames = listOf(11 to 7, 5 to 13, 7 to 3).mapIndexed { index, (w, h) ->
                val file = File(root, "$index.jpg")
                val colors = IntArray(w * h) { i -> 0xff000000.toInt() or ((i * 93281 + index * 1771) and 0xffffff) }
                val bitmap = Bitmap.createBitmap(colors, w, h, Bitmap.Config.ARGB_8888)
                try {
                    file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                } finally { bitmap.recycle() }
                ReplayFrame(index, index * 40L, file)
            }
            ReplayRgbaCache.prepare(root, frames).use { cache ->
                for (index in listOf(0, 2, 1)) {
                    val frame = frames[index]
                    cache.read(frame).use { actual ->
                        decodeReplay(frame).use { expected ->
                            assertEquals(expected.width, actual.width)
                            assertEquals(expected.height, actual.height)
                            assertEquals(expected.imageInfo.timestamp, actual.imageInfo.timestamp)
                            val a = actual.planes.single()
                            val e = expected.planes.single()
                            assertEquals(e.rowStride, a.rowStride)
                            assertEquals(e.pixelStride, a.pixelStride)
                            assertEquals(e.buffer, a.buffer)
                        }
                    }
                }
            }
            val missing = ReplayFrame(frames.size, 120L, File(root, "missing.jpg"))
            val failure = runCatching { ReplayRgbaCache.prepare(root, frames + missing).use { } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals(frames.map { it.path }.toSet(), root.listFiles()?.toSet())
        } finally { root.deleteRecursively() }
    }

    private fun sleepUntil(deadlineNs: Long) {
        while (true) {
            val remaining = deadlineNs - SystemClock.elapsedRealtimeNanos()
            if (remaining <= 0) return
            TimeUnit.NANOSECONDS.sleep(remaining)
        }
    }

    private fun <T> ui(action: () -> T): T {
        val task = FutureTask(action)
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}

internal fun decodeReplay(frame: ReplayFrame): ReplayImage {
    val started = SystemClock.elapsedRealtimeNanos()
    val bitmap = checkNotNull(BitmapFactory.decodeFile(frame.path.path)) { "Cannot decode ${frame.path.name}" }
    return try {
        ReplayImage(bitmap, frame.sensorTimestampNs).also {
            frame.decodeMs = elapsedMs(started, SystemClock.elapsedRealtimeNanos())
        }
    } finally {
        bitmap.recycle()
    }
}


private fun checkedFile(roots: List<File>, file: File): File {
    val canonical = file.canonicalFile
    require(roots.any { canonical.path.startsWith(it.path + File.separator) }) { "Replay file outside its allowed directories" }
    return canonical
}

internal class ReplaySequence(
    val id: String,
    val fps: Double,
    val tapX: Float,
    val tapY: Float,
    val frames: List<ReplayFrame>
) {
    fun frameDurationMs(index: Int): Long = frames.getOrNull(index + 1)?.let { it.timestampMs - frames[index].timestampMs }
        ?: (1000.0 / fps).roundToLong().coerceAtLeast(1)

    companion object {
        fun read(file: File): ReplaySequence {
            val manifest = JSONObject(file.readText())
            val id = manifest.getString("sequenceId")
            val fps = manifest.getDouble("fps")
            require(id.isNotBlank() && fps.isFinite() && fps in 1.0..240.0) { "Invalid sequenceId or fps" }
            val tap = manifest.getJSONObject("tap")
            require(tap.getInt("frameIndex") == 0) { "Replay accepts exactly one tap on the first frame" }
            val x = tap.getDouble("x").toFloat()
            val y = tap.getDouble("y").toFloat()
            require(x in 0f..1f && y in 0f..1f) { "Tap coordinates must be normalized" }
            val entries = manifest.getJSONArray("frames")
            require(entries.length() > 0) { "The replay has no input frames" }
            val directory = checkNotNull(file.parentFile)
            var previousMs = -1L
            val frames = List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                val timestampMs = entry.getLong("timestampMs")
                require(timestampMs > previousMs && timestampMs <= Long.MAX_VALUE / NS_PER_MS - 1) {
                    "Frame timestamps must be nonnegative and strictly increasing"
                }
                previousMs = timestampMs
                val value = entry.getString("path")
                val path = File(value).let { if (it.isAbsolute) it else File(directory, value) }
                val zoom = entry.optDouble("zoomRatio", 1.0).toFloat()
                require(zoom in .5f..5f) { "Replay zoom outside the configured range" }
                ReplayFrame(index, timestampMs, checkedFile(listOf(directory), path), zoom)
            }
            return ReplaySequence(id, fps, x, y, frames)
        }
    }
}

internal class ReplayFrame(val index: Int, val timestampMs: Long, val path: File, val zoom: Float = 1f) {
    val sensorTimestampNs: Long get() = (timestampMs + 1) * NS_PER_MS
    var scheduledAtNs = 0L
    var ingressAtNs = 0L
    var decodeMs = 0.0
    var cacheReadMs: Double? = null
    var scheduleDropped = false
    var flowSubmitted = false
    var detectorSubmitted = false
    var detectorStartedAtNs = 0L
    var detectorFinishedAtNs = 0L
    var detections: JSONArray? = null
    var flowResultAtNs = 0L
    var flowReason: String? = null
    lateinit var snapshot: JSONObject

    fun json(wallOrigin: Long) = snapshot.apply {
        fun event(time: Long): Any = if (time == 0L) JSONObject.NULL else elapsedMs(wallOrigin, time)
        put("frameIndex", index)
        put("timestampMs", timestampMs)
        put("scheduledAtMs", event(scheduledAtNs))
        put("ingressAtMs", event(ingressAtNs))
        put("ingressLatenessMs", if (ingressAtNs == 0L) JSONObject.NULL else elapsedMs(scheduledAtNs, ingressAtNs))
        put("decodeMs", decodeMs)
        if (cacheReadMs != null) put("cacheReadMs", cacheReadMs)
        put("scheduleDropped", scheduleDropped)
        put("flowSubmitted", flowSubmitted)
        put("flowResultAtMs", event(flowResultAtNs))
        put("flowReason", flowReason ?: JSONObject.NULL)
        put("detectorSubmitted", detectorSubmitted)
        put("detectorStartedAtMs", event(detectorStartedAtNs))
        put("detectorFinishedAtMs", event(detectorFinishedAtNs))
        put("detectorBoxCount", detections?.length() ?: JSONObject.NULL)
        put("detections", detections ?: JSONObject.NULL)
    }
}

internal const val NS_PER_MS = 1_000_000L
internal fun elapsedMs(start: Long, end: Long) = (end - start) / NS_PER_MS.toDouble()

/** Upright RGB video frames enter the exact same ImageProxy conversion as the camera. */
@SuppressLint("RestrictedApi")
internal class ReplayImage(private val imageWidth: Int, private val imageHeight: Int,
                           private val stride: Int, private val rgba: ByteArray,
                           private val timestampNs: Long) : ImageProxy, AutoCloseable {
    constructor(bitmap: Bitmap, timestampNs: Long) : this(bitmap.width, bitmap.height, strideOf(bitmap),
        ByteArray(Math.multiplyExact(strideOf(bitmap), bitmap.height)), timestampNs) {
        if (nativeRgba(bitmap)) bitmap.copyPixelsToBuffer(ByteBuffer.wrap(rgba)) else copyOpaqueRgba(bitmap)
    }

    companion object {
        private fun nativeRgba(bitmap: Bitmap) = bitmap.config == Bitmap.Config.ARGB_8888 && !bitmap.hasAlpha()
        private fun strideOf(bitmap: Bitmap) = if (nativeRgba(bitmap)) bitmap.rowBytes else Math.multiplyExact(bitmap.width, 4)
    }

    private val crop = Rect(0, 0, imageWidth, imageHeight)
    private val info = object : ImageInfo {
        override fun getTimestamp() = timestampNs
        override fun getRotationDegrees() = 0
        override fun getSensorToBufferTransformMatrix() = Matrix()
        override fun getTagBundle() = TagBundle.emptyBundle()
        override fun populateExifData(builder: ExifData.Builder) = Unit
    }
    private val plane = object : ImageProxy.PlaneProxy {
        override fun getRowStride() = stride
        override fun getPixelStride() = 4
        override fun getBuffer(): ByteBuffer = ByteBuffer.wrap(rgba, 0, stride * imageHeight).slice()
    }

    private fun copyOpaqueRgba(bitmap: Bitmap) {
        val pixels = IntArray(imageWidth)
        for (y in 0 until imageHeight) {
            bitmap.getPixels(pixels, 0, imageWidth, 0, y, imageWidth, 1)
            for (x in pixels.indices) {
                val pixel = pixels[x]
                val offset = (y * imageWidth + x) * 4
                rgba[offset] = (pixel ushr 16).toByte()
                rgba[offset + 1] = (pixel ushr 8).toByte()
                rgba[offset + 2] = pixel.toByte()
                rgba[offset + 3] = 0xff.toByte()
            }
        }
    }

    override fun getWidth() = imageWidth
    override fun getHeight() = imageHeight
    override fun getCropRect() = Rect(crop)
    override fun setCropRect(rect: Rect?) { crop.set(rect ?: Rect(0, 0, imageWidth, imageHeight)) }
    override fun getFormat() = PixelFormat.RGBA_8888
    override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(plane)
    override fun getImageInfo() = info
    @ExperimentalGetImage
    override fun getImage(): android.media.Image? = null
    override fun close() = Unit
}
