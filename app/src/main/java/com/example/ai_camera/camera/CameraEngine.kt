package com.example.ai_camera.camera

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.display.DisplayManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.View
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import com.example.ai_camera.R
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics
import com.example.ai_camera.filter.render.Media3PreviewRenderer
import com.example.ai_camera.filter.render.GpuLutRenderer
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.render.ColorMatrixPreviewRenderer
import com.example.ai_camera.filter.render.PreviewFilterRenderer
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/**
 * Main-thread CameraX boundary. Detection owns and closes every analysis ImageProxy.
 * No UI or object-detection rules belong here; public callbacks run on the main thread.
 */
class CameraEngine(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView,
    private val onState: (CameraState) -> Unit,
    private val onError: (String) -> Unit,
    // Colour validation is tied to this exact device build and shader revision.
    private val experimentalMedia3: Boolean = verifiedGpuLut(context),
    private val onRendererStatus: (String, String?) -> Unit = { _, _ -> },
    private val interactiveLake: InteractiveLakeCamera? = null,
) : AutoCloseable {
    private val context = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val photoExecutor = Executors.newSingleThreadExecutor()
    private val motionBuffer = MotionBuffer()
    fun setMotionEnabled(enabled: Boolean) = motionBuffer.enable(enabled)

    private val photoStore = PhotoStore(this.context)
    private val saveSlot = (lifecycleOwner as? ViewModelStoreOwner)?.let {
        ViewModelProvider(it)[PendingPhotoSave::class.java]
    } ?: PendingPhotoSave()
    private val pendingCaptures = AtomicInteger(0)
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var analyzerExecutor: Executor? = null
    private var analyzer: ((ImageProxy, Int) -> Unit)? = null
    @Volatile private var closed = false
    private var starting = false
    private var reservedForSystemVideo = false
    private var frontFacing = false
    private data class LensSettings(
        var zoom: Float = 1f,
        var exposure: Int = 0,
        var flash: PhotoFlash = PhotoFlash.OFF,
        var hdrMode: PhotoHdr = PhotoHdr.AUTO,
        var macro: Boolean = false,
        var photoSize: Size? = null,
    ) {
        fun save() = Bundle().apply {
            putFloat("zoom", zoom)
            putInt("exposure", exposure)
            putString("flash", flash.name)
            putString("hdrMode", hdrMode.name)
            putBoolean("macro", macro)
            putSize("resolution", photoSize)
        }

        fun restore(saved: Bundle?) {
            saved ?: return
            zoom = saved.getFloat("zoom", 1f).takeIf { it.isFinite() && it > 0f } ?: 1f
            exposure = saved.getInt("exposure")
            flash = PhotoFlash.entries.find { it.name == saved.getString("flash") } ?: PhotoFlash.OFF
            hdrMode = PhotoHdr.entries.find { it.name == saved.getString("hdrMode") } ?: PhotoHdr.AUTO
            macro = saved.getBoolean("macro")
            photoSize = saved.getSize("resolution")?.takeIf { it.width > 0 && it.height > 0 }
        }
    }
    private val rearSettings = LensSettings()
    private val frontSettings = LensSettings()
    private val settings get() = if (frontFacing) frontSettings else rearSettings
    private var mirrorSelfie = false
    private var watermark = false
    private var photoLook = PhotoLook()
    private var photoFormat = PhotoFormat.JPEG
    private var aeLockSupported = false
    private var hdrRequested = false
    private var hdrRevision = 0L
    @Volatile private var activeHdrMeter = 0L
    private var aeLockRequested = false
    private var macroRequested = false
    private var manualFocusRequest = 0L
    private var flashRequest = 0L
    private var requestOptionsId = 0L
    private var boundViewport: ViewPort? = null
    private var rebindPending = false
    private val displayManager = this.context.getSystemService(DisplayManager::class.java)
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) {
            if (id == previewView.display?.displayId) checkViewport()
        }
    }
    private val layoutChanged = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> checkViewport() }
    private fun viewportChanged() = previewView.viewPort?.let {
        it.aspectRatio != boundViewport?.aspectRatio || it.rotation != boundViewport?.rotation
    } == true
    private var restoringZoom = false
    val hasCurrentViewport get() = !restoringZoom && boundViewport != null && previewView.viewPort != null && !viewportChanged()
    private fun checkViewport() {
        if (!closed && provider != null && viewportChanged()) {
            previewView.removeCallbacks(rebindViewport)
            previewView.post(rebindViewport)
        }
    }
    private val rebindViewport = Runnable { if (!closed && viewportChanged()) bind() }
    private var analysisEnabled = true
    private val photoOnlyLenses = mutableSetOf<Boolean>()
    @Volatile private var generation = 0
    private var firstFrameGeneration = -1
    private val streamObserver = Observer<PreviewView.StreamState> { updateCameraReadiness() }
    @Volatile private var analysisSessionId = 0
    @Volatile private var sensorArray: android.graphics.Rect? = null
    @Volatile private var usesRatioControl = false
    private val frameZoomHistory = LinkedHashMap<Long, Float>()
    @Volatile private var digitalScale = 1f
    @Volatile private var framingScale = 1f
    private fun applyPreviewCrop() {
        val scale = digitalScale * framingScale
        previewView.scaleX = scale
        previewView.scaleY = scale
    }
    private var nativeZoomLimit = 1f
    private val frameCrops = LinkedHashMap<Long, Float>()
    private fun zoomLimit(native: Float) = if (!frontFacing && interactiveLake == null) maxOf(native, 50f) else native

    fun frameZoom(timestamp: Long, reported: CameraState): Float = synchronized(frameZoomHistory) {
        val hardware = frameZoomHistory[timestamp] ?: (reported.zoomRatio / digitalScale)
        (hardware * (frameCrops[timestamp] ?: digitalScale)).coerceIn(reported.minZoom, reported.maxZoom)
    }

    private fun metadataCallback(version: Int) = object : CameraCaptureSession.CaptureCallback() {
        private val lakeLens = interactiveLake.takeUnless { frontFacing }
        private var lastPhysical: String? = null
        private var firstFrame = true
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (version != generation || closed) return
            if (firstFrame) {
                firstFrame = false
                mainExecutor.execute {
                    if (version == generation && !closed) {
                        firstFrameGeneration = version
                        updateCameraReadiness()
                    }
                }
            }
            val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
            val ratio = if (Build.VERSION.SDK_INT >= 30 && usesRatioControl)
                result.get(CaptureResult.CONTROL_ZOOM_RATIO) else null
            val requestedRatio = if (Build.VERSION.SDK_INT >= 30 && usesRatioControl)
                request.get(CaptureRequest.CONTROL_ZOOM_RATIO) else null
            val sensor = sensorArray
            fun cropZoom(crop: android.graphics.Rect?): Float? = if (
                crop != null && crop.width() > 0 && crop.height() > 0 && sensor != null)
                minOf(sensor.width().toFloat() / crop.width(), sensor.height().toFloat() / crop.height()) else null
            val applied = lakeLens?.zoom ?: sensorFrameZoom(ratio, requestedRatio, cropZoom(request.get(CaptureRequest.SCALER_CROP_REGION)),
                cropZoom(result.get(CaptureResult.SCALER_CROP_REGION)))
            if (timestamp != null && applied != null) synchronized(frameZoomHistory) {
                if (frameZoomHistory.size >= 32) frameZoomHistory.remove(frameZoomHistory.keys.first())
                frameZoomHistory[timestamp] = applied
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val lens = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: return
                if (lens != lastPhysical) {
                    lastPhysical = lens
                    mainExecutor.execute {
                        if (!closed && version == generation) publish(state.copy(activePhysicalCamera = lens))
                    }
                }
            }
        }
    }
    private var zoomRequestId = 0L
    private var analysisSuspended = false
    private var previewRecipe = FilterCatalog.recipe(FilterPresetId.NATURAL)
    private var previewRenderer: PreviewFilterRenderer = ColorMatrixPreviewRenderer(previewView)
    private var enhancedRenderer: Media3PreviewRenderer? = null
    private var enhancedFailed = false
    private var rendererError: String? = null
    private var fallbackRebindPending = false
    private var previewSuspended = false
    private val cameraLifecycle = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            // CameraX drops transient controls on lifecycle close. Restore lens preferences on OPEN.
            manualFocusRequest++
            requestOptionsId++
            flashRequest++
            hdrRequested = false
            activeHdrMeter = 0L
            macroRequested = false
            aeLockRequested = false
            if (!closed) publish(state.copy(ready = false, focusLocked = false))
        }
    }
    var state: CameraState = CameraState()
        private set

    init {
        saveSlot.onChange = { publish(state) }
        state = state.copy(canRetrySave = saveSlot.canRetry, capturing = saveSlot.busy)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewView.addOnLayoutChangeListener(layoutChanged)
        previewView.previewStreamState.observe(lifecycleOwner, streamObserver)
        displayManager?.registerDisplayListener(displayListener, null)
        lifecycleOwner.lifecycle.addObserver(cameraLifecycle)
    }

    fun setAnalyzer(executor: Executor, analyzer: (ImageProxy, Int) -> Unit) {
        analyzerExecutor = executor
        this.analyzer = analyzer
        attachAnalyzer()
    }

    fun saveControls(out: Bundle) {
        out.putBundle("photo_camera_controls", Bundle().apply {
            putBoolean("front", frontFacing)
            putBundle("backLens", rearSettings.save())
            putBundle("frontLens", frontSettings.save())
            putBoolean("mirror", mirrorSelfie)
            putBoolean("watermark", watermark)
            putString("format", photoFormat.name)
            putBoolean("classic", photoLook.classic)
            putInt("beauty", photoLook.beauty)
        })
    }

    /** Restore a recreated activity before start; binding resolves capabilities again. */
    fun restoreControls(saved: Bundle) {
        if (starting || provider != null || closed) return
        val values = saved.getBundle("photo_camera_controls") ?: return
        frontFacing = values.getBoolean("front")
        rearSettings.restore(values.getBundle("backLens"))
        frontSettings.restore(values.getBundle("frontLens"))
        mirrorSelfie = values.getBoolean("mirror", mirrorSelfie)
        watermark = values.getBoolean("watermark", watermark)
        photoFormat = PhotoFormat.entries.find { it.name == values.getString("format") } ?: PhotoFormat.JPEG
        photoLook = PhotoLook(values.getBoolean("classic"), values.getInt("beauty").coerceIn(0, 100))
    }

    private fun attachAnalyzer() {
        val analysis = imageAnalysis ?: return
        val executor = analyzerExecutor ?: return
        val target = analyzer ?: return
        if (analysisSuspended || closed) return
        val version = generation
        val sessionId = ++analysisSessionId
        var meterId = 0L
        var meter = AutoHdrMeter()
        analysis.setAnalyzer(executor) { image ->
            if (closed || version != generation || sessionId != analysisSessionId) {
                image.close()
            } else {
                val scale = digitalScale
                val visibleScale = scale * framingScale
                if (visibleScale > 1f) image.setCropRect(DigitalZoom.crop(image.cropRect, visibleScale))
                synchronized(frameZoomHistory) {
                    if (frameCrops.size >= 64) frameCrops.remove(frameCrops.keys.first())
                    frameCrops[image.imageInfo.timestamp] = scale
                }
                val id = activeHdrMeter
                if (id != 0L) {
                    if (id != meterId) {
                        meter = AutoHdrMeter()
                        meterId = id
                    }
                    val crop = image.cropRect
                    val plane = image.planes[0]
                    val desired = meter.read(SystemClock.elapsedRealtime(), plane.buffer, plane.rowStride, plane.pixelStride,
                        crop.left, crop.top, crop.width(), crop.height())
                    if (desired != null) mainExecutor.execute {
                        if (activeHdrMeter == id && isCurrentSession(sessionId) && state.ready && !state.capturing &&
                            desired != hdrRequested) {
                            hdrRequested = desired
                            applyRequestOptions()
                        }
                    }
                }
                if (motionBuffer.enabled) {
                    try { motionBuffer.offer(image, frontFacing && mirrorSelfie, sessionId) }
                    catch (error: RuntimeException) { android.util.Log.w("AICamera", "Motion frame unavailable", error) }
                }
                target(image, sessionId)
            }
        }
    }

    /** Session identity is captured by the bound analyzer, not inferred on completion. */
    fun isCurrentSession(sessionId: Int): Boolean = !closed && !analysisSuspended &&
        imageAnalysis != null && sessionId == analysisSessionId

    fun suspendAnalysis() {
        motionBuffer.reset()
        analysisSuspended = true
        analysisSessionId++
        imageAnalysis?.clearAnalyzer()
    }

    fun resumeAnalysis() {
        if (!analysisSuspended) return
        analysisSuspended = false
        attachAnalyzer()
    }

    /** A0 deliberately omits the analysis use case, so CameraX may negotiate a different stream. */
    fun setAnalysisEnabled(enabled: Boolean) {
        if (analysisEnabled == enabled || closed) return
        analysisEnabled = enabled
        if (provider != null) bind()
    }

    /** Snapshot bound use cases on the main thread; unavailable values are left explicit. */
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    fun diagnosticSession(mode: Int): JSONObject {
        val result = JSONObject()
            .put("mode", "A$mode")
            .put("previewSize", preview?.resolutionInfo?.resolution?.toString() ?: "待测或不可用")
            .put("analysisSize", if (imageAnalysis == null) "未绑定" else imageAnalysis?.resolutionInfo?.resolution?.toString() ?: "待测或不可用")
            .put("captureSize", imageCapture?.resolutionInfo?.resolution?.toString() ?: "待测或不可用")
            .put("mirrored", frontFacing)
            .put("zoomRange", "${state.minZoom}–${state.maxZoom}")
            .put("zoomRatio", state.zoomRatio)
            .put("previewImplementation", previewView.implementationMode.toString())
        camera?.let {
            try { result.put("cameraId", Camera2CameraInfo.from(it.cameraInfo).cameraId) }
            catch (_: Exception) { /* Explicitly marked unavailable by DeviceProfile. */ }
        }
        return result
    }

    fun start() {
        if (closed || reservedForSystemVideo || starting || camera != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError("需要相机权限才能打开取景器")
            return
        }
        starting = true
        val future = try {
            ProcessCameraProvider.getInstance(context)
        } catch (error: Exception) {
            starting = false
            fail("相机初始化失败", error)
            return
        }
        future.addListener({
            starting = false
            if (closed) return@addListener
            try {
                provider = future.get()
                // A viewport needs the actual visible area; post also waits for attachment.
                previewView.post { if (!closed && camera == null) bind() }
            } catch (error: Exception) {
                fail("相机初始化失败", error)
            }
        }, mainExecutor)
    }

    /** Unbinding requests a close. The external application must wait for the old device to report CLOSED. */
    fun releaseForSystemVideo(): androidx.lifecycle.LiveData<androidx.camera.core.CameraState>? {
        if (closed || reservedForSystemVideo || !state.ready || state.capturing) return null
        val oldState = camera?.cameraInfo?.cameraState ?: return null
        reservedForSystemVideo = true
        generation++
        analysisSessionId++
        previewView.removeCallbacks(rebindViewport)
        releaseUseCases()
        publish(state.copy(ready = false, focusLocked = false))
        return oldState
    }

    fun resumeAfterSystemVideo() {
        if (closed || !reservedForSystemVideo) return
        reservedForSystemVideo = false
        bind()
    }

    fun switchLens() {
        if (closed || state.capturing) return
        val cameraProvider = provider ?: return
        val next = if (frontFacing) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        try {
            if (!cameraProvider.hasCamera(next)) {
                onError("这台设备没有可切换的镜头")
                return
            }
            frontFacing = !frontFacing
            bind()
        } catch (error: Exception) {
            fail("镜头切换失败", error)
        }
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun bind() {
        if (closed || reservedForSystemVideo) return
        val cameraProvider = provider ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError("相机权限已关闭，请重新授权")
            return
        }
        // Layout or analysis-mode changes may arrive while the JPEG is still in flight.
        if (pendingCaptures.get() > 0) {
            rebindPending = true
            return
        }
        // The measured finder defines one sensor crop for the JPEG, preview and analysis.
        val viewport = previewView.viewPort ?: return
        if (boundViewport != null && boundViewport?.aspectRatio != viewport.aspectRatio) photoOnlyLenses.remove(frontFacing)
        rebindPending = false
        val version = ++generation
        analysisSessionId++
        releaseUseCases()
        digitalScale = 1f
        framingScale = 1f
        restoringZoom = false
        applyPreviewCrop()
        boundViewport = viewport
        hdrRequested = false
        activeHdrMeter = 0L
        aeLockRequested = false
        macroRequested = false
        publish(CameraState(isFrontFacing = frontFacing, mirrorSelfie = mirrorSelfie, watermarkEnabled = watermark,
            photoFormat = photoFormat))
        if (!preparePreviewRenderer()) return
        try {
            var selector = if (frontFacing) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            if (!cameraProvider.hasCamera(selector)) {
                frontFacing = !frontFacing
                selector = if (frontFacing) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            }
            val rotation = viewport.rotation
            val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val previewBuilder = Preview.Builder()
            Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(metadataCallback(version))
            preview = previewBuilder
                .setTargetRotation(rotation)
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                .build().apply { setSurfaceProvider(previewView.surfaceProvider) }
            imageCapture = ImageCapture.Builder()
                .setTargetRotation(rotation)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspect)
                    .setResolutionStrategy(ResolutionStrategy(settings.photoSize ?: Size(4000, 3000),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                .build()
            imageAnalysis = if (analysisEnabled && frontFacing !in photoOnlyLenses) ImageAnalysis.Builder()
                .setTargetRotation(rotation)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspect)
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 960),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                .build() else null
            val groupBuilder = UseCaseGroup.Builder()
                .setViewPort(viewport)
                .addUseCase(checkNotNull(preview))
                .addUseCase(checkNotNull(imageCapture))
            imageAnalysis?.let { groupBuilder.addUseCase(it) }
            enhancedRenderer?.let { groupBuilder.addEffect(it.cameraEffect) }
            val group = groupBuilder.build()
            val active = try {
                cameraProvider.bindToLifecycle(lifecycleOwner, selector, group)
            } catch (error: IllegalArgumentException) {
                // LEGACY/LIMITED cameras may have no stream combination for analysis + preview + JPEG.
                // First allow a failed optional GPU effect to return to the compatible renderer.
                if (imageAnalysis == null || enhancedRenderer != null) throw error
                photoOnlyLenses.add(frontFacing)
                bind()
                return
            }
            camera = active
            val info = active.cameraInfo
            val exposure = info.exposureState
            val zoom = info.zoomState.value
            val interop = Camera2CameraInfo.from(info)
            sensorArray = interop.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            usesRatioControl = Build.VERSION.SDK_INT >= 30 &&
                interop.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null
            val sceneModes = interop.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
            val controlModes = interop.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_MODES)
            aeLockSupported = interop.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
            val afModes = interop.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            nativeZoomLimit = zoom?.maxZoomRatio ?: 1f
            val photoInfo = imageCapture?.resolutionInfo
            val photoSize = photoInfo?.resolution
            if (photoInfo != null) {
                val sizes = listOfNotNull(photoSize, preview?.resolutionInfo?.resolution, imageAnalysis?.resolutionInfo?.resolution)
                val streamAspects = sizes.map { it.width.toFloat() / it.height }
                val sensorAspect = sensorArray?.let { it.width().toFloat() / it.height() } ?: streamAspects.first()
                framingScale = photoFramingScale(sensorAspect, streamAspects, photoInfo.rotationDegrees,
                    previewView.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE,
                    viewport.aspectRatio.toFloat())
                applyPreviewCrop()
            }
            attachAnalyzer()
            val streamMap = interop.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = photoSizeOptions(streamMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty(), photoSize)
            val hdrSupported = sceneModes?.contains(CaptureRequest.CONTROL_SCENE_MODE_HDR) == true &&
                controlModes?.contains(CaptureRequest.CONTROL_MODE_USE_SCENE_MODE) == true
            val hdrAutoSupported = hdrSupported && imageAnalysis != null && analyzer != null
            val hdrMode = when {
                !hdrSupported || settings.hdrMode == PhotoHdr.AUTO && !hdrAutoSupported -> PhotoHdr.OFF
                else -> settings.hdrMode
            }
            val otherLens = if (frontFacing) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            publish(CameraState(
                ready = false,
                minZoom = zoom?.minZoomRatio ?: 1f,
                maxZoom = zoomLimit(nativeZoomLimit),
                zoomRatio = zoom?.zoomRatio ?: 1f,
                exposureMin = if (exposure.isExposureCompensationSupported) exposure.exposureCompensationRange.lower else 0,
                exposureMax = if (exposure.isExposureCompensationSupported) exposure.exposureCompensationRange.upper else 0,
                exposureIndex = exposure.exposureCompensationIndex,
                exposureStepEv = exposure.exposureCompensationStep.toFloat(),
                lowLightSupported = info.isLowLightBoostSupported,
                isFrontFacing = frontFacing,
                flashSupported = info.hasFlashUnit(),
                lensSwitchSupported = cameraProvider.hasCamera(otherLens),
                hdrSupported = hdrSupported,
                hdrMode = hdrMode,
                hdrAutoSupported = hdrAutoSupported,
                mirrorSelfie = mirrorSelfie,
                photoSizes = sizes,
                photoSize = photoSize,
                captureViewportShortSide = photoInfo?.cropRect?.let { (minOf(it.width(), it.height()) / framingScale).toInt() }
                    ?.takeIf { it > 0 },
                photoFormat = photoFormat,
                macroSupported = !frontFacing && afModes?.contains(CaptureRequest.CONTROL_AF_MODE_MACRO) == true,
                watermarkEnabled = watermark,
                analysisAvailable = frontFacing !in photoOnlyLenses,
            ))
            if (settings.photoSize != null && settings.photoSize != photoSize && photoSize != null) {
                onError("此镜头的当前拍摄组合已使用 ${photoSize.width} × ${photoSize.height}")
                settings.photoSize = photoSize
            }
            info.zoomState.observe(lifecycleOwner) { value ->
                if (!closed && version == generation && value != null) publish(state.copy(
                    minZoom = value.minZoomRatio, maxZoom = zoomLimit(value.maxZoomRatio), zoomRatio = value.zoomRatio * digitalScale))
            }
            info.cameraState.observe(lifecycleOwner) { value ->
                if (closed || version != generation || value == null) return@observe
                updateCameraReadiness()
                if (value.error != null) {
                    onError("相机暂不可用（错误 ${value.error?.code}），请检查是否被其他应用占用")
                }
            }
            applyPreviewFilter(previewRecipe)
        } catch (error: Exception) {
            if (enhancedRenderer != null && !enhancedFailed) {
                fallbackEnhancedPreview(error)
            } else {
                releaseUseCases()
                publish(state.copy(ready = false))
                fail("相机打开失败", error)
            }
        }
    }

    private fun updateCameraReadiness() {
        val info = camera?.cameraInfo ?: return
        val device = info.cameraState.value ?: return
        // OPEN may precede the first new preview by several frames when the aspect changes.
        val ready = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            device.type == androidx.camera.core.CameraState.Type.OPEN && device.error == null &&
            firstFrameGeneration == generation && previewView.previewStreamState.value == PreviewView.StreamState.STREAMING
        if (ready == state.ready || closed) return
        val desired = settings
        restoringZoom = ready && desired.zoom != (info.zoomState.value?.zoomRatio ?: 1f)
        publish(state.copy(ready = ready, focusLocked = false))
        if (!ready) return
        if (restoringZoom) setZoom(desired.zoom)
        if (desired.exposure != info.exposureState.exposureCompensationIndex) setExposureIndex(desired.exposure)
        if (state.flashSupported && desired.flash != PhotoFlash.OFF) setFlashMode(desired.flash)
        hdrRequested = state.hdrMode == PhotoHdr.ON
        activeHdrMeter = if (state.hdrMode == PhotoHdr.AUTO) ++hdrRevision else 0L
        macroRequested = state.macroSupported && desired.macro
        aeLockRequested = false
        applyRequestOptions()
    }

    private fun preparePreviewRenderer(): Boolean {
        if (!experimentalMedia3 || enhancedFailed || closed) {
            onRendererStatus("color_matrix", rendererError)
            return true
        }
        try {
            previewRenderer.close()
            val enhanced = Media3PreviewRenderer(context, previewView) { fallbackEnhancedPreview(it) }
            enhancedRenderer = enhanced
            previewRenderer = enhanced
            onRendererStatus("gpu_lut_srgb", null)
            return true
        } catch (error: Exception) { fallbackEnhancedPreview(error) }
        catch (error: LinkageError) { fallbackEnhancedPreview(error) }
        return false
    }

    private fun fallbackEnhancedPreview(error: Throwable) {
        if (closed || enhancedFailed) return
        enhancedFailed = true
        rendererError = error.javaClass.simpleName
        FilterDiagnostics.event("filter_media3_error", previewRecipe, renderer = "gpu_lut_srgb",
            error = error.javaClass.simpleName)
        FilterDiagnostics.event("filter_preview_fallback", previewRecipe, renderer = "color_matrix", fallback = true,
            error = error.javaClass.simpleName)
        onRendererStatus("color_matrix", error.javaClass.simpleName)
        // Leave the failing call stack before unbinding a possibly broken GL surface.
        previewView.post {
            if (!closed) {
                fallbackRebindPending = true
                applyPendingPreviewFallback()
            }
        }
    }

    private fun applyPendingPreviewFallback() {
        // A PREVIEW error must not cancel an ImageCapture whose original is still in flight.
        if (closed || !fallbackRebindPending || pendingCaptures.get() != 0) return
        fallbackRebindPending = false
        releaseUseCases()
        previewRenderer.close()
        previewRenderer = ColorMatrixPreviewRenderer(previewView)
        onError(context.getString(R.string.filter_preview_fallback))
        bind()
    }

    fun resetLakeView() {
        interactiveLake?.reset { success ->
            if (success && !closed) {
                rearSettings.zoom = 1f
                publish(state)
            }
        }
    }

    fun setZoom(ratio: Float, guided: Boolean = false, completed: (Boolean) -> Unit = {}) {
        val active = camera
        if (active == null || !ratio.isFinite()) { completed(false); return }
        val version = generation
        val request = ++zoomRequestId
        val target = ratio.coerceIn(state.minZoom, state.maxZoom)
        fun finish(success: Boolean) {
            // CameraX briefly starts a rebound stream at its default zoom. The last
            // zoom request wins, including if another input supersedes restoration.
            if (restoringZoom) {
                restoringZoom = false
                publish(state)
            }
            completed(success)
        }
        if (interactiveLake != null && !frontFacing) {
            interactiveLake.setZoom(target) { success ->
                if (!closed && version == generation && request == zoomRequestId) {
                    if (success) {
                        settings.zoom = target
                        publish(state)
                    }
                    finish(success)
                }
            }
            return
        }
        fun send(value: Float, final: Boolean) {
            val sensor = minOf(value, nativeZoomLimit)
            val crop = value / sensor
            if (crop != digitalScale) {
                digitalScale = crop
                applyPreviewCrop()
                val applied = active.cameraInfo.zoomState.value?.zoomRatio ?: sensor
                publish(state.copy(zoomRatio = applied * crop))
            }
            val future = try { active.cameraControl.setZoomRatio(sensor) } catch (error: Exception) {
                if (final) { fail("变焦调整失败", error); finish(false) }
                return
            }
            if (final) future.addListener({
                if (closed || version != generation || request != zoomRequestId) return@addListener
                try {
                    future.get()
                    settings.zoom = target
                    finish(true)
                } catch (error: Exception) {
                    if (error.cause !is CameraControl.OperationCanceledException) fail("变焦调整失败", error)
                    finish(false)
                }
            }, mainExecutor)
        }
        if (!guided) { send(target, true); return }
        // Drive the crop on display frames. Only the last command needs acknowledgement.
        val start = state.zoomRatio
        val logScale = kotlin.math.ln(target / start)
        val startNs = System.nanoTime()
        val durationNs = (240L + (180 * kotlin.math.abs(logScale)).toLong()).coerceAtMost(700L) * 1_000_000L
        val animate = object : Runnable {
            override fun run() {
                if (closed || version != generation || request != zoomRequestId) return
                val t = ((System.nanoTime() - startNs).toFloat() / durationNs).coerceIn(0f, 1f)
                if (t >= 1f) { send(target, true); return }
                val eased = t * t * (3f - 2f * t)
                send(start * kotlin.math.exp(logScale * eased), false)
                previewView.postOnAnimation(this)
            }
        }
        previewView.postOnAnimation(animate)
    }

    fun setExposureIndex(index: Int) {
        val active = camera ?: return
        if (state.exposureMin == state.exposureMax) return
        val requested = index.coerceIn(state.exposureMin, state.exposureMax)
        perform(active.cameraControl.setExposureCompensationIndex(requested), "曝光调整失败") {
            settings.exposure = requested
            publish(state.copy(exposureIndex = requested))
        }
    }

    fun setFlashMode(mode: PhotoFlash) {
        val active = camera ?: return
        val capture = imageCapture ?: return
        if (!state.flashSupported || state.capturing) return
        val request = ++flashRequest
        perform(active.cameraControl.enableTorch(mode == PhotoFlash.TORCH), "闪光灯切换失败") {
            if (request == flashRequest) {
                capture.flashMode = when (mode) {
                    PhotoFlash.ON -> ImageCapture.FLASH_MODE_ON
                    PhotoFlash.AUTO -> ImageCapture.FLASH_MODE_AUTO
                    else -> ImageCapture.FLASH_MODE_OFF
                }
                settings.flash = mode
                publish(state.copy(flashMode = mode))
            }
        }
    }

    fun setPhotoSize(size: Size) {
        if (state.capturing || !state.ready || size !in state.photoSizes || size == state.photoSize) return
        settings.photoSize = size
        photoOnlyLenses.remove(frontFacing)
        bind()
    }

    fun setWatermark(enabled: Boolean) {
        watermark = enabled
        publish(state.copy(watermarkEnabled = enabled))
    }

    fun setPhotoLook(look: PhotoLook) {
        photoLook = look
    }

    fun setPhotoFormat(format: PhotoFormat) {
        photoFormat = format
        publish(state.copy(photoFormat = format))
    }

    fun setMirrorSelfie(enabled: Boolean) {
        mirrorSelfie = enabled
        publish(state.copy(mirrorSelfie = enabled))
    }

    fun setHdrMode(mode: PhotoHdr) {
        if (!state.ready || !state.hdrSupported || state.capturing || (mode == PhotoHdr.AUTO && !state.hdrAutoSupported)) return
        settings.hdrMode = mode
        hdrRequested = mode == PhotoHdr.ON
        activeHdrMeter = if (mode == PhotoHdr.AUTO) ++hdrRevision else 0L
        publish(state.copy(hdrMode = mode))
        applyRequestOptions()
    }

    fun setMacro(enabled: Boolean) {
        if (!state.macroSupported || state.capturing) return
        unlockFocus()
        macroRequested = enabled
        applyRequestOptions()
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun applyRequestOptions() {
        val active = camera ?: return
        val request = ++requestOptionsId
        val version = generation
        val hdr = hdrRequested
        val macro = macroRequested
        val locked = aeLockRequested
        val options = CaptureRequestOptions.Builder()
        if (hdr) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
            options.setCaptureRequestOption(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_HDR)
        }
        if (macro) options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_MACRO)
        if (locked && aeLockSupported) options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
        val future = Camera2CameraControl.from(active.cameraControl).setCaptureRequestOptions(options.build())
        future.addListener({
            if (closed || version != generation || request != requestOptionsId) return@addListener
            try {
                future.get()
                settings.macro = macro
                publish(state.copy(hdrEnabled = hdr, macroEnabled = macro, focusLocked = locked))
            } catch (error: Exception) {
                hdrRequested = state.hdrEnabled
                macroRequested = state.macroEnabled
                aeLockRequested = state.focusLocked
                if (hdr != state.hdrEnabled) {
                    activeHdrMeter = 0L
                    settings.hdrMode = if (state.hdrEnabled) PhotoHdr.ON else PhotoHdr.OFF
                    publish(state.copy(hdrMode = settings.hdrMode))
                }
                if (locked && !state.focusLocked) active.cameraControl.cancelFocusAndMetering()
                fail("相机参数调整失败", error)
            }
        }, mainExecutor)
    }

    /** Enables device Low Light Boost, which brightens preview/analysis; this is not Night extension capture. */
    fun setLowLight(enabled: Boolean) {
        val active = camera ?: return
        if (!state.lowLightSupported) {
            onError("这台设备的当前镜头不支持暗光补偿")
            return
        }
        perform(active.cameraControl.enableLowLightBoostAsync(enabled), "暗光补偿调整失败") {
            publish(state.copy(lowLightEnabled = enabled))
        }
    }

    fun focus(x: Float, y: Float, lock: Boolean = false) {
        val active = camera ?: return
        if (!x.isFinite() || !y.isFinite() || x !in 0f..previewView.width.toFloat() ||
            y !in 0f..previewView.height.toFloat() || state.focusLocked || state.capturing) return
        val version = generation
        val request = ++manualFocusRequest
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val builder = FocusMeteringAction.Builder(point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
        if (lock) builder.disableAutoCancel() else builder.setAutoCancelDuration(3, TimeUnit.SECONDS)
        val action = builder.build()
        if (!active.cameraInfo.isFocusMeteringSupported(action)) {
            if (lock) onError("当前镜头不支持点按锁定")
            return
        }
        val future = active.cameraControl.startFocusAndMetering(action)
        future.addListener({
            if (closed || generation != version || request != manualFocusRequest) return@addListener
            try {
                val result = future.get()
                if (lock && result.isFocusSuccessful) {
                    aeLockRequested = true
                    applyRequestOptions()
                } else if (lock) {
                    active.cameraControl.cancelFocusAndMetering()
                    onError("暂时无法锁定，请对准主体再试")
                }
            } catch (error: Exception) {
                if (error.cause !is CameraControl.OperationCanceledException) fail("对焦失败", error)
            }
        }, mainExecutor)
    }

    fun unlockFocus() {
        val active = camera ?: return
        manualFocusRequest++
        perform(active.cameraControl.cancelFocusAndMetering(), "解除对焦锁定失败")
        if (aeLockRequested || state.focusLocked) {
            aeLockRequested = false
            applyRequestOptions()
        }
    }

    fun applyPreviewFilter(recipe: FilterRecipe) {
        previewRecipe = recipe
        if (closed || previewSuspended) return
        try { previewRenderer.apply(recipe) }
        catch (error: Exception) {
            if (experimentalMedia3 && !enhancedFailed) fallbackEnhancedPreview(error)
            else if (enhancedRenderer == null) throw error
        } catch (error: LinkageError) { fallbackEnhancedPreview(error) }
    }

    fun clearPreviewFilter() {
        previewSuspended = true
        try { previewRenderer.clear() }
        catch (error: Exception) { if (experimentalMedia3) fallbackEnhancedPreview(error) }
        catch (error: LinkageError) { if (experimentalMedia3) fallbackEnhancedPreview(error) }
    }
    fun restorePreviewFilter() {
        previewSuspended = false
        if (!closed) applyPreviewFilter(previewRecipe)
    }

    fun capture(recipe: FilterRecipe, onSaved: (PhotoSaveResult<android.net.Uri>) -> Unit) {
        val capture = imageCapture
        if (closed || capture == null || !state.ready || restoringZoom || saveSlot.busy || saveSlot.canRetry) {
            val reason = if (saveSlot.canRetry) "请先保存或放弃上一张照片" else "相机尚未准备好"
            onSaved(PhotoSaveResult(null, error = IllegalStateException(reason)))
            return
        }
        // A shutter event can arrive after layout but before the posted CameraX rebind.
        if (viewportChanged()) {
            checkViewport()
            onSaved(PhotoSaveResult(null, error = IllegalStateException("正在切换画幅，请稍后拍摄")))
            return
        }
        val temporary = try {
            File.createTempFile("capture-", ".jpg", context.cacheDir)
        } catch (error: Exception) {
            onSaved(PhotoSaveResult(null, error = error))
            return
        }
        val motion = if (state.analysisAvailable) motionBuffer.capture() else null
        val geometry = CaptureGeometry(zoom = state.zoomRatio, digitalScale = digitalScale * framingScale, viewport = boundViewport?.aspectRatio?.toString(),
            rotationDegrees = capture.resolutionInfo?.rotationDegrees, frontFacing = frontFacing)
        val shot = CapturedPhoto(temporary, recipe, watermark, photoLook, photoFormat, motion, geometry)
        val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = frontFacing && mirrorSelfie }
        pendingCaptures.incrementAndGet()
        saveSlot.begin(shot)
        try {
            capture.takePicture(ImageCapture.OutputFileOptions.Builder(temporary).setMetadata(metadata).build(), photoExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) = saveCapturedPhoto(shot, onSaved)
                    override fun onError(exception: ImageCaptureException) {
                        completeCapture(shot, PhotoSaveResult(null, error = exception), false, onSaved)
                    }
                })
        } catch (error: Exception) {
            completeCapture(shot, PhotoSaveResult(null, error = error), false, onSaved)
        }
    }

    fun retrySave(onSaved: (PhotoSaveResult<android.net.Uri>) -> Unit) {
        val shot = if (closed) null else saveSlot.retry()
        if (shot == null) {
            onSaved(PhotoSaveResult(null, error = IllegalStateException("没有待重试的照片")))
            return
        }
        pendingCaptures.incrementAndGet()
        try {
            photoExecutor.execute { saveCapturedPhoto(shot, onSaved) }
        } catch (error: Exception) {
            completeCapture(shot, PhotoSaveResult(null, error = error), true, onSaved)
        }
    }

    fun discardPendingSave() {
        if (!closed) saveSlot.discard()
    }

    private fun saveCapturedPhoto(shot: CapturedPhoto, onSaved: (PhotoSaveResult<android.net.Uri>) -> Unit) {
        val result = try {
            val motion = shot.motion
            if (motion == null) {
                photoStore.save(shot.jpeg, shot.recipe, shot.watermark, shot.look, shot.format, geometry = shot.geometry)
            } else {
                val video = runCatching { File.createTempFile("motion-", ".mp4", context.cacheDir) }.getOrNull()
                try {
                    val frames = motionBuffer.finish(motion)
                    val encoded = video != null && runCatching { MotionPhoto.encode(frames, video) }
                        .onFailure { android.util.Log.w("AICamera", "Motion encoding failed", it) }.isSuccess
                    val timeUs = frames.minByOrNull { kotlin.math.abs(it.time - motion.shutter) }
                        ?.let { (it.time - frames.first().time) * 1000 } ?: -1
                    val saved = photoStore.save(shot.jpeg, shot.recipe, shot.watermark, shot.look, shot.format,
                        video.takeIf { encoded }, timeUs, shot.geometry)
                    if (!encoded && saved.originalSaved && saved.warning == null) saved.copy(warning = PhotoSaveWarning.MOTION_UNAVAILABLE)
                    else saved
                } finally { video?.delete() }
            }
        } catch (error: Exception) {
            PhotoSaveResult(null, error = error)
        } catch (error: OutOfMemoryError) {
            PhotoSaveResult(null, error = error)
        }
        completeCapture(shot, result, !result.originalSaved, onSaved)
    }

    private fun completeCapture(shot: CapturedPhoto, result: PhotoSaveResult<android.net.Uri>, retain: Boolean,
                                onSaved: (PhotoSaveResult<android.net.Uri>) -> Unit) {
        mainExecutor.execute {
            try {
                saveSlot.finish(shot, retain)
                if (!closed) onSaved(result)
            } finally { finishCaptureWork() }
        }
    }

    private fun finishCaptureWork() {
        val remaining = pendingCaptures.decrementAndGet()
        if (closed && remaining == 0) photoExecutor.shutdown()
        else if (remaining == 0) mainExecutor.execute {
            if (!closed && fallbackRebindPending) applyPendingPreviewFallback()
            else if (!closed && rebindPending) bind()
        }
    }

    private fun <T> perform(future: ListenableFuture<T>, message: String, completed: () -> Unit = {}) {
        val version = generation
        future.addListener({
            if (closed || generation != version) return@addListener
            try {
                future.get()
                completed()
            } catch (error: Exception) {
                // CameraX cancels older slider/zoom requests when a newer request supersedes them.
                if (error.cause !is CameraControl.OperationCanceledException && error !is CameraControl.OperationCanceledException) {
                    fail(message, error)
                }
            }
        }, mainExecutor)
    }

    private fun publish(value: CameraState) {
        if (closed) return
        state = value.copy(capturing = saveSlot.busy, canRetrySave = saveSlot.canRetry)
        if (interactiveLake != null && !state.isFrontFacing) {
            state = state.copy(minZoom = 1f, maxZoom = InteractiveLakeCamera.MAX_ZOOM, zoomRatio = interactiveLake.zoom)
        }
        onState(state)
    }

    private fun fail(message: String, error: Exception) {
        if (!closed) onError("$message：${error.cause?.message ?: error.message ?: "未知错误"}")
    }

    private fun releaseUseCases() {
        camera?.cameraInfo?.zoomState?.removeObservers(lifecycleOwner)
        camera?.cameraInfo?.cameraState?.removeObservers(lifecycleOwner)
        imageAnalysis?.clearAnalyzer()
        val owned = listOfNotNull<UseCase>(preview, imageCapture, imageAnalysis)
        if (owned.isNotEmpty()) provider?.unbind(*owned.toTypedArray())
        camera = null
        preview = null
        imageCapture = null
        imageAnalysis = null
        enhancedRenderer?.let {
            enhancedRenderer = null
            previewRenderer = ColorMatrixPreviewRenderer(previewView)
            try { it.close() } catch (error: Exception) {
                FilterDiagnostics.event("filter_media3_error", previewRecipe, renderer = "gpu_lut_srgb",
                    error = error.javaClass.simpleName)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        saveSlot.onChange = null
        if ((lifecycleOwner as? Activity)?.isChangingConfigurations != true) saveSlot.endSession()
        displayManager?.unregisterDisplayListener(displayListener)
        previewView.removeOnLayoutChangeListener(layoutChanged)
        previewView.previewStreamState.removeObserver(streamObserver)
        previewView.removeCallbacks(rebindViewport)
        lifecycleOwner.lifecycle.removeObserver(cameraLifecycle)
        generation++
        analysisSessionId++
        releaseUseCases()
        previewRenderer.close()
        // CameraX must still be able to dispatch a pending capture's completion after unbinding.
        if (pendingCaptures.get() == 0) photoExecutor.shutdown()
    }

    companion object {
        // Use sizes from this lens's regular JPEG stream. High-resolution remosaic
        // and vendor-only modes cannot be promised with the shared analysis viewport.
        private fun photoSizeOptions(reported: List<Size>, actual: Size?): List<Size> {
            val regular = reported.filter { it.width >= 1024 && kotlin.math.abs(it.width * 3L - it.height * 4L) <= 16 }
                .sortedBy { it.width.toLong() * it.height }
            // Group near-identical hardware sizes, keeping a compact set of real choices.
            val selected = mutableListOf<Size>()
            for (size in regular.asReversed()) {
                if (selected.isEmpty() || size.width <= selected.last().width * .8f) selected.add(size)
            }
            return (selected + listOfNotNull(actual)).distinct().sortedBy { it.width.toLong() * it.height }
        }

        private fun verifiedGpuLut(context: Context): Boolean {
            val p = context.applicationContext.getSharedPreferences("gpu_lut_compatibility", Context.MODE_PRIVATE)
            val verified = p.getBoolean("passed", false) &&
                p.getBoolean("throughputPassed", false) &&
                p.getString("verifiedFingerprint", null) == android.os.Build.FINGERPRINT &&
                p.getString("throughputFingerprint", null) == android.os.Build.FINGERPRINT &&
                p.getString("throughputPipelineRevision", null) == GpuLutRenderer.COLOR_PIPELINE_REVISION &&
                p.getString("pipelineRevision", null) == GpuLutRenderer.COLOR_PIPELINE_REVISION
            if (!verified) return false
            return runCatching {
                val catalog = context.assets.open("filters/filter_catalog.json").use { it.readBytes() }
                val hash = java.security.MessageDigest.getInstance("SHA-256").digest(catalog)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                hash == p.getString("lutCatalogSha256", null)
            }.getOrDefault(false)
        }
    }
}
