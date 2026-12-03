package com.example.ai_camera.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
import android.os.Trace
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.camera.core.ImageProxy
import androidx.camera.core.ImageAnalysis
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.PoseObservation
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.filter.recommendation.SceneFeatureExtractor
import com.example.ai_camera.filter.recommendation.SceneFeatures
import com.example.ai_camera.filter.recommendation.SceneMode
import com.example.ai_camera.ai.runtime.VisualEncoder
import com.example.ai_camera.tracking.TargetAppearanceRequest
import com.example.ai_camera.tracking.TargetAppearanceFrame
import com.example.ai_camera.tracking.GrayFrame
import com.google.mediapipe.framework.image.BitmapImageBuilder
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/**
 * Sequential, offline object detection. CameraEngine supplies a dedicated single-thread executor.
 * This analyzer owns every ImageProxy it receives, including skipped and failed frames.
 * Frames are delivered on the analyzer thread; status is generation-checked on the main thread.
 */
class CameraFrameAnalyzer(
    context: Context,
    private val onFrame: (DetectionFrame) -> Unit,
    private val onStatus: (String) -> Unit,
    private val requestEpoch: () -> Long = { 0L },
    private val onSceneFeatures: (SceneFeatures, Long, Int) -> Unit = { _, _, _ -> },
    private val appearancePriority: () -> DetectedObject? = { null },
    /** The bitmap is borrowed for this callback only, before MPImage releases it. */
    private val onVisualFrame: (Bitmap, DetectionFrame, SceneFeatures) -> Unit = { _, _, _ -> },
    private val onTargetAppearance: (TargetAppearanceFrame) -> Unit = {},
    private val observedRegionBox: (Long, Long) -> NormalizedBox? = { _, _ -> null },
    private val poseTarget: () -> GuidanceState? = { null },
    private val needsIdentityFeatures: () -> Boolean = { true },
    private val onUnavailable: (String) -> Unit = {},
    /** Optional second delivery for the same source frame. Geometry has already reached tracking. */
    private val onIdentityEvidence: ((DetectionFrame) -> Unit)? = null,
    private val needsMeasuredFrame: () -> Boolean = { false },
    /** Return true when this borrowed, unfiltered sensor frame has joined its own tracker observation. */
    private val onMeasuredFrame: (Bitmap, DetectionFrame, SceneFeatures) -> Boolean = { _, _, _ -> false },
) : ImageAnalysis.Analyzer, AutoCloseable {
    private val applicationContext = context.applicationContext
    private val lock = Any()
    // Briefly serializes version changes with status delivery; never held for inference.
    private val statusLock = Any()
    private val generation = AtomicLong()
    private val retryRequest = AtomicLong()
    private val initializationRetry = InitializationRetry()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var enabled = true
    @Volatile private var frontFacing = false
    @Volatile private var closed = false
    @Volatile private var diagnosticMode = 4
    @Volatile private var sceneMode = SceneMode.SUBJECT
    private val sceneFeatureExtractor = SceneFeatureExtractor()
    private val appearanceEncoder = VisualEncoder(applicationContext)
    private val personPose = SelectedPersonPose(applicationContext)
    private var appearanceUnavailableUntilMs = 0L
    private var lastAppearanceSearchMs = Long.MIN_VALUE
    private var lastRegionVerificationMs = Long.MIN_VALUE
    private var lastObjectEncodingMs = Long.MIN_VALUE
    private var encodingSelection = Long.MIN_VALUE
    private var encodingEpoch = Long.MIN_VALUE
    private var rememberedSubject: DetectedObject? = null
    private var latestSceneFeatures: SceneFeatures? = null
    private var lastVisualSampleMs = -400L
    private var sceneEpoch = Long.MIN_VALUE
    private var sceneSession = -1
    private var detector: YoloObjectDetector? = null
    @Volatile var detectorBackend: String? = null
        private set
    private var lastInferenceMs = -DIAGNOSTIC_INTERVAL_MS
    private var lastError: String? = null
    private var lastErrorGeneration = -1L
    private var lastReadyGeneration = -1L
    // Only the sequential analysis worker touches this conversion scratch space.
    // Keep Bitmap ownership per MPImage; its container recycles the bitmap on close().
    private var rgbaBytes = ByteArray(0)
    private var rgbaBuffer = ByteBuffer.wrap(rgbaBytes)
    private val transform = Matrix()
    private var completedInferences = 0L
    private var totalInferenceMs = 0L
    private var totalAnalysisMs = 0L

    fun setEnabled(value: Boolean) = synchronized(statusLock) {
        if (enabled != value) {
            enabled = value
            generation.incrementAndGet()
            if (value) retryRequest.incrementAndGet()
        }
    }

    fun setFrontFacing(value: Boolean) = synchronized(statusLock) {
        if (frontFacing != value) {
            frontFacing = value
            generation.incrementAndGet()
        }
    }

    fun setSceneMode(value: SceneMode) { sceneMode = value }

    /** 1: close only, 2: pixel conversion, 3/4: full detector. A0 is unbound by CameraEngine. */
    fun setDiagnosticMode(mode: Int) = synchronized(statusLock) {
        require(mode in 0..5)
        if (diagnosticMode != mode) {
            diagnosticMode = mode
            generation.incrementAndGet()
        }
    }

    /** Invalidate in-flight results from the previous selection or camera session. */
    fun reset(): Unit = synchronized(statusLock) {
        generation.incrementAndGet()
        retryRequest.incrementAndGet()
    }

    override fun analyze(image: ImageProxy) = analyze(image, -1)

    /** cameraSessionId belongs to the analyzer binding that delivered this frame. */
    fun analyze(image: ImageProxy, cameraSessionId: Int, inputEpoch: Long? = null,
                inputUptimeMs: Long = SystemClock.uptimeMillis(), inputSelectionId: Long = 0L,
                inputAppearanceRequest: TargetAppearanceRequest? = null, recoverySource: GrayFrame? = null) {
        var frameId = 0L
        var frameGeneration = generation.get()
        PipelineDiagnostics.gauge("analysis_active", 1)
        try {
            val epochAtArrival = inputEpoch ?: requestEpoch()
            if (epochAtArrival != requestEpoch()) return
            frameId = PipelineDiagnostics.beginFrame(image.imageInfo.timestamp)
            PipelineDiagnostics.mark(frameId, "camera_session", cameraSessionId.toString())
            PipelineDiagnostics.count("analysis_callbacks")
            val crop = image.cropRect
            PipelineDiagnostics.updateFrameMetadata(PipelineDiagnostics.FrameMetadata(
                epochAtArrival, image.format, image.width, image.height,
                crop.left, crop.top, crop.right, crop.bottom, image.imageInfo.rotationDegrees, cameraSessionId,
            ))
            synchronized(lock) {
                val mode = diagnosticMode
                if (closed || !enabled || mode == 0) {
                    PipelineDiagnostics.count("analysis_disabled")
                    return
                }
                if (mode == 1) return
                val now = inputUptimeMs
                // Live input is paced at ingress. Diagnostics may submit every camera frame.
                if (mode != 5 && now - lastInferenceMs < DIAGNOSTIC_INTERVAL_MS) {
                    PipelineDiagnostics.count("analysis_throttled")
                    return
                }
                lastInferenceMs = now
                // Capture before potentially slow first initialization: a lens/mode switch
                // during initialization must invalidate this old frame and its mirror setting.
                frameGeneration = generation.get()
                val mirror = frontFacing
                val activeDetector = if (mode >= 3) {
                    detector ?: initialize(frameGeneration, frameId) ?: return
                } else null
                if (closed || !enabled || generation.get() != frameGeneration) return
                PipelineDiagnostics.mark(frameId, "conversion_start")
                Trace.beginSection("AICamera conversion")
                val bitmap = try { uprightBitmap(image, mirror) } finally { Trace.endSection() }
                PipelineDiagnostics.mark(frameId, "conversion_end")
                try {
                    if (mode == 2) {
                        PipelineDiagnostics.mark(frameId, "image_wrap_start")
                        BitmapImageBuilder(bitmap).build().close()
                        PipelineDiagnostics.mark(frameId, "image_wrap_end")
                        PipelineDiagnostics.count("conversion_completed")
                        return
                    }
                    val timestamp = now
                    PipelineDiagnostics.mark(frameId, "image_wrap_start")
                    val mpImage = BitmapImageBuilder(bitmap).build()
                    PipelineDiagnostics.mark(frameId, "image_wrap_end")
                    var inferenceMs = 0L
                    var pose: PoseObservation? = null
                    val deliverGeometryEarly = mode == 5 && onIdentityEvidence != null
                    fun frame(objects: List<DetectedObject>, poseMeasurement: PoseObservation? = null) =
                        DetectionFrame(objects, now, frameId, epochAtArrival, cameraSessionId, image.imageInfo.timestamp,
                            inputSelectionId, poseMeasurement)
                    val objects = try {
                        // The optical-flow worker runs in parallel. Offer these same pixels before YOLO,
                        // then retry the exact sensor timestamp if its LK result hasn't arrived yet.
                        val earlyScene = if (mode == 5 && needsMeasuredFrame()) {
                            sceneFeatureExtractor.extract(bitmap, timestamp, emptyList(), sceneMode, epochAtArrival, cameraSessionId)
                        } else null
                        var measuredFrameDelivered = false
                        fun offerMeasured(scene: SceneFeatures?, objects: List<DetectedObject>, stage: String) {
                            if (scene == null || measuredFrameDelivered || closed || !enabled ||
                                generation.get() != frameGeneration || !needsMeasuredFrame()) return
                            try {
                                measuredFrameDelivered = onMeasuredFrame(bitmap, frame(objects), scene)
                                if (measuredFrameDelivered) PipelineDiagnostics.mark(frameId, stage)
                            } catch (_: RuntimeException) {
                                PipelineDiagnostics.count("filter_feature_callback_failed")
                            } catch (_: OutOfMemoryError) {
                                PipelineDiagnostics.count("filter_feature_callback_memory")
                            }
                        }
                        offerMeasured(earlyScene, emptyList(), "cloud_sample_before_inference")
                        val inferenceStarted = SystemClock.uptimeMillis()
                        PipelineDiagnostics.mark(frameId, "inference_start")
                        Trace.beginSection("AICamera inference")
                        val model = checkNotNull(activeDetector)
                        val detected = try { model.detect(bitmap) }
                            finally { Trace.endSection() }
                        detectorBackend = model.backendName
                        PipelineDiagnostics.mark(frameId, "inference_end")
                        inferenceMs = SystemClock.uptimeMillis() - inferenceStarted
                        detected.let { objects ->
                            if (deliverGeometryEarly && !closed && enabled && generation.get() == frameGeneration) {
                                PipelineDiagnostics.mark(frameId, "detector_dispatch")
                                onFrame(frame(objects))
                            }
                            offerMeasured(earlyScene, objects, "cloud_sample_after_detection")
                            if (!needsIdentityFeatures() || encodingSelection != inputSelectionId || encodingEpoch != epochAtArrival) {
                                rememberedSubject = null
                                lastObjectEncodingMs = Long.MIN_VALUE
                                lastAppearanceSearchMs = Long.MIN_VALUE
                                lastRegionVerificationMs = Long.MIN_VALUE
                                encodingSelection = inputSelectionId
                                encodingEpoch = epochAtArrival
                            }
                            val priority = appearancePriority()
                            if (priority != null) rememberedSubject = priority
                            val selected = priority ?: rememberedSubject
                            // Normal tracking needs only plausible instances of the chosen class. Running
                            // the CNN on unrelated labels wastes the detector budget on slower devices.
                            val eligible = if (mode == 5 && selected != null) {
                                objects.indices.filter { objects[it].label == selected.label }
                                    .sortedByDescending { overlap(objects[it].box, selected.box) }
                            } else objects.indices.sortedByDescending { objects[it].score }
                            val due = lastObjectEncodingMs == Long.MIN_VALUE || now - lastObjectEncodingMs >= 550L
                            if (mode < 4 || !needsIdentityFeatures() || now < appearanceUnavailableUntilMs ||
                                (mode == 5 && (!due || eligible.isEmpty()))) objects else {
                                try {
                                    lastObjectEncodingMs = now
                                    val indices = eligible.take(3).toSet()
                                    objects.mapIndexed { index, obj ->
                                        if (index !in indices) obj else obj.copy(appearance = appearanceEncoder.encode(bitmap,
                                            RectF(obj.box.left, obj.box.top, obj.box.right, obj.box.bottom)),
                                            appearanceModelId = appearanceEncoder.modelId)
                                    }
                                } catch (error: Exception) {
                                    appearanceUnavailableUntilMs = timestamp + 5000L
                                    Log.w(TAG, "Appearance encoding unavailable", error)
                                    objects
                                } catch (error: LinkageError) {
                                    appearanceUnavailableUntilMs = Long.MAX_VALUE
                                    Log.w(TAG, "Appearance runtime unavailable", error)
                                    objects
                                }
                            }
                        }.also { objects ->
                            if (deliverGeometryEarly && !closed && enabled && generation.get() == frameGeneration &&
                                objects.any { it.appearance != null }) {
                                PipelineDiagnostics.mark(frameId, "identity_evidence_dispatch")
                                onIdentityEvidence?.invoke(frame(objects))
                            }
                            if (mode >= 4 && !closed && enabled && generation.get() == frameGeneration &&
                                timestamp >= appearanceUnavailableUntilMs) {
                                encodeSelectedRegion(bitmap, inputAppearanceRequest, timestamp,
                                    image.imageInfo.timestamp, epochAtArrival, cameraSessionId, inputSelectionId, recoverySource)
                            }
                            // MPImage.close recycles this bitmap. Sample before closing its owner,
                            // only in normal guidance modes, with no second image/queue.
                            if (mode >= 4 && !closed && enabled && generation.get() == frameGeneration) {
                                pose = personPose.observe(mpImage, objects, poseTarget(), timestamp)
                                if (deliverGeometryEarly && pose != null) {
                                    // The identity callback already delivered the embeddings. Avoid double confirmation.
                                    onIdentityEvidence?.invoke(frame(emptyList(), pose))
                                }
                                try {
                                    if (sceneEpoch != epochAtArrival || sceneSession != cameraSessionId) {
                                        latestSceneFeatures = null
                                        sceneEpoch = epochAtArrival; sceneSession = cameraSessionId
                                    }
                                    val measured = earlyScene?.withDetectedSubjects(objects)
                                        ?: sceneFeatureExtractor.extract(bitmap, timestamp, objects, sceneMode, epochAtArrival, cameraSessionId)
                                    measured?.let {
                                        latestSceneFeatures = it
                                        onSceneFeatures(it, epochAtArrival, cameraSessionId)
                                        offerMeasured(it, objects, "cloud_sample_after_analysis")
                                    }
                                    val statistics = latestSceneFeatures
                                    if (statistics != null && timestamp - statistics.timestampMs in 0..1500L &&
                                        timestamp - lastVisualSampleMs >= 400L) {
                                        lastVisualSampleMs = timestamp
                                        onVisualFrame(bitmap, frame(objects), statistics.copy(timestampMs = timestamp))
                                    }
                                } catch (_: RuntimeException) {
                                    PipelineDiagnostics.count("filter_feature_callback_failed")
                                } catch (_: OutOfMemoryError) {
                                    PipelineDiagnostics.count("filter_feature_callback_memory")
                                }
                            }
                        }
                    } finally {
                        mpImage.close()
                    }
                    recordTiming(inferenceMs, SystemClock.uptimeMillis() - now)
                    if (!closed && enabled && generation.get() == frameGeneration) {
                        if (lastError != null || lastReadyGeneration != frameGeneration) {
                            lastError = null
                            lastReadyGeneration = frameGeneration
                            postStatus(READY_STATUS, frameGeneration)
                        }
                        if (!deliverGeometryEarly) {
                            PipelineDiagnostics.mark(frameId, "detector_dispatch")
                            onFrame(frame(objects, pose))
                        }
                    } else {
                        PipelineDiagnostics.count("detector_stale")
                    }
                } finally {
                    // MPImage closes its Bitmap container; recycle only if construction failed.
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
        } catch (error: RuntimeException) {
            reportError("AI 识别暂不可用，相机仍可拍照", error, frameGeneration)
        } catch (error: OutOfMemoryError) {
            // Stop allocating analysis bitmaps after memory pressure; photography remains usable.
            val disabledGeneration = synchronized(statusLock) {
                if (!closed && generation.get() == frameGeneration) {
                    enabled = false
                    generation.incrementAndGet()
                } else null
            }
            if (disabledGeneration != null) {
                reportError("设备内存不足，已暂停 AI；仍可拍照，稍后可重新开启 AI", error, disabledGeneration, allowDisabled = true)
            }
        } finally {
            try {
                image.close()
                PipelineDiagnostics.mark(frameId, "analysis_close")
            } finally {
                PipelineDiagnostics.gauge("analysis_active", 0)
            }
        }
    }

    /** Snapshot was taken at frame ingress: a newer optical-flow box must never label an older image. */
    private fun encodeSelectedRegion(bitmap: Bitmap, request: TargetAppearanceRequest?, timestampMs: Long,
                                     sensorTimestampNs: Long, epoch: Long, session: Int, selection: Long,
                                     recoverySource: GrayFrame?) {
        request ?: return
        if (request.origin != com.example.ai_camera.guidance.TargetOrigin.USER_REGION) return
        if (request.referenceTimestampMs > timestampMs) return
        val windows = if (request.searching) {
            if (lastAppearanceSearchMs != Long.MIN_VALUE && timestampMs - lastAppearanceSearchMs < 400L) return
            lastAppearanceSearchMs = timestampMs
            request.searchWindows.take(9)
        } else {
            if (request.hasMemory && lastRegionVerificationMs != Long.MIN_VALUE &&
                timestampMs - lastRegionVerificationMs < 400L) return
            // A pan can move the selected patch between capture and the UI callback.
            val sourceBox = observedRegionBox(sensorTimestampNs, request.flowSeedId) ?: request.target.box.takeIf {
                timestampMs - request.referenceTimestampMs <= if (request.hasMemory) 80L else 300L
            } ?: return
            lastRegionVerificationMs = timestampMs
            listOf(sourceBox)
        }
        try {
            val candidates = windows.map { box ->
                // These are user ROI proposals, not fabricated object-detector predictions.
                DetectedObject(request.target.label, request.target.score, box,
                    appearance = appearanceEncoder.encode(bitmap, RectF(box.left, box.top, box.right, box.bottom)),
                    appearanceModelId = appearanceEncoder.modelId)
            }
            PipelineDiagnostics.count(if (request.searching) "target_memory_search" else "target_memory_observation")
            onTargetAppearance(TargetAppearanceFrame(request.trackId, timestampMs, sensorTimestampNs,
                epoch, session, selection, candidates, request.searching, recoverySource))
        } catch (error: Exception) {
            appearanceUnavailableUntilMs = timestampMs + 5000L
            PipelineDiagnostics.count("target_memory_encoder_unavailable")
            Log.w(TAG, "Selected-region appearance encoding unavailable", error)
        } catch (error: LinkageError) {
            appearanceUnavailableUntilMs = Long.MAX_VALUE
            Log.w(TAG, "Selected-region appearance runtime unavailable", error)
        }
    }

    private fun initialize(frameGeneration: Long, frameId: Long): YoloObjectDetector? {
        val now = SystemClock.uptimeMillis()
        if (!initializationRetry.shouldAttempt(now, retryRequest.get())) {
            PipelineDiagnostics.count("initialization_backoff")
            return null
        }
        initializationRetry.attempted(now)
        PipelineDiagnostics.mark(frameId, "initialization_start")
        return try {
            YoloObjectDetector(applicationContext).also {
                detector = it
                initializationRetry.succeeded()
            }
        } catch (error: Exception) {
            initializationRetry.failed(SystemClock.uptimeMillis())
            reportError("AI 模型加载失败，将稍后重试；仍可正常拍照", error, frameGeneration)
            null
        } catch (error: LinkageError) {
            initializationRetry.failed(SystemClock.uptimeMillis())
            reportError("AI 运行库暂不可用，将稍后重试；仍可正常拍照", error, frameGeneration)
            null
        } finally {
            PipelineDiagnostics.mark(frameId, "initialization_end")
        }
    }

    private fun reportError(message: String, error: Throwable, version: Long, allowDisabled: Boolean = false) {
        Log.w(TAG, message, error)
        if (!closed && generation.get() == version && (lastError != message || lastErrorGeneration != version)) {
            lastError = message
            lastErrorGeneration = version
            postStatus(message, version, allowDisabled, unavailable = true)
        }
    }

    private fun overlap(a: NormalizedBox, b: NormalizedBox): Float {
        val intersection = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f) *
            (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        return intersection / (a.width * a.height + b.width * b.height - intersection).coerceAtLeast(.0001f)
    }

    private fun postStatus(message: String, version: Long, allowDisabled: Boolean = false, unavailable: Boolean = false) {
        mainHandler.post {
            synchronized(statusLock) {
                if (!closed && generation.get() == version && (enabled || allowDisabled)) {
                    onStatus(message)
                    if (unavailable) onUnavailable(message)
                }
            }
        }
    }

    /** Aggregate timings only: no image, label or target coordinates are logged. */
    private fun recordTiming(inferenceMs: Long, analysisMs: Long) {
        completedInferences++
        totalInferenceMs += inferenceMs
        totalAnalysisMs += analysisMs
        if (completedInferences == 1L || completedInferences % 30L == 0L) {
            Log.i(TIMING_TAG, "detector frames=$completedInferences inferenceMs=$inferenceMs " +
                "analysisMs=$analysisMs averageInferenceMs=${totalInferenceMs / completedInferences} " +
                "averageAnalysisMs=${totalAnalysisMs / completedInferences} backend=$detectorBackend")
        }
    }

    /**
     * Crop in sensor coordinates first, then rotate upright and mirror the front camera.
     * Copy rows explicitly: ImageProxy rowStride may contain padding even with RGBA output.
     */
    internal fun uprightBitmap(image: ImageProxy, mirror: Boolean): Bitmap {
        require(image.format == android.graphics.PixelFormat.RGBA_8888) {
            "CameraFrameAnalyzer requires CameraX RGBA_8888 analysis output"
        }
        val crop = image.cropRect
        require(crop.width() > 0 && crop.height() > 0) { "Empty camera crop" }
        val plane = image.planes[0]
        val source = plane.buffer.duplicate()
        // Detached frames usually have contiguous rows and can go directly into the bitmap.
        val rowBytes = crop.width() * 4
        if (plane.pixelStride == 4 && plane.rowStride == rowBytes) {
            source.position(source.position() + crop.top * plane.rowStride + crop.left * 4)
            val cropped = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
            cropped.copyPixelsFromBuffer(source)
            return orientBitmap(cropped, image.imageInfo.rotationDegrees, mirror)
        }
        val byteCount = rowBytes * crop.height()
        if (rgbaBytes.size != byteCount) {
            rgbaBytes = ByteArray(byteCount)
            rgbaBuffer = ByteBuffer.wrap(rgbaBytes)
        }
        val sourceStart = source.position()
        for (row in 0 until crop.height()) {
            val offset = sourceStart + (crop.top + row) * plane.rowStride + crop.left * plane.pixelStride
            val destinationOffset = row * crop.width() * 4
            if (plane.pixelStride == 4) {
                source.position(offset)
                source.get(rgbaBytes, destinationOffset, crop.width() * 4)
            } else {
                for (column in 0 until crop.width()) {
                    source.position(offset + column * plane.pixelStride)
                    source.get(rgbaBytes, destinationOffset + column * 4, 4)
                }
            }
        }
        val cropped = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
        rgbaBuffer.rewind()
        cropped.copyPixelsFromBuffer(rgbaBuffer)
        return orientBitmap(cropped, image.imageInfo.rotationDegrees, mirror)
    }

    private fun orientBitmap(cropped: Bitmap, rotation: Int, mirror: Boolean): Bitmap {
        if (rotation == 0 && !mirror) return cropped
        transform.reset()
        transform.postRotate(rotation.toFloat())
        if (mirror) transform.postScale(-1f, 1f)
        return try {
            Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, transform, true)
        } finally {
            cropped.recycle()
        }
    }

    override fun close() {
        synchronized(statusLock) {
            closed = true
            generation.incrementAndGet()
        }
        synchronized(lock) {
            detector?.close()
            detector = null
            appearanceEncoder.close()
            personPose.close()
            latestSceneFeatures = null
            rgbaBytes = ByteArray(0)
            rgbaBuffer = ByteBuffer.wrap(rgbaBytes)
        }
    }

    companion object {
        const val LIVE_DETECTION_INTERVAL_MS = 80L
        private const val DIAGNOSTIC_INTERVAL_MS = 120L
        private const val TAG = "CameraFrameAnalyzer"
        private const val TIMING_TAG = "AICamera"
        private const val READY_STATUS = "AI 就绪 · 本机识别"
    }
}
