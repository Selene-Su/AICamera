package com.example.ai_camera

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.example.ai_camera.gallery.GalleryActivity
import com.example.ai_camera.gallery.GalleryApi
import com.example.ai_camera.gallery.GalleryException
import com.example.ai_camera.gallery.GalleryNavigation
import com.example.ai_camera.cloud.CloudBackendSettings
import com.example.ai_camera.cloud.CloudCameraSession
import com.example.ai_camera.cloud.TeamAccountStore
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.cloud.SelectedLook
import com.example.ai_camera.camerab.CameraBGuidance
import com.example.ai_camera.ai.CameraFrameAnalyzer
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.diagnostics.DeviceProfile
import com.example.ai_camera.camera.ShotRecords
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.camera.PhotoSaveResult
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.RawFilmThumbnail
import com.example.ai_camera.camera.PhotoSequence
import com.example.ai_camera.camera.InteractiveLakeCamera
import com.example.ai_camera.camera.CameraEngine
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.camera.ZoomTransitionGate
import com.example.ai_camera.camera.formatZoom
import com.example.ai_camera.camera.DetachedRgbaImage
import com.example.ai_camera.camera.LatestImageDispatcher
import com.example.ai_camera.camera.LevelGuide
import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackingGeometry
import com.example.ai_camera.tracking.VisualTracker
import com.example.ai_camera.tracking.TargetAppearanceRequest
import com.example.ai_camera.tracking.TargetAppearanceFrame
import com.example.ai_camera.filter.*
import com.example.ai_camera.filter.recommendation.*
import com.example.ai_camera.guidance.*
import com.example.ai_camera.intelligence.*
import com.example.ai_camera.review.loadShotThumbnail
import com.example.ai_camera.review.loadVideoThumbnail
import com.example.ai_camera.ui.CameraScreen
import com.example.ai_camera.ui.Appearance
import com.example.ai_camera.ui.GuidanceOverlay
import java.util.Locale
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Composition root: camera, detector and guidance can be developed independently. */
class MainActivity : ComponentActivity() {
    private var darkAppearance = false
    private val interactiveLake by lazy { InteractiveLakeCamera.create() }
    private val worker = Executors.newSingleThreadExecutor()
    private val frameIngress = Executors.newSingleThreadExecutor()
    private val diagnosticsWorker = Executors.newSingleThreadExecutor()
    private val diagnosticsExporting = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private val guidance = GuidanceEngine()
    private val zoomTransition = ZoomTransitionGate()
    @Volatile private var manualZoomActive = false
    @Volatile private var zoomSettling = false
    private lateinit var cameraB: CameraBGuidance
    private var displayedDeviceZoom = false
    private enum class AiMode { DEVICE, CLOUD }
    @Volatile private var aiMode: AiMode? = null
    private val aiEnabled get() = aiMode != null
    private var cloudSession: CloudCameraSession? = null
    private var boundCloudUrl = ""
    private val cloud get() = cloudSession?.takeIf { aiMode == AiMode.CLOUD }
    private var cloudLooks = emptyList<SelectedLook>()
    private var camera: CameraEngine? = null
    private var restoredControls: Bundle? = null
    private val photoPrefs by lazy { getSharedPreferences("photo-settings", MODE_PRIVATE) }
    private var detector: CameraFrameAnalyzer? = null
    @Volatile private var cameraState = CameraState()
    @Volatile private var currentGuidance: GuidanceState? = null
    @Volatile private var identityTarget: DetectedObject? = null
    private val filters = FilterController { SystemClock.uptimeMillis() }
    private val sunnyRenderer = lazy { CpuLutCaptureRenderer(LutRepository(assets, maxEntries = 6), mixedCacheSize = 18) }
    private val sceneFilterRanking = RuleBasedFilterRecommender()
    // These statistics belong to the serial CameraX ingress, independent of detector/model latency.
    private var deviceSceneExtractor = SceneFeatureExtractor()
    private var deviceSceneEpoch = -1L
    private var lastDeviceSceneMs = -1L
    private class DeviceLookRequest(val epoch: Long, val selection: Long, val track: Long, val zoom: Float,
        val group: org.json.JSONObject?, val style: PhotoLook, val startedAt: Long) {
        val trials = group?.let(AlignedLookTrials::fromComposition).orEmpty()
    }
    @Volatile private var deviceLookRequest: DeviceLookRequest? = null
    private data class LearnedLooks(val track: Long, val epoch: Long, val selection: Long, val zoom: Float,
        val ranked: List<FilterRecommendation>)
    @Volatile private var learnedLooks: LearnedLooks? = null
    private var appliedScene: SceneFeatures? = null
    private val ranking by lazy { FilterRankingModel(applicationContext) }
    private var photography: PhotographyPipeline? = null
    private val compositionController = CompositionAdviceController()
    private val guidePresenter = GuidePresentationController()
    @Volatile private var targetAppearanceRequest: TargetAppearanceRequest? = null
    private var compositionAdvice: CompositionAdvice? = null
    private val photographyDeliveryLock = Any()
    private var pendingPhotography: PhotographyResult? = null
    private var photographyPosted = false
    private data class LiveThumbnail(val bitmap: Bitmap, val timestampMs: Long, val epoch: Long,
        val session: Int, val selection: Long, val manual: Boolean, val scene: SceneFeatures?,
        val lookRequest: DeviceLookRequest?, val offers: List<FilterRecommendation>)
    private var pendingThumbnail: LiveThumbnail? = null
    private var thumbnailPosted = false
    @Volatile private var acceptingVisuals = false
    private var latestRankingFeatures: RankingFeatures? = null
    private var latestModelDiagnostics: Map<String, String> = emptyMap()
    private val comparedFilters = mutableSetOf<FilterPresetId>()
    private var preferenceChoiceTimestampMs = 0L
    private var preferenceSelectionFeatures: RankingFeatures? = null
    private var previewTouchActive = false
    @Volatile private var aiPaused = false
    @Volatile private var basicGuide = false
    @Volatile private var poseEnabled = false
    private var rollDegrees: Float? = null
    private var timerSeconds = 0
    private var motionEnabled = false
    private var intervalShots = 0
    @Volatile private var photoRatio = "3:4"
    @Volatile private var photoLook = PhotoLook()
    private var lastFilterSample = 0L
    private val sequence by lazy {
        PhotoSequence({ delay, action -> handler.postDelayed(action, delay) }, ::capturePhoto, ::renderShutter)
    }
    private var lastFrameAt = 0L
    @Volatile private var detectionEpoch = 0L
    @Volatile private var diagnosticMode = 5
    @Volatile private var selectedAtMs = 0L
    private var latestDetection: DetectionFrame? = null
    private var latestPose: PoseObservation? = null
    private data class SubjectTap(val x: Float, val y: Float, val atMs: Long,
                                  val selectionId: Long, val source: GrayFrame? = null)
    private var pendingTap: SubjectTap? = null
    private val confirmPendingRegion = object : Runnable {
        override fun run() {
            val tap = pendingTap ?: return
            if (!acceptingVisuals || !analysisActive() || zoomTransition.isBlocking || manualZoomActive ||
                tap.selectionId != selectionVersion || SystemClock.uptimeMillis() - tap.atMs !in 0L..MAX_TAP_WAIT_MS) return
            // Copying the tap-time gray image can finish after the touch handler. Resolve it by
            // its acquisition time, independently of when the UI or the slower detector runs.
            val source = tap.source ?: tracker?.recentFrameForTap(detectionEpoch, tap.atMs)
            if (source == null) {
                handler.postDelayed(this, 80L)
                return
            }
            if (detectionEpoch != source.epoch || camera?.isCurrentSession(source.cameraSessionId) != true) return
            val frame = DetectionFrame(emptyList(), source.appUptimeMs, source.frameId, source.epoch,
                source.cameraSessionId, source.sensorTimestampNs, tap.selectionId)
            confirmTap(tap, frame, source)
        }
    }
    private var lastVisualUpdateMs = 0L
    @Volatile private var activeSeedId = 0L
    private var unconfirmedRegionSeed: Long? = null
    @Volatile private var activeSeedTrackId: Long? = null
    @Volatile private var selectionVersion = 0L
    private var lastTrackingInputMs = 0L
    private var lastDetectionInputMs = 0L
    // One frame in inference, one pending, and one being copied by CameraX.
    private val detectionBuffers = androidx.core.util.Pools.SynchronizedPool<ByteArray>(3)
    private val imageDispatcher = LatestImageDispatcher(worker) { image, session, epoch, selection ->
        val copy = image as? DetachedRgbaImage
        detector?.analyze(image, session, epoch, copy?.capturedAtMs ?: SystemClock.uptimeMillis(), selection,
            copy?.appearanceRequest, copy?.recoverySource) ?: image.close()
    }
    private var tracker: VisualTracker? = null
    private var levelGuide: LevelGuide? = null
    private val trackingUiLock = Any()
    private var pendingTracking: com.example.ai_camera.tracking.TrackingResult? = null
    private var trackingPosted = false
    private var diagnosticCaptureId = ""
    private var diagnosticCaptureStartedMs = 0L
    private var diagnosticReceiverRegistered = false
    private val diagnosticReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { handleDiagnosticCommand(intent) }
    }
    private val pendingFrameLock = Any()
    private var pendingFrame: DetectionFrame? = null
    private var frameDispatchPosted = false
    private var lastFrontFacing = false
    private var latestPhoto: Uri? = null
    private var latestReview: Intent? = null
    private var saveDialog: AlertDialog? = null
    private lateinit var preview: PreviewView
    private lateinit var cameraUi: CameraScreen
    private lateinit var overlay: GuidanceOverlay
    private lateinit var permissionHint: TextView
    private lateinit var zoomLabel: TextView
    private lateinit var exposureLabel: TextView
    private lateinit var zoom: SeekBar
    private lateinit var exposure: SeekBar
    private lateinit var applyZoom: Button
    private lateinit var shutter: Button

    private var pendingReview: Intent? = null
    private var afterCaptureTab: String? = null
    private var cloudAccessCheck: Job? = null
    private var resumeTeamCloud = false
    private val teamCloudLogin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        resumeTeamCloud = result.resultCode == RESULT_OK
        resumeTeamCloudIfReady()
    }
    private val reviewShot = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let(::showCapturedThumbnail)
    }
    private var cancelVideoWait: (() -> Unit)? = null
    private var systemVideoOpen = false
    private val systemVideo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        systemVideoOpen = false
        camera?.resumeAfterSystemVideo()
        if (result.resultCode == RESULT_OK) {
            val uri = result.data?.data
            if (uri != null) {
                showCapturedThumbnail(uri)
                toast("录像已保存")
            } else toast("系统录像未返回视频文件")
        }
    }

    private fun recordSystemVideo() {
        if (!canShoot() || systemVideoOpen || cancelVideoWait != null) return
        val engine = camera ?: return
        val oldCamera = engine.releaseForSystemVideo() ?: return
        permissionHint.text = "正在切换到系统录像"
        val timeout = Runnable {
            cancelVideoWait?.invoke()
            engine.resumeAfterSystemVideo()
            toast("相机未能及时释放，请重试录像")
        }
        val observer = androidx.lifecycle.Observer<androidx.camera.core.CameraState> { state ->
            if (state.type != androidx.camera.core.CameraState.Type.CLOSED) return@Observer
            cancelVideoWait?.invoke()
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@Observer
            try {
                systemVideoOpen = true
                systemVideo.launch(Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE))
            } catch (_: android.content.ActivityNotFoundException) {
                systemVideoOpen = false
                engine.resumeAfterSystemVideo()
                toast("此设备未提供系统录像应用")
            } catch (_: SecurityException) {
                systemVideoOpen = false
                engine.resumeAfterSystemVideo()
                toast("系统未允许打开录像")
            }
        }
        cancelVideoWait = {
            oldCamera.removeObserver(observer)
            handler.removeCallbacks(timeout)
            cancelVideoWait = null
        }
        handler.postDelayed(timeout, 8000)
        oldCamera.observe(this, observer)
    }
    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else showPermissionHint()
    }
    private val staleCheck = object : Runnable {
        override fun run() {
            val waiting = pendingTap
            if (waiting != null && SystemClock.uptimeMillis() - waiting.atMs > MAX_TAP_WAIT_MS) {
                pendingTap = null
                renderGuidance(currentGuidance)
                toast("未能确认点选时的画面，请再点一次")
            }
            if (analysisActive() && lastFrameAt > 0 && currentGuidance != null) {
                val gap = SystemClock.elapsedRealtime() - lastFrameAt
                if (gap > 1800 && currentGuidance?.targetOrigin == TargetOrigin.AUTOMATIC) relockTarget()
                else if (gap > 600) renderGuidance(currentGuidance)
            }
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        darkAppearance = Appearance.isDark(this)
        Appearance.applyTheme(this)
        super.onCreate(savedInstanceState)
        pendingReview = savedInstanceState?.getBundle("pending_review")?.let {
            Intent(this, ShotReviewActivity::class.java).putExtras(it)
        }
        @Suppress("DEPRECATION")
        latestReview = savedInstanceState?.getParcelable<Intent>("latest_review")
        savedInstanceState?.let { saved ->
            val id = runCatching { FilterPresetId.valueOf(saved.getString("filter_preset") ?: "NATURAL") }.getOrDefault(FilterPresetId.NATURAL)
            if (saved.getBoolean("filter_locked", id != FilterPresetId.NATURAL)) {
                filters.restoreRecipe(id, saved.getFloat("filter_intensity", FilterCatalog.DEFAULT_INTENSITY),
                    saved.getBoolean("filter_color_matrix"), saved.getInt("filter_recipe_version", 1),
                    paletteX = saved.getFloat("filter_palette_x", .5f), paletteY = saved.getFloat("filter_palette_y", .5f),
                    resetIntensity = saved.takeIf { it.containsKey("filter_reset_intensity") }?.getFloat("filter_reset_intensity"),
                    naturalPaletteStrength = saved.takeIf { it.containsKey("filter_natural_strength") }?.getFloat("filter_natural_strength"))
            }
        }
        restoredControls = savedInstanceState?.getBundle("camera_controls")
        resumeTeamCloud = savedInstanceState?.getBoolean("resume_team_cloud") == true
        timerSeconds = savedInstanceState?.getInt("timer") ?: 0
        intervalShots = savedInstanceState?.getInt("burst") ?: 0
        photoRatio = savedInstanceState?.getString("aspect")
            ?: getSharedPreferences("camera-viewfinder", MODE_PRIVATE).getString("defaultRatio", "3:4") ?: "3:4"
        photoLook = PhotoLook(savedInstanceState?.getBoolean("classic") ?: false, savedInstanceState?.getInt("beauty") ?: 0)
        aiMode = when (savedInstanceState?.getString("ai_mode")) {
            AiMode.CLOUD.name -> AiMode.CLOUD.takeIf { CloudBackendSettings.url(this).isNotBlank() }
            AiMode.DEVICE.name -> AiMode.DEVICE
            else -> AiMode.DEVICE.takeIf { savedInstanceState?.getBoolean("ai") == true }
        }
        aiPaused = aiEnabled && savedInstanceState?.getBoolean("paused") == true
        basicGuide = aiEnabled && savedInstanceState?.getBoolean("basic") == true
        motionEnabled = savedInstanceState?.getBoolean("motion") ?: false
        cameraB = CameraBGuidance(this, { frame, track ->
            aiMode == AiMode.DEVICE && acceptingVisuals && analysisActive() && !isDestroyed && detectionEpoch == frame.requestEpoch &&
                selectionVersion == frame.selectionId && guidance.currentTrackId == track &&
                camera?.isCurrentSession(frame.cameraSessionId) == true && !zoomTransition.isBlocking &&
                !manualZoomActive
        }, { renderGuidance(currentGuidance) })
        bindCloudBackend()
        cloudSession?.teamUserId = savedInstanceState?.getString("active_team_user")
        buildScreen()
        cameraUi.restoreCaptureMode(savedInstanceState?.getString("capture_mode"))
        cameraUi.updateMotionEnabled(motionEnabled)
        if (aiMode == AiMode.DEVICE) prepareDeviceAnalysis()
        renderFilter()
        updateAiOptions()
        cameraUi.updateAi(aiEnabled, aiMode == AiMode.CLOUD)
        cameraUi.updateAiPaused(aiPaused)
        cameraUi.updateTimer(timerSeconds)
        cameraUi.updateBurstCount(intervalShots)
        cameraUi.updateRatio(photoRatio)
        cameraUi.updateLook(photoLook.classic, photoLook.beauty)
        renderCamera(cameraState)
        if (savedInstanceState?.getBoolean("camera_settings_open") == true) cameraUi.openQuickTools(settings = true)
        (photoPrefs.getString("last_shot", null) ?: savedInstanceState?.getString("last_shot"))
            ?.let { showCapturedThumbnail(Uri.parse(it)) }
        renderGuidance(null)
        levelGuide = LevelGuide(this) { reading ->
            rollDegrees = reading.rollDegrees.takeIf { reading.reliable }
            // Consume the sensor with the next frame rather than redrawing on every sensor event.
        }
        if (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "benchmark") {
            androidx.core.content.ContextCompat.registerReceiver(this, diagnosticReceiver,
                IntentFilter("$packageName.DIAGNOSTIC"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            diagnosticReceiverRegistered = true
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else requestCamera.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        if (Appearance.isDark(this) != darkAppearance) {
            recreate()
            return
        }
        if (boundCloudUrl != CloudBackendSettings.url(this)) {
            if (aiMode == AiMode.CLOUD) setAiMode(null)
            bindCloudBackend()
            updateAiOptions()
        }
        cloudSession?.teamUserId?.let { if (it != TeamAccountStore.current(this)?.user?.id) setAiMode(null) }
        if (!systemVideoOpen) camera?.resumeAfterSystemVideo()
        // Frames captured while the activity was paused cannot restore old guidance.
        resetDetection()
        acceptingVisuals = true
        resumeTeamCloudIfReady()
        camera?.resumeAnalysis()
        camera?.restorePreviewFilter()
        levelGuide?.start()
        handler.post(staleCheck)
        handler.post(::offerSaveRecovery)
        if (camera == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        renderGuidance(null)
    }

    /** Commands stay in the foreground session; relaunch intents would pause the activity. */
    private fun handleDiagnosticCommand(intent: Intent) {
        if (!BuildConfig.DEBUG && BuildConfig.BUILD_TYPE != "benchmark") return
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        when (intent.getStringExtra("diagnostic_action")) {
            "configure" -> {
                val mode = intent.getIntExtra("diagnostic_mode", -1)
                if (mode in 0..5) setDiagnosticMode(mode)
            }
            "reset" -> {
                val id = intent.getStringExtra("diagnostic_capture_id") ?: return
                if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || !cameraState.ready ||
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
                diagnosticCaptureId = id
                diagnosticCaptureStartedMs = SystemClock.uptimeMillis()
                PipelineDiagnostics.reset()
                PipelineDiagnostics.count("capture_started")
            }
            "export" -> {
                if (cameraState.ready && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) exportDiagnostics()
            }
        }
    }

    override fun onPause() {
        cloudAccessCheck?.cancel()
        cancelVideoWait?.invoke()
        acceptingVisuals = false
        saveDialog?.dismiss()
        sequence.cancel()
        rollDegrees = null
        levelGuide?.stop()
        handler.removeCallbacks(staleCheck)
        camera?.suspendAnalysis()
        if (!cameraUi.settingsOpen) cameraUi.closeTool()
        previewTouchActive = false
        camera?.clearPreviewFilter()
        resetDetection()
        renderGuidance(null)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val filter = filters.currentState()
        val controls = Bundle()
        camera?.saveControls(controls)
        outState.putBundle("camera_controls", restoredControls ?: controls)
        if (cameraState.canRetrySave) outState.putBundle("pending_review", pendingReview?.extras)
        latestPhoto?.let { outState.putString("last_shot", it.toString()) }
        latestReview?.let { outState.putParcelable("latest_review", it) }
        outState.putString("filter_preset", filter.recipe.presetId.name)
        outState.putInt("filter_recipe_version", filter.recipe.version)
        outState.putFloat("filter_intensity", filter.recipe.intensity)
        outState.putFloat("filter_palette_x", filter.recipe.paletteX)
        outState.putFloat("filter_palette_y", filter.recipe.paletteY)
        outState.putFloat("filter_reset_intensity", filter.resetIntensity)
        filter.naturalPaletteStrength?.let { outState.putFloat("filter_natural_strength", it) }
        outState.putBoolean("filter_locked", filter.userLocked)
        outState.putBoolean("filter_color_matrix", filter.recipe.useColorMatrix)
        outState.putBoolean("motion", motionEnabled)
        outState.putInt("timer", timerSeconds)
        outState.putInt("burst", intervalShots)
        outState.putString("aspect", photoRatio)
        outState.putBoolean("classic", photoLook.classic)
        outState.putInt("beauty", photoLook.beauty)
        outState.putBoolean("ai", aiEnabled)
        outState.putString("ai_mode", aiMode?.name)
        outState.putBoolean("resume_team_cloud", resumeTeamCloud)
        outState.putString("active_team_user", cloudSession?.teamUserId)
        outState.putString("capture_mode", cameraUi.selectedCaptureMode)
        outState.putBoolean("camera_settings_open", cameraUi.settingsOpen)
        outState.putBoolean("paused", aiPaused)
        outState.putBoolean("basic", basicGuide)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        acceptingVisuals = false
        clearPhotographyFrames()
        cloudSession?.close()
        cameraB.close()
        photography?.close(); photography = null
        cameraUi.closeFilterPreviews()
        if (diagnosticReceiverRegistered) unregisterReceiver(diagnosticReceiver)
        handler.removeCallbacksAndMessages(null)
        camera?.close()
        interactiveLake?.close()
        imageDispatcher.close()
        tracker?.close()
        levelGuide?.close()
        frameIngress.execute { if (sunnyRenderer.isInitialized()) sunnyRenderer.value.close() }
        frameIngress.shutdown()
        // Close the native task after the last in-flight analysis on the same worker.
        worker.execute { detector?.close() }
        worker.shutdown()
        diagnosticsWorker.shutdown()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
    }

    private fun hideStatusBar() {
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            isAppearanceLightNavigationBars = !darkAppearance
            hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun buildScreen() {
        fun selectFilter(id: FilterPresetId, offer: FilterRecommendation? = null): Boolean {
            val previous = filters.currentState().recipe.presetId
            if (offer == null) filters.selectPreset(id) else if (!filters.beginPalette(offer)) return false
            comparedFilters += previous
            comparedFilters += id
            preferenceChoiceTimestampMs = SystemClock.uptimeMillis()
            preferenceSelectionFeatures = latestRankingFeatures
            renderFilter()
            return true
        }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        hideStatusBar()
        cameraUi = CameraScreen(this, CameraScreen.Actions(
            toggleAi = { setAiMode(null) },
            startDeviceAi = { setAiMode(AiMode.DEVICE) },
            startCloudAi = ::requestCloudMode,
            openRecent = ::openRecent,
            openAppearance = {
                Appearance.choose(this) {
                    if (Appearance.isDark(this) != darkAppearance) recreate() else cameraUi.refreshQuickPanel()
                }
            },
            resetTarget = ::reanalyzeSubject,
            selectFilter = { selectFilter(it) },
            selectRecommendation = { selectFilter(it.presetId, it) },
            resumeRecommendation = filters::resumePalette,
            beginManualPalette = { filters.beginManualPalette(); renderFilter() },
            presetZoom = { ratio -> changeZoom(ratio) },
            applyGuidedZoom = { ratio -> changeZoom(ratio, guided = true) },
            capture = ::pressShutter,
            recordVideo = ::recordSystemVideo,
            switchLens = {
                if (!sequence.active) camera?.switchLens()
            },
            permission = {
                if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
                else if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) requestCamera.launch(Manifest.permission.CAMERA)
                else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            },
            filterIntensity = { value -> filters.setIntensity(value); renderFilter() },
            setPalette = { x, y -> filters.setPalette(x, y); renderFilter() },
            resetPalette = { filters.resetPalette(); renderFilter() },
            setTimerSeconds = { timerSeconds = it; cameraUi.updateTimer(it) },
            setBurstCount = { intervalShots = it; cameraUi.updateBurstCount(it) },
            startBurst = { if (canShoot()) { pendingReview = null; sequence.start(timerSeconds, intervalShots, hold = true) } },
            stopBurst = { sequence.release() },
            setMotionEnabled = { enabled ->
                motionEnabled = enabled
                camera?.setMotionEnabled(enabled)
                cameraUi.updateMotionEnabled(enabled)
            },
            setFlashMode = { camera?.setFlashMode(it) },
            setHdrMode = { camera?.setHdrMode(it) },
            setPhotoSize = { camera?.setPhotoSize(it) },
            setPhotoFormat = { camera?.setPhotoFormat(it) },
            setMacro = { camera?.setMacro(it) },
            setWatermark = {
                photoPrefs.edit().putBoolean("watermark", it).apply()
                camera?.setWatermark(it)
            },
            setBeauty = { setPhotoLook(photoLook.copy(beauty = it)) },
            setClassicStyle = { setPhotoLook(photoLook.copy(classic = it)) },
            setMirrorSelfie = {
                photoPrefs.edit().putBoolean("mirror", it).apply()
                if (cameraState.isFrontFacing && cameraState.mirrorSelfie != it) relockTarget()
                camera?.setMirrorSelfie(it)
            },
            setPhotoRatio = { value ->
                if (!sequence.active && value != photoRatio) {
                    photoRatio = value
                    relockTarget()
                    cameraUi.updateRatio(value)
                    // Layout and CameraX rebinding are asynchronous. Close the shutter gate
                    // immediately, including the frame before the new PreviewView is measured.
                    renderShutter()
                }
            },
            togglePose = {
                if (analysisActive() && currentGuidance?.target?.label == "person") {
                    poseEnabled = !poseEnabled
                    renderGuidance(currentGuidance)
                }
            },
            toggleAiPause = ::togglePause,
            toggleBasicGuide = ::toggleBasicGuide,
        ))
        preview = cameraUi.preview
        // Camera sessions and long diagnostics must not expire the display timeout in foreground.
        preview.keepScreenOn = true
        overlay = cameraUi.overlay
        permissionHint = cameraUi.permissionHint
        zoomLabel = cameraUi.zoomLabel
        exposureLabel = cameraUi.exposureLabel
        zoom = cameraUi.zoom
        exposure = cameraUi.exposure
        applyZoom = cameraUi.applyZoom
        shutter = cameraUi.shutter
        cameraUi.attachNavigation(GalleryNavigation(this, "camera", ::openTab))
        setContentView(cameraUi)
        ViewCompat.requestApplyInsets(cameraUi)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    cameraUi.navigateBack() -> Unit
                    sequence.cancellable -> sequence.cancel()
                    aiEnabled -> setAiMode(null)
                    else -> finish()
                }
            }
        })
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                manualZoomActive = true
                return true
            }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                changeZoom(currentZoom() * detector.scaleFactor)
                return true
            }
            override fun onScaleEnd(detector: ScaleGestureDetector) { manualZoomActive = false }
        })
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                val lake = interactiveLake ?: return false
                if (cameraState.isFrontFacing || !analysisActive() || guidance.currentTrackId == null || manualZoomActive || zoomTransition.isBlocking ||
                    preview.width == 0 || preview.height == 0) return false
                lake.pan(distanceX / preview.width, distanceY / preview.height,
                    preview.width.toFloat() / preview.height)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (!canShoot() || manualZoomActive || !previewTouchActive) return
                if (cameraState.focusLocked) {
                    camera?.unlockFocus()
                } else {
                    camera?.focus(e.x, e.y, lock = true)
                    cameraUi.showFocus(viewportX(e.x), viewportY(e.y))
                }
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!canShoot() || manualZoomActive) return false
                if (cameraUi.navigateBack()) return true
                if (analysisActive() && diagnosticMode == 5) {
                    selectTarget(viewportX(e.x), viewportY(e.y))
                } else if (!cameraState.focusLocked) {
                    camera?.focus(e.x, e.y)
                    cameraUi.showFocus(viewportX(e.x), viewportY(e.y))
                }
                preview.performClick()
                return true
            }
        })
        var multiTouch = false
        preview.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                multiTouch = false
                previewTouchActive = true
            }
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !multiTouch) {
                multiTouch = true
                MotionEvent.obtain(event).also {
                    it.action = MotionEvent.ACTION_CANCEL
                    gestures.onTouchEvent(it)
                    it.recycle()
                }
            }
            if (canShoot()) scale.onTouchEvent(event)
            if (!multiTouch) gestures.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                previewTouchActive = false
                manualZoomActive = false
            }
            true
        }
        zoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                val min = cameraState.minZoom
                val max = cameraState.maxZoom
                changeZoom(min + (max - min) * value / zoom.max.toFloat())
            }
            override fun onStartTrackingTouch(bar: SeekBar) { manualZoomActive = true }
            override fun onStopTrackingTouch(bar: SeekBar) { manualZoomActive = false }
        })
        exposure.setOnSeekBarChangeListener(seekListener { value -> camera?.setExposureIndex(value + cameraState.exposureMin) })
        updateZoomUi()
    }

    private fun relockTarget() {
        resetDetection()
        renderGuidance(null)
    }

    private fun reanalyzeSubject() {
        if (!aiEnabled) return
        if (basicGuide) { toggleBasicGuide(); return }
        if (aiPaused) { togglePause(); return }
        if (cloud?.retryFailedRequest() == true) return
        if (currentGuidance?.trackingStatus == TrackingStatus.LOST || guidance.currentTrackId == null) {
            relockTarget()
        } else {
            selectionVersion++
            pendingTap = null
            latestPose = null
            clearPhotographyFrames()
            guidePresenter.selectionStarted()
            renderGuidance(currentGuidance)
        }
    }

    private fun viewportX(x: Float) = preview.pivotX + (x - preview.pivotX) * preview.scaleX
    private fun viewportY(y: Float) = preview.pivotY + (y - preview.pivotY) * preview.scaleY

    private fun selectTarget(x: Float, y: Float) {
        if (preview.width <= 0 || preview.height <= 0 || zoomTransition.isBlocking || manualZoomActive) return
        handler.removeCallbacks(confirmPendingRegion)
        cloud?.reset()
        // CameraX crops preview, detector and optical flow to the same viewport, at every aspect.
        val tap = SubjectTap(x / preview.width, y / preview.height, SystemClock.uptimeMillis(), selectionVersion)
        val frame = latestDetection?.takeIf {
            tap.atMs - it.timestampMs in 0..MAX_TAP_FRAME_OFFSET_MS && it.selectionId == selectionVersion &&
                it.requestEpoch == detectionEpoch && camera?.isCurrentSession(it.cameraSessionId) == true
        }
        if (frame == null) {
            val source = tracker?.recentFrameForTap(detectionEpoch, tap.atMs)
            pendingTap = tap.copy(source = source)
            handler.postDelayed(confirmPendingRegion, TAP_DETECTOR_GRACE_MS)
            renderGuidance(currentGuidance)
            return
        }
        confirmTap(tap, frame)
    }

    private fun confirmTap(tap: SubjectTap, frame: DetectionFrame, source: GrayFrame? = null) {
        val origin = guidance.selectSubjectAt(tap.x, tap.y, frame, preview.width, preview.height)
        if (origin == null) {
            pendingTap = tap
            renderGuidance(currentGuidance)
            return
        }
        pendingTap = null
        val box = guidance.selectedBox ?: return
        if (cameraState.focusLocked) camera?.unlockFocus()
        // SubjectTap lives in the final, cropped finder. CameraX metering takes
        // local PreviewView coordinates, before its parent applies the View matrix.
        val localX = preview.pivotX + (tap.x * preview.width - preview.pivotX) / preview.scaleX
        val localY = preview.pivotY + (tap.y * preview.height - preview.pivotY) / preview.scaleY
        camera?.focus(localX, localY)
        selectedAtMs = SystemClock.uptimeMillis()
        selectionVersion++
        latestPose = null
        clearPhotographyFrames()
        seedTracking(box, frame.sensorTimestampNs, detectionEpoch, frame.cameraSessionId, source)
        unconfirmedRegionSeed = activeSeedId.takeIf { origin == TargetOrigin.USER_REGION && it != 0L }
        lastVisualUpdateMs = 0L
        lastFrameAt = SystemClock.elapsedRealtime()
        guidePresenter.selectionStarted()
        val selected = guidance.update(frame, currentZoom(), cameraState.minZoom, cameraState.maxZoom)
        if (selected.target?.label != "person") poseEnabled = false
        renderGuidance(selected)
    }

    private fun dispatchTracking(result: com.example.ai_camera.tracking.TrackingResult) {
        synchronized(trackingUiLock) {
            pendingTracking = result
            if (trackingPosted) return
            trackingPosted = true
        }
        handler.post {
            val latest = synchronized(trackingUiLock) { pendingTracking.also { pendingTracking = null; trackingPosted = false } } ?: return@post
            if (isDestroyed || diagnosticMode != 5 || !analysisActive() || latest.epoch != detectionEpoch ||
                latest.seedId != activeSeedId || camera?.isCurrentSession(latest.cameraSessionId) != true ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@post
            val terminal = latest.status == com.example.ai_camera.tracking.TrackingResult.Status.LOST
            if (!terminal && SystemClock.uptimeMillis() - latest.appUptimeMs !in 0..300) return@post
            val activeCloud = cloud
            // LK samples carry the actual zoom of their frame, even while CameraX control is settling.
            activeCloud?.observe(latest.anchor, latest.appUptimeMs)
            if (aiMode == AiMode.DEVICE) cameraB.observe(latest.anchor)
            val guidedZoom = !manualZoomActive && (cameraB.applyingZoom ||
                activeCloud?.applyingZoomSessionId == latest.cameraSessionId)
            // Keep the selected track alive across a slow lens move. UI actions and appearance
            // evidence stay gated until the camera reports the new zoom and two frames confirm it.
            if (zoomTransition.isBlocking || manualZoomActive) {
                // A verified box can keep a selected region alive even if its individual
                // landmark leaves the crop. Framing still requires the matching anchor above.
                val observed = guidedZoom && (latest.anchor != null || terminal ||
                    (cameraB.applyingZoom && latest.box != null && latest.quality >= .60f))
                if (!observed && !(activeCloud != null && terminal)) return@post
            }
            if (latest.seedId == unconfirmedRegionSeed &&
                latest.status == com.example.ai_camera.tracking.TrackingResult.Status.LOST) {
                // This failure belongs to the exact tap, even if native startup was slow.
                discardUnconfirmedRegion()
                guidePresenter.regionTrackingFailed(latest.reason == "insufficient_texture")
                renderGuidance(null)
                return@post
            }
            PipelineDiagnostics.mark(latest.frameId, "main_receive")
            PipelineDiagnostics.mark(latest.frameId, "fusion_start")
            if (terminal) {
                activeSeedId = 0L; activeSeedTrackId = null
            }
            val observedZoom = if (guidedZoom) latest.anchor?.zoomRatio ?: currentZoom() else currentZoom()
            val state = guidance.updateTracked(latest.box, latest.quality, latest.appUptimeMs,
                observedZoom, cameraState.minZoom, cameraState.maxZoom) ?: return@post
            if (latest.seedId == unconfirmedRegionSeed && state.trackingStatus == TrackingStatus.TRACKING) {
                unconfirmedRegionSeed = null
            }
            PipelineDiagnostics.mark(latest.frameId, "fusion_end")
            lastVisualUpdateMs = latest.appUptimeMs
            lastFrameAt = SystemClock.elapsedRealtime()
            overlay.selectionRegion = null
            renderGuidance(state, latest.frameId)
        }
    }

    /** Embeddings may arrive after optical flow. They can confirm identity but never move the subject backwards. */
    private fun dispatchIdentityEvidence(frame: DetectionFrame) {
        handler.post {
            if (!acceptingVisuals || isDestroyed || !analysisActive() ||
                frame.requestEpoch != detectionEpoch || frame.selectionId != selectionVersion ||
                camera?.isCurrentSession(frame.cameraSessionId) != true ||
                SystemClock.uptimeMillis() - frame.timestampMs !in 0..GuidanceEngine.MAX_IDENTITY_EVIDENCE_AGE_MS ||
                zoomTransition.isBlocking || manualZoomActive || guidance.currentTrackId == null) return@post
            if (frame.pose != null && poseEnabled) latestPose = frame.pose
            val current = currentGuidance
            val hasIdentity = frame.objects.any { it.appearance != null }
            if (hasIdentity && current?.targetOrigin == TargetOrigin.USER_OBJECT &&
                frame.timestampMs > current.observedAtMs && frame.timestampMs > lastVisualUpdateMs &&
                SystemClock.uptimeMillis() - frame.timestampMs <= MAX_RESULT_AGE_MS) {
                acceptDetection(frame)
                return@post
            }
            val state = if (hasIdentity) guidance.observeDetectionEvidence(frame) else null
            if (state != null && state.trackingStatus != TrackingStatus.TRACKING) {
                tracker?.reset()
                activeSeedId = 0L
                activeSeedTrackId = null
            }
            if (state != null || frame.pose != null) renderGuidance(state ?: currentGuidance)
        }
    }

    private fun dispatchTargetAppearance(frame: TargetAppearanceFrame) {
        handler.post {
            if (isDestroyed || diagnosticMode != 5 || !analysisActive() ||
                frame.epoch != detectionEpoch || frame.selectionId != selectionVersion ||
                camera?.isCurrentSession(frame.cameraSessionId) != true ||
                frame.trackId != guidance.currentTrackId ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
                SystemClock.uptimeMillis() - frame.timestampMs !in 0..GuidanceEngine.MAX_IDENTITY_EVIDENCE_AGE_MS ||
                (zoomTransition.isBlocking && !(cameraB.applyingZoom && !frame.wasSearching &&
                    tracker?.observedBoxAt(frame.sensorTimestampNs, activeSeedId) != null)) || manualZoomActive) return@post
            val state = guidance.observeAppearance(frame.trackId, frame.timestampMs, frame.candidates,
                currentZoom(), cameraState.minZoom, cameraState.maxZoom, nowMs = SystemClock.uptimeMillis(),
                wasSearching = frame.wasSearching, onRecoverySeed = { box ->
                    seedTracking(box, frame.sensorTimestampNs, frame.epoch, frame.cameraSessionId, frame.recoverySource)
                    PipelineDiagnostics.count("target_memory_recovered")
                })
            if (state == null) {
                targetAppearanceRequest = currentAppearanceRequest()
                return@post
            }
            if (state.trackingStatus == TrackingStatus.TRACKING && state.target != null) {
                lastVisualUpdateMs = maxOf(lastVisualUpdateMs, state.observedAtMs)
                lastFrameAt = SystemClock.elapsedRealtime()
            }
            renderGuidance(state)
        }
    }

    private fun exportDiagnostics() {
        if (!diagnosticsExporting.compareAndSet(false, true)) {
            toast("正在保存诊断，请稍候")
            return
        }
        val session = camera?.diagnosticSession(diagnosticMode) ?: org.json.JSONObject().put("mode", "A$diagnosticMode")
        detector?.detectorBackend?.let { session.put("detectorBackend", it) }
        session.put("captureId", diagnosticCaptureId)
            .put("aiEnabled", aiEnabled).put("demoScenario", 0)
            .put("captureStartedAtUptimeMs", diagnosticCaptureStartedMs)
            .put("exportedAtUptimeMs", SystemClock.uptimeMillis())
            .put("visionModels", org.json.JSONObject(latestModelDiagnostics))
            .put("filterRanking", org.json.JSONObject(ranking.diagnostics()))
        session.put("zoomConfirmation", "control completion + two new analysis frames; approximate, no per-frame zoom metadata")
            .put("zoomTransitionPending", zoomTransition.isBlocking)
        if (diagnosticMode != 0) PipelineDiagnostics.latestFrameMetadata()?.takeIf {
            it.requestEpoch == detectionEpoch && camera?.isCurrentSession(it.cameraSessionId) == true
        }?.let { frame ->
            session.put("format", frame.format)
                .put("analysisFrameSize", "${frame.width}x${frame.height}")
                .put("cropRect", "${frame.cropLeft},${frame.cropTop},${frame.cropRight},${frame.cropBottom}")
                .put("rotation", frame.rotationDegrees)
        }
        val formatTimeline = PipelineDiagnostics.snapshotCsvFormatter()
        val context = applicationContext
        diagnosticsWorker.execute {
            try {
                val directory = File(context.getExternalFilesDir(null) ?: context.filesDir, "diagnostics")
                check(directory.exists() || directory.mkdirs())
                val target = File(directory, "pipeline_baseline.csv")
                val temporary = File(directory, "pipeline_baseline.csv.tmp")
                val timeline = formatTimeline().toByteArray(Charsets.UTF_8)
                val hash = java.security.MessageDigest.getInstance("SHA-256").digest(timeline)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                session.put("pipelineSha256", hash)
                temporary.writeBytes(timeline)
                check(temporary.renameTo(target))
                // Publish the profile/capture ID last, after its matching CSV is durable.
                DeviceProfile.write(context, session)
                handler.post { if (!isDestroyed) toast("诊断已保存，可使用 ADB 导出") }
            } catch (error: Exception) {
                android.util.Log.w("AICamera", "Diagnostics export failed", error)
                handler.post { if (!isDestroyed) toast("诊断保存失败：${error.message}") }
            } finally {
                diagnosticsExporting.set(false)
            }
        }
    }

    private fun setDiagnosticMode(mode: Int) {
        if (mode !in 0..5 || cameraState.capturing) return
        if (!aiEnabled && mode > 0 && cameraState.ready) setAiMode(AiMode.DEVICE)
        if (mode == diagnosticMode) return
        // Crossing A0 rebinds the camera and invalidates its outstanding control requests.
        if ((mode == 0) != (diagnosticMode == 0)) zoomTransition.reset()
        diagnosticMode = mode
        diagnosticCaptureId = ""
        diagnosticCaptureStartedMs = 0L
        resetDetection()
        renderGuidance(null)
        detector?.setDiagnosticMode(mode)
        camera?.setAnalysisEnabled(mode != 0)
        renderFilter()
    }

    /** One posted runnable and at most one latest result; never accumulate UI work. */
    private fun dispatchLatestFrame(frame: DetectionFrame) {
        synchronized(pendingFrameLock) {
            if (pendingFrame != null) PipelineDiagnostics.count("ui_result_replaced")
            pendingFrame = frame
            PipelineDiagnostics.gauge("ui_pending", 1)
            if (frameDispatchPosted) return
            frameDispatchPosted = true
        }
        handler.post {
            val latest = synchronized(pendingFrameLock) {
                val value = pendingFrame
                pendingFrame = null
                PipelineDiagnostics.gauge("ui_pending", 0)
                frameDispatchPosted = false
                value
            } ?: return@post
            PipelineDiagnostics.mark(latest.frameId, "main_receive")
            val ageMs = SystemClock.uptimeMillis() - latest.timestampMs
            if (!isDestroyed && latest.requestEpoch == detectionEpoch && latest.selectionId == selectionVersion &&
                camera?.isCurrentSession(latest.cameraSessionId) == true &&
                ageMs in 0..MAX_RESULT_AGE_MS &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                analysisActive() && diagnosticMode >= 4) {
                val firstDetection = latestDetection == null
                latestDetection = latest
                val confirmingZoom = zoomTransition.isBlocking
                if (!zoomTransition.acceptFrame(latest.timestampMs, manualZoomActive)) {
                    PipelineDiagnostics.count("zoom_confirmation_discarded")
                    return@post
                }
                if (confirmingZoom) PipelineDiagnostics.count("zoom_confirmed_approximate")
                pendingTap?.let { tap ->
                    if (latest.timestampMs - tap.atMs in -MAX_TAP_FRAME_OFFSET_MS..MAX_TAP_FRAME_OFFSET_MS &&
                        SystemClock.uptimeMillis() - tap.atMs <= MAX_TAP_WAIT_MS) {
                        confirmTap(tap, latest)
                        return@post
                    }
                }
                // Detection is live before a tap, but a bystander must never become the subject automatically.
                if (diagnosticMode == 5 && guidance.currentTrackId == null) {
                    if (firstDetection) renderGuidance(null)
                    return@post
                }
                // An early box has no embedding. Once identity is known wait for the matching
                // evidence or current optical flow before promoting a candidate with the same label.
                if (diagnosticMode == 5 && guidance.awaitsObjectAppearance(latest)) return@post
                // A detector reports its source frame. Do not rewind a newer optical-flow observation.
                if (diagnosticMode == 5 && lastVisualUpdateMs >= latest.timestampMs && currentGuidance?.trackingQuality != null) {
                    guidance.observeDetectionEvidence(latest)?.let { evidence ->
                        renderGuidance(evidence, latest.frameId)
                        if (evidence.trackingStatus != TrackingStatus.TRACKING) {
                            tracker?.reset(); activeSeedId = 0L; activeSeedTrackId = null
                        }
                    }
                    return@post
                }
                acceptDetection(latest)
            } else {
                PipelineDiagnostics.count("ui_result_discarded")
            }
        }
    }

    private fun acceptDetection(latest: DetectionFrame) {
        lastFrameAt = SystemClock.elapsedRealtime()
        PipelineDiagnostics.mark(latest.frameId, "guidance_start")
        val result = guidance.update(latest, cameraState.zoomRatio, cameraState.minZoom, cameraState.maxZoom)
        if (diagnosticMode == 5 && result.trackingStatus == TrackingStatus.TRACKING && result.target != null &&
            result.targetOrigin != TargetOrigin.USER_REGION && result.observedAtMs == latest.timestampMs &&
            (activeSeedId == 0L || activeSeedTrackId != result.trackId) && TrackingGeometry.validBox(result.target.box)) {
            seedTracking(result.target.box, latest.sensorTimestampNs, detectionEpoch, latest.cameraSessionId)
        }
        PipelineDiagnostics.mark(latest.frameId, "guidance_end")
        renderGuidance(result, latest.frameId)
    }

    private fun seedTracking(box: NormalizedBox, sensorTimestampNs: Long, epoch: Long, session: Int,
                             recoverySource: GrayFrame? = null) {
        tracker?.reset()
        // Small pedestrians can have a valid detector box narrower than LK's minimum extent.
        // Keep their detector observations usable without submitting a seed known to fail.
        activeSeedId = if (TrackingGeometry.validBox(box))
            tracker?.seed(box, sensorTimestampNs, epoch, session, recoverySource) ?: 0L else 0L
        activeSeedTrackId = guidance.currentTrackId
    }

    private fun startCamera() {
        if (isDestroyed) return
        camera?.let { if (!cameraState.ready) it.start(); return }
        permissionHint.text = "正在打开相机"
        tracker = VisualTracker { dispatchTracking(it) }
        detector = CameraFrameAnalyzer(this, { frame ->
            if (diagnosticMode >= 4) {
                PipelineDiagnostics.mark(frame.frameId, "ui_enqueue")
                dispatchLatestFrame(frame)
            }
        }, {}, requestEpoch = { detectionEpoch }, appearancePriority = { identityTarget },
            onTargetAppearance = { dispatchTargetAppearance(it) },
            observedRegionBox = { timestamp, seed -> tracker?.observedBoxAt(timestamp, seed) },
            poseTarget = { currentGuidance.takeIf { poseEnabled && analysisActive() } },
            onIdentityEvidence = ::dispatchIdentityEvidence,
            needsMeasuredFrame = { acceptingVisuals && cloud?.wantsSample == true && currentGuidance?.trackId != null },
            onMeasuredFrame = ::offerCloudFrame,
            needsIdentityFeatures = { currentGuidance?.trackId != null || diagnosticMode == 4 },
            onUnavailable = { message -> if (!isDestroyed && analysisActive()) enterBasicGuide(message) },
            onVisualFrame = { bitmap, frame, features ->
            val epoch = frame.requestEpoch
            val session = frame.cameraSessionId
            val selection = frame.selectionId
            if (acceptingVisuals && analysisActive() && epoch == detectionEpoch && selection == selectionVersion) {
                val state = cameraState
                val subject = currentGuidance
                if ((aiMode == AiMode.CLOUD && subject?.trackId != null) || cameraUi.wantsFilterSamples) {
                    dispatchLiveThumbnail(bitmap, features.timestampMs, epoch, session, selection)
                }
                // Establish the selected identity before aesthetic ranking competes for CPU.
                if (aiMode == AiMode.DEVICE && subject?.trackId != null && subject.trackingStatus == TrackingStatus.TRACKING &&
                    subject.identityUncertainty == null && features.timestampMs - selectedAtMs >= 900L) {
                    if (state.ready && !state.macroEnabled && !manualZoomActive && !zoomSettling) {
                        val anchor = if (activeSeedTrackId == subject.trackId)
                            tracker?.observedAnchorAt(frame.sensorTimestampNs, activeSeedId) else null
                        if (anchor != null) cameraB.offer(bitmap, frame, subject, anchor, state.maxZoom,
                            state.captureViewportShortSide ?: minOf(bitmap.width, bitmap.height))
                    }
                    // Give the one-shot crop/film comparison time to finish alongside tracking.
                    if (!cameraB.isAnalyzing(selection)) {
                        photography?.submit(bitmap, frame.objects, features, features.timestampMs, epoch, session, selection,
                            PhotographyContext(subject, state.zoomRatio, state.minZoom, state.maxZoom, false))
                    }
                }
            }
        })
        detector?.setEnabled(analysisActive())
        detector?.setFrontFacing(cameraState.isFrontFacing)
        detector?.setDiagnosticMode(diagnosticMode)
        camera = CameraEngine(this, this, preview, { state ->
            if (!isDestroyed) renderCamera(state)
        }, { message ->
            if (!isDestroyed) {
                toast(message)
                if (!cameraState.ready) { permissionHint.text = message; permissionHint.visibility = View.VISIBLE }
            }
        }, interactiveLake = interactiveLake, onRendererStatus = { renderer, error ->
            filters.setRendererState(renderer, error)
            cameraUi.updateFilter(filters.currentState(), filterAnalysisAvailable())
        }).also { engine ->
            engine.setAnalyzer(frameIngress) { image, sessionId ->
                val epoch = detectionEpoch
                val selection = selectionVersion
                val now = SystemClock.uptimeMillis()
                if (diagnosticMode != 5) {
                    imageDispatcher.submit(image, sessionId, epoch, selection)
                } else try {
                    if (analysisActive()) {
                        val shouldDetect = now - lastDetectionInputMs >= CameraFrameAnalyzer.LIVE_DETECTION_INTERVAL_MS
                        val appearance = targetAppearanceRequest
                        var recoverySource: GrayFrame? = null
                        if (now - lastTrackingInputMs >= 40L || shouldDetect) {
                            lastTrackingInputMs = now
                            val flowFrameId = PipelineDiagnostics.beginFrame(image.imageInfo.timestamp)
                            PipelineDiagnostics.mark(flowFrameId, "tracking_ingress")
                            val gray = GrayFrame.copyFrom(image, cameraState.isFrontFacing, epoch, sessionId, now, frameId = flowFrameId,
                                zoomRatio = engine.frameZoom(image.imageInfo.timestamp, cameraState))
                            tracker?.submit(gray)
                            if (shouldDetect && appearance?.searching == true) recoverySource = gray
                        }
                        if (shouldDetect) {
                            lastDetectionInputMs = now
                            imageDispatcher.submit(DetachedRgbaImage.copyFrom(image, now, appearance, detectionBuffers,
                                recoverySource), sessionId, epoch, selection)
                        }
                        if (aiMode == AiMode.DEVICE) sampleDeviceFilters(image, now, epoch, sessionId, selection)
                    } else if (acceptingVisuals && cameraUi.wantsFilterSamples && now - lastFilterSample >= 650L) {
                        lastFilterSample = now
                        val imageSample = RawFilmThumbnail.copyFrom(image, cameraState.isFrontFacing)
                        try {
                            dispatchLiveThumbnail(imageSample, now, epoch, sessionId, selection, manual = true)
                        } finally { imageSample.recycle() }
                    }
                } catch (error: Exception) {
                    android.util.Log.w("AICamera", "Frame copy unavailable", error)
                } catch (_: OutOfMemoryError) {
                    handler.post {
                        if (!isDestroyed && epoch == detectionEpoch && analysisActive()) {
                            enterBasicGuide("内存不足，已切换到基础构图")
                        }
                    }
                } finally { image.close() }
            }
            engine.setMirrorSelfie(photoPrefs.getBoolean("mirror", false))
            engine.setWatermark(photoPrefs.getBoolean("watermark", false))
            restoredControls?.let(engine::restoreControls)
            restoredControls = null
            engine.setMotionEnabled(motionEnabled)
            engine.setPhotoLook(photoLook)
            engine.setAnalysisEnabled(diagnosticMode != 0)
            engine.applyPreviewFilter(filters.currentState().recipe)
            preview.post { if (!isDestroyed) engine.start() }
        }
    }

    private fun renderCamera(state: CameraState) {
        val wasReady = cameraState.ready
        val previousLens = cameraState.activePhysicalCamera
        val changedLens = previousLens != null && state.activePhysicalCamera != null &&
            previousLens != state.activePhysicalCamera
        val plannedZoomSession = cloud?.applyingZoomSessionId
        val plannedLensChange = changedLens && plannedZoomSession != null &&
            cameraState.isFrontFacing == state.isFrontFacing && camera?.isCurrentSession(plannedZoomSession) == true
        val previousZoom = cameraState.zoomRatio
        val onlyZoomChanged = state.zoomRatio != previousZoom && state.copy(zoomRatio = previousZoom) == cameraState
        val zoomChanged = kotlin.math.abs(state.zoomRatio - previousZoom) > .001f
        cameraState = state
        if (zoomChanged && analysisActive()) {
            zoomTransition.onZoomReported(SystemClock.uptimeMillis())
            // In a guided device move, LK supplies measured boxes from the actual lens
            // exposures. Reprojecting those a second time erases the appearance history.
            val projected = if ((cameraB.calibrated || cameraB.applyingZoom) && activeSeedId != 0L) currentGuidance
                else guidance.onZoomChanged(previousZoom, state.zoomRatio)
            if (cloud != null || cameraB.calibrated || cameraB.applyingZoom) renderGuidance(projected) else invalidateForZoom(projected)
        }
        if (onlyZoomChanged) {
            updateZoomUi()
            return
        }
        // A physical camera may change during a logical CameraX zoom. Accept its geometry
        // only after the same track and background pass CloudCropGeometry's verification.
        if (changedLens && cloud != null && cloud?.calibrated != true && !plannedLensChange) relockTarget()
        if (state.isFrontFacing != lastFrontFacing) {
            zoomTransition.reset()
            lastFrontFacing = state.isFrontFacing
            detector?.setFrontFacing(state.isFrontFacing)
            updateAiOptions()
            if (aiEnabled && !lensSupportsGuidance()) setAiMode(null)
            else {
                resetDetection()
                detector?.setEnabled(analysisActive())
                renderFilter()
                renderGuidance(null)
            }
        }
        if (wasReady && !state.ready) {
            sequence.cancel()
            relockTarget()
            zoomTransition.reset()
        }
        permissionHint.visibility = if (state.ready) View.GONE else View.VISIBLE
        exposure.max = state.exposureMax - state.exposureMin
        exposure.progress = state.exposureIndex - state.exposureMin
        exposure.isEnabled = state.ready && state.exposureMax > state.exposureMin
        exposureLabel.text = String.format(Locale.US, "%+.1f EV", state.exposureIndex * state.exposureStepEv)
        cameraUi.updateExposure(state.exposureIndex * state.exposureStepEv)
        cameraUi.updateHardware(state)
        if (!wasReady && state.ready) resumeTeamCloudIfReady()
        renderShutter()
        if (state.canRetrySave) handler.post(::offerSaveRecovery)
        if (state.ready && !state.analysisAvailable && analysisActive() && diagnosticMode == 5) {
            enterBasicGuide("当前镜头无法同时运行主体识别，已切换基础九宫格")
        }
        updateZoomUi()
    }

    private fun renderGuidance(raw: GuidanceState?, frameId: Long = 0L) {
        val now = SystemClock.uptimeMillis()
        val settling = zoomTransition.isBlocking || manualZoomActive
        zoomSettling = zoomTransition.isBlocking
        val native = if (cloud != null) raw else compositionController.reduce(raw, compositionAdvice, now, settling || aiPaused || basicGuide,
            keepSubjectPlacement = aiMode == AiMode.DEVICE)
        val value = native
        val deviceGuide = if (aiMode == AiMode.DEVICE && !settling && analysisActive())
            cameraB.present(raw, selectionVersion, currentZoom(), now) else null
        currentGuidance = raw
        identityTarget = guidance.identityTarget
        // Start learning the selected patch after optical flow confirms the initial tap has features.
        targetAppearanceRequest = currentAppearanceRequest()
        if (overlay.diagnosticFrameId != 0L) PipelineDiagnostics.count("overlay_result_replaced_before_draw")
        overlay.diagnosticFrameId = frameId
        overlay.state = value
        overlay.levelDegrees = rollDegrees
        val guide = if (pendingTap != null && analysisActive()) {
            GuidancePresentation(GuideVisualPhase.ANALYZING, message = "正在识别点选位置")
        } else if (cloud != null && analysisActive() && (cloud?.calibrated == true || raw != null && guidance.currentTrackId != null)) {
            checkNotNull(cloud).present(raw, now, currentZoom(), settling)
        } else if (deviceGuide != null) deviceGuide
        else guidePresenter.present(value, compositionAdvice, now,
            zoomBlocked = settling, aiEnabled = aiEnabled && lensSupportsGuidance(),
            rollDegrees = rollDegrees, paused = aiPaused, basic = basicGuide,
            pose = latestPose.takeIf { poseEnabled }, keepSubjectPlacement = aiMode == AiMode.DEVICE)
        val group = if (deviceGuide?.phase == GuideVisualPhase.ALIGNED)
            cameraB.composition(raw, selectionVersion, currentZoom()) else null
        val reviewLooks = (group?.optJSONArray("looks")?.length() ?: 0) > 1
        val waitingForDevicePlan = aiMode == AiMode.DEVICE && deviceGuide == null && analysisActive() &&
            !cameraState.macroEnabled && !cameraB.coolingDown()
        val presentation = if (waitingForDevicePlan && guide.phase in setOf(GuideVisualPhase.ZOOM,
                GuideVisualPhase.LEVEL, GuideVisualPhase.ALIGN, GuideVisualPhase.ALIGNED, GuideVisualPhase.HOLD_STILL)) {
            val message = when {
                cameraB.isAnalyzing(selectionVersion) -> "正在比较取景范围，可直接拍摄"
                now - selectedAtMs > 5000L -> "正在确认主体位置，可重新点选或直接拍摄"
                else -> "正在确认构图参考帧"
            }
            GuidancePresentation(GuideVisualPhase.ANALYZING, subjectBox = raw?.target?.box, message = message)
        } else if (deviceGuide?.phase == GuideVisualPhase.ALIGNED && group == null && cameraB.isAnalyzing(selectionVersion)) {
            guide.copy(message = "取景已对齐，正在比较滤镜，可直接拍摄")
        } else if (reviewLooks && guide.phase == GuideVisualPhase.ALIGNED) {
            guide.copy(message = "已对齐，可拍摄并试选滤镜")
        } else guide
        cameraUi.updatePose(poseEnabled, analysisActive() && raw?.target?.label == "person" &&
            raw.trackingStatus == TrackingStatus.TRACKING && raw.targetOrigin == TargetOrigin.USER_OBJECT)
        val canApply = presentation.phase == GuideVisualPhase.ZOOM && presentation.recommendedZoom != null &&
            (value != null || cameraB.calibrated || cloud?.calibrated == true) && cameraState.ready && !sequence.active
        cameraUi.recommendedZoom = presentation.recommendedZoom ?: currentZoom()
        displayedDeviceZoom = canApply && deviceGuide?.phase == GuideVisualPhase.ZOOM
        applyZoom.isEnabled = canApply
        updateDeviceLookRequest(presentation, raw, group, now)
        val instruction = if (interactiveLake != null && !cameraState.isFrontFacing && presentation.phase == GuideVisualPhase.ALIGN &&
            presentation.destination?.let { kotlin.math.hypot(it.x - .5f, it.y - .5f) > .02f } == true)
            presentation.copy(message = "拖动取景，将彩环对准中央白点") else presentation
        cameraUi.updateGuidancePresentation(instruction, canApply, reviewLooks)
    }

    private fun updateDeviceLookRequest(p: GuidancePresentation, subject: GuidanceState?, group: org.json.JSONObject?, now: Long) {
        val track = subject?.trackId
        val previous = deviceLookRequest
        val aligned = aiMode == AiMode.DEVICE && (group != null || !cameraB.isAnalyzing(selectionVersion)) &&
            filterAnalysisAvailable() && p.phase == GuideVisualPhase.ALIGNED &&
            !p.uncertain && track != null && subject.trackingStatus == TrackingStatus.TRACKING &&
            subject.identityUncertainty == null && subject.hasRecentObservation(now) && pendingTap == null &&
            !manualZoomActive && !zoomTransition.isBlocking
        if (aligned && previous != null && previous.epoch == detectionEpoch && previous.selection == selectionVersion &&
            previous.track == track && previous.group === group && previous.style == photoLook &&
            kotlin.math.abs(previous.zoom / currentZoom() - 1f) <= .015f) return
        if (previous != null) {
            filters.clearAlignedLooks()
            appliedScene = null
            renderFilter()
        }
        deviceLookRequest = if (aligned) DeviceLookRequest(detectionEpoch, selectionVersion, checkNotNull(track),
            currentZoom(), group, photoLook, now) else null
    }

    private fun lensSupportsGuidance() = aiMode == AiMode.CLOUD || !cameraState.isFrontFacing

    private fun updateAiOptions() = cameraUi.updateAiOptions(!cameraState.isFrontFacing, cloudSession != null)

    private fun analysisActive() = aiEnabled && !aiPaused && !basicGuide && lensSupportsGuidance()

    private fun offerCloudFrame(bitmap: Bitmap, frame: DetectionFrame, scene: SceneFeatures): Boolean {
        val session = cloud ?: return false
        if (!session.wantsSample || !acceptingVisuals || !analysisActive() || manualZoomActive || zoomSettling ||
            frame.requestEpoch != detectionEpoch || frame.selectionId != selectionVersion ||
            frame.timestampMs - selectedAtMs < 900L || SystemClock.uptimeMillis() - frame.timestampMs !in 0..1500L) return false
        val subject = currentGuidance ?: return false
        val track = subject.trackId ?: return false
        val target = subject.target ?: return false
        if (subject.trackingStatus != TrackingStatus.TRACKING || subject.identityUncertainty != null ||
            activeSeedTrackId != track) return false
        val seed = activeSeedId
        val anchor = tracker?.observedAnchorAt(frame.sensorTimestampNs, seed) ?: return false
        val box = anchor.box
        session.offer(bitmap, frame, anchor, box, track, target.label, cameraState, scene, photoLook, subject.targetOrigin)
        return true
    }

    private fun setCloudLooks(looks: List<SelectedLook>) {
        cloudLooks = looks
        val now = SystemClock.uptimeMillis()
        if (looks.isEmpty()) filters.clearAlignedLooks()
        else filters.publishAlignedLooks(looks.mapIndexed { index, look ->
            FilterRecommendation(look.recipe.presetId, 1f - index * .1f, if (look.automatic) 1f else 0f,
                if (look.automatic) "cloud" else "cloud_original",
                reasonText = look.reason, createdAtMs = now, strength = look.recipe.intensity)
        })
        renderFilter()
    }

    private fun currentAppearanceRequest() = if (unconfirmedRegionSeed == null)
        guidance.appearanceRequest()?.copy(flowSeedId = activeSeedId) else null

    private fun prepareDeviceAnalysis() {
        if (photography == null) photography = PhotographyPipeline(this, ranking,
            slowAssessmentCooldownMs = 2000L, onResult = ::dispatchPhotography)
    }

    private fun bindCloudBackend() {
        cloudSession?.close()
        val url = CloudBackendSettings.url(this)
        boundCloudUrl = url
        cloudSession = if (url.isBlank()) null else CloudCameraSession(this, url, { frame, track ->
            aiMode == AiMode.CLOUD && acceptingVisuals && analysisActive() && !isDestroyed && frame.requestEpoch == detectionEpoch &&
                frame.selectionId == selectionVersion && camera?.isCurrentSession(frame.cameraSessionId) == true &&
                guidance.currentTrackId == track && !manualZoomActive && !zoomTransition.isBlocking && pendingTap == null
        }, { renderGuidance(currentGuidance) }, ::setCloudLooks, ::openTeamCloudLogin)
    }

    private fun requestCloudMode() {
        if (cloudSession == null) {
            AlertDialog.Builder(this).setTitle("连接云服务")
                .setItems(arrayOf("团队后台（相机账号）", "独立 AI 服务")) { _, choice ->
                    if (choice == 0) openTeamCloudLogin()
                    else CloudBackendSettings.show(this) {
                        bindCloudBackend()
                        updateAiOptions()
                        if (cloudSession != null) requestCloudMode()
                    }
                }.setNegativeButton("取消", null).show()
            return
        }
        val address = boundCloudUrl
        if (address != TeamAccountStore.address(this)) {
            setAiMode(AiMode.CLOUD)
            return
        }
        if (cloudAccessCheck?.isActive == true) return
        val api = GalleryApi(this)
        toast("正在连接团队服务…")
        cloudAccessCheck = lifecycleScope.launch {
            val access = withContext(Dispatchers.IO) { runCatching { api.checkCloudAccess(address) } }
            if (!acceptingVisuals || boundCloudUrl != address || api.baseUrl != address || !cameraState.ready) return@launch
            cloudAccessCheck = null
            access.onSuccess { user ->
                cloudSession?.teamUserId = user?.id
                setAiMode(AiMode.CLOUD)
            }.onFailure { error ->
                if (error is GalleryException && error.status == 401) openTeamCloudLogin()
                else toast((error as? GalleryException)?.message ?: CloudBackendSettings.failureMessage(error, address, "连接云服务"))
            }
        }
    }

    private fun openTeamCloudLogin() {
        if (aiMode == AiMode.CLOUD) setAiMode(null)
        teamCloudLogin.launch(GalleryActivity.teamCloudLogin(this))
    }

    private fun resumeTeamCloudIfReady() {
        if (!resumeTeamCloud || !acceptingVisuals || !cameraState.ready) return
        resumeTeamCloud = false
        if (boundCloudUrl != TeamAccountStore.address(this)) return
        val user = TeamAccountStore.current(this)?.user ?: return
        if (user.cloudEnabled) {
            cloudSession?.teamUserId = user.id
            setAiMode(AiMode.CLOUD)
        } else toast("团队云已停用，可继续使用本机拍照")
    }

    private fun setAiMode(mode: AiMode?) {
        cloudAccessCheck?.cancel()
        if (mode == aiMode || (mode != null && !cameraState.ready) ||
            (mode == AiMode.DEVICE && cameraState.isFrontFacing) || (mode == AiMode.CLOUD && cloudSession == null)) return
        if (mode != AiMode.CLOUD) cloudSession?.teamUserId = null
        if (mode == AiMode.DEVICE) prepareDeviceAnalysis()
        aiMode = mode
        if (mode == null) camera?.resetLakeView()
        aiPaused = false
        basicGuide = aiEnabled && !cameraState.analysisAvailable
        cameraUi.updateAi(aiEnabled && lensSupportsGuidance(), aiMode == AiMode.CLOUD)
        cameraUi.updateAiPaused(false)
        detector?.setEnabled(analysisActive())
        relockTarget()
        renderFilter()
    }

    private fun togglePause() {
        if (!aiEnabled) return
        if (unconfirmedRegionSeed != null) discardUnconfirmedRegion()
        aiPaused = !aiPaused
        if (aiPaused) currentGuidance = guidance.interruptSelection(SystemClock.uptimeMillis())
        cameraUi.updateAiPaused(aiPaused)
        detector?.setEnabled(analysisActive())
        // Invalidate outstanding work while retaining only the selected identity for reacquisition.
        detectionEpoch++
        pendingTap = null
        latestDetection = null
        latestPose = null
        lastFrameAt = 0
        clearPhotographyFrames()
        tracker?.reset()
        activeSeedId = 0L
        activeSeedTrackId = null
        renderGuidance(currentGuidance)
        renderFilter()
    }

    private fun toggleBasicGuide() {
        if (!aiEnabled) return
        if (!basicGuide) { enterBasicGuide(null); return }
        if (!cameraState.analysisAvailable) {
            toast("当前镜头仅支持基础构图，仍可正常拍摄")
            return
        }
        aiPaused = false
        basicGuide = false
        cameraUi.updateAiPaused(false)
        detector?.setEnabled(analysisActive())
        relockTarget()
        renderFilter()
    }

    private fun enterBasicGuide(reason: String?) {
        basicGuide = true
        aiPaused = false
        cameraUi.updateAiPaused(false)
        detector?.setEnabled(false)
        relockTarget()
        renderFilter()
        reason?.let(::toast)
    }

    private fun resetDetection(resetZoom: Boolean = true) {
        poseEnabled = false
        selectionVersion++
        detectionEpoch++
        clearPhotographyFrames()
        detector?.reset()
        guidance.reset()
        guidePresenter.reset()
        unconfirmedRegionSeed = null
        tracker?.reset(); activeSeedId = 0L; activeSeedTrackId = null; lastVisualUpdateMs = 0L
        pendingTap = null
        latestDetection = null
        latestPose = null
        if (::overlay.isInitialized) {
            overlay.selectionRegion = null; overlay.framingWindow = null; overlay.detectionBoxes = emptyList()
        }
        lastFrameAt = 0
        if (resetZoom) {
            // A selection/AI reset does not cancel a same-camera setZoomRatio future.
            if (!zoomTransition.isRequestPending) zoomTransition.reset()
            manualZoomActive = false
        }
    }

    private fun invalidateForZoom(cached: GuidanceState? = currentGuidance) {
        pendingTap = null
        val hasProvisionalRegion = unconfirmedRegionSeed != null
        if (hasProvisionalRegion) discardUnconfirmedRegion()
        val state = if (hasProvisionalRegion) null else if (activeSeedId != 0L &&
            cached?.targetOrigin == TargetOrigin.USER_REGION && cached.targetMemoryReady)
            guidance.interruptSelection(SystemClock.uptimeMillis()) else cached
        tracker?.reset()
        activeSeedId = 0L
        activeSeedTrackId = null
        // A zoom transition invalidates image results, never the identity of the locked subject.
        clearPhotographyFrames()
        detectionEpoch++
        detector?.reset()
        if (state != null && state.trackingStatus != TrackingStatus.SEARCHING) lastFrameAt = SystemClock.elapsedRealtime()
        renderGuidance(state?.let { value ->
            value.copy(
                phase = GuidancePhase.SEARCHING,
                trackingStatus = when (value.trackingStatus) {
                    TrackingStatus.SEARCHING -> TrackingStatus.SEARCHING
                    TrackingStatus.LOST -> TrackingStatus.LOST
                    else -> TrackingStatus.RECOVERING
                },
                horizontal = null, vertical = null,
                currentZoom = cameraState.zoomRatio,
                recommendedZoom = cameraState.zoomRatio,
                targetFrame = null,
                compositionAnalysis = null,
            )
        })
    }

    private fun discardUnconfirmedRegion() {
        unconfirmedRegionSeed = null
        activeSeedId = 0L
        activeSeedTrackId = null
        selectionVersion++
        guidance.reset()
        currentGuidance = null
        lastFrameAt = 0L
        guidePresenter.reset()
    }

    private fun currentZoom() = cameraState.zoomRatio

    private fun changeZoom(ratio: Float, guided: Boolean = false) {
        val activeCamera = camera ?: return
        if (!canShoot() || !ratio.isFinite()) return
        val bounded = ratio.coerceIn(cameraState.minZoom, cameraState.maxZoom)
        if (kotlin.math.abs(bounded - currentZoom()) < .001f) return
        if (!analysisActive()) { activeCamera.setZoom(bounded); return }
        if (cloud != null && guided && (cloud?.expectsZoom != true || ratio !in cameraState.minZoom..cameraState.maxZoom)) return
        val deviceAttempt = if (aiMode == AiMode.DEVICE && guided)
            cameraB.requestZoom(currentGuidance, selectionVersion, currentZoom(), bounded) else null
        if (deviceAttempt == false || (guided && displayedDeviceZoom && deviceAttempt == null)) {
            renderGuidance(currentGuidance); return
        }
        val request = zoomTransition.beginRequest()
        val cloudAtRequest = cloud
        val guidedAttempt = cloudAtRequest?.takeIf { guided }?.onZoomRequested()
        if (cloud != null) {
            if (!guided && cloud?.calibrated != true) cloud?.reset()
            renderGuidance(currentGuidance)
        } else if (deviceAttempt == true || cameraB.calibrated) renderGuidance(currentGuidance)
        else invalidateForZoom()
        if (guidedAttempt != null) handler.postDelayed({
            val completedZoom = currentZoom().takeUnless { zoomTransition.isRequestPending }
            if (cloud === cloudAtRequest && cloudAtRequest.onZoomTimeout(guidedAttempt, completedZoom)) {
                zoomTransition.reset()
                PipelineDiagnostics.count("cloud_zoom_confirmation_timeout")
                renderGuidance(currentGuidance)
            }
        }, CloudCameraSession.ZOOM_TIMEOUT_MS)
        activeCamera.setZoom(bounded, guided = guided) { success ->
            if (zoomTransition.completeRequest(request, SystemClock.uptimeMillis(), success)) {
                if (!success && deviceAttempt == true) cameraB.zoomFailed()
                if (!success && guidedAttempt != null && cloud === cloudAtRequest) {
                    cloudAtRequest.onZoomFailed(guidedAttempt)
                }
                PipelineDiagnostics.count(if (success) "zoom_control_completed" else "zoom_control_failed")
                renderGuidance(currentGuidance)
            }
        }
    }

    private fun updateZoomUi() {
        val min = cameraState.minZoom
        val max = cameraState.maxZoom
        zoomLabel.text = formatZoom(currentZoom())
        zoom.isEnabled = cameraState.ready && max > min
        if (!zoom.isPressed) zoom.progress = if (max > min) ((currentZoom() - min) / (max - min) * zoom.max).toInt().coerceIn(0, zoom.max) else 0
        cameraUi.updateZoom(currentZoom(), min, max, zoom.isEnabled)
    }

    private fun finderReady() = cameraState.ready && cameraUi.matchesSelectedRatio && camera?.hasCurrentViewport == true
    private fun canShoot() = finderReady() && !cameraState.capturing && !cameraState.canRetrySave && !sequence.active

    private fun pressShutter() {
        if (sequence.cancellable) {
            pendingReview = null
            sequence.cancel()
        } else if (canShoot()) {
            pendingReview = null
            sequence.start(timerSeconds, intervalShots)
        }
    }

    private fun readyCloudLooks() = cloudLooks.takeIf {
        aiMode == AiMode.CLOUD && overlay.presentation?.phase == GuideVisualPhase.ALIGNED &&
            currentGuidance?.hasRecentObservation(SystemClock.uptimeMillis()) == true &&
            !zoomTransition.isBlocking && pendingTap == null
    }.orEmpty()

    private fun reviewIntent(bGroup: org.json.JSONObject?, readyCloudLooks: List<SelectedLook>, captured: FilterRecipe): Intent {
        val state = filters.currentState()
        val deviceLooks = if (aiMode == AiMode.DEVICE)
            state.recommendations.map { state.recipeFor(it.presetId, LookCatalog.definition(it.presetId).defaultStrength) } else emptyList()
        val first = state.recommendations.firstOrNull().takeIf { deviceLooks.isNotEmpty() }
        return Intent(this, ShotReviewActivity::class.java).apply {
            if (deviceLooks.none { it.presetId.isFilmStock }) bGroup?.let { ShotReviewActivity.attachCameraBLooks(this, it) }
            if (readyCloudLooks.isNotEmpty()) {
                putStringArrayListExtra("cloud_ranks", ArrayList(readyCloudLooks.map { it.recipe.presetId.name }))
                putExtra("cloud_strengths", readyCloudLooks.map { it.recipe.intensity }.toFloatArray())
                putExtra("cloud_plan_id", overlay.presentation?.filterPlanId)
                putExtra("cloud_renderer_version", CloudFilterTrials.RENDERER_VERSION)
                putExtra("cloud_original_fallback", readyCloudLooks.none { it.automatic })
            }
            putExtra("capture_recipe", captured.toShotRecipe().toString())
            val offered = if (readyCloudLooks.isNotEmpty()) readyCloudLooks.map { it.recipe } else deviceLooks
            putExtra("rank_recipes", org.json.JSONArray(offered.map { it.toShotRecipe() }).toString())
            putExtra("capture_strength", captured.intensity)
            putExtra("capture_color_matrix", captured.useColorMatrix)
            putStringArrayListExtra("ranks", ArrayList(deviceLooks.map { it.presetId.name }))
            putExtra("rank_strengths", deviceLooks.map { it.intensity }.toFloatArray())
            putExtra("rank_color_matrices", deviceLooks.map { it.useColorMatrix }.toBooleanArray())
            putExtra("reason", readyCloudLooks.firstOrNull()?.reason ?: first?.let { it.reasonText.ifBlank { getString(com.example.ai_camera.ui.filterReasonResource(it.reasonCode)) } }
                ?: bGroup?.optString("reason").orEmpty())
            putExtra("capture_filter", captured.presetId.name)
            putExtra("capture_filter_locked", state.userLocked)
            putExtra("portrait_subject", currentGuidance?.target?.label.equals("person", ignoreCase = true))
            putExtra("classic", photoLook.classic)
            putExtra("beauty", photoLook.beauty)
            putExtra("watermark", cameraState.watermarkEnabled)
            putExtra("format", cameraState.photoFormat.name)
            putExtra("meta", "刚刚 · $photoRatio · " + formatZoom(currentZoom()))
        }
    }

    private fun renderShutter() {
        val state = cameraState
        val busy = state.capturing || state.canRetrySave || sequence.active
        val ready = finderReady()
        cameraUi.updateCameraAvailability(ready, state.isFrontFacing, busy)
        cameraUi.updateCountdown(sequence.remainingSeconds)
        cameraUi.updateBurstProgress(if (sequence.burst) sequence.saved else null)
        shutter.isEnabled = ready && (!busy || sequence.cancellable)
        shutter.alpha = if (shutter.isEnabled) 1f else .5f
    }

    private fun capturePhoto(done: (Boolean) -> Unit) {
        val engine = camera
        if (engine == null || !finderReady() || cameraState.capturing || !acceptingVisuals) {
            done(false)
            return
        }
        val frozen = filters.freezeForCapture()
        val cloudRecommendations = readyCloudLooks()
        if (!sequence.burst && analysisActive()) {
            val bGroup = if (!zoomTransition.isBlocking && !manualZoomActive && pendingTap == null) {
                if (aiMode == AiMode.DEVICE) cameraB.composition(currentGuidance, selectionVersion, currentZoom()) else null
            } else null
            pendingReview = reviewIntent(bGroup, cloudRecommendations, frozen)
        }
        val features = latestRankingFeatures?.takeIf { SystemClock.uptimeMillis() - it.timestampMs in 0..1500L }
        val considered = comparedFilters.toSet()
        val canLearn = filters.currentState().userLocked && considered.size >= 2 &&
            SystemClock.uptimeMillis() - preferenceChoiceTimestampMs in 0..15000L &&
            features != null && preferenceSelectionFeatures?.let { prior ->
                com.example.ai_camera.ai.runtime.RuntimeStatistics.cosine(prior.values.copyOf(32),
                    features.values.copyOf(32)) >= .95
            } == true
        val multiple = sequence.burst
        engine.capture(frozen) { result ->
            val styleSaved = if (frozen.isNoOp) result.originalSaved else result.filteredSaved
            if (styleSaved && canLearn) ranking.observeCapture(features, frozen.presetId, considered)
            comparedFilters.clear()
            result.preferredUri?.let(::showCapturedThumbnail)
            done(result.originalSaved)
            if (!sequence.active && analysisActive() && guidance.currentTrackId != null) {
                guidePresenter.selectionStarted()
                renderGuidance(currentGuidance)
            }
            if (multiple && sequence.active && result.warning == null) return@capture
            notifySaved(result)
        }
    }

    private fun openTab(tab: String) {
        if (tab == "camera") { afterCaptureTab = null; return }
        sequence.cancel()
        if (cameraState.capturing) {
            afterCaptureTab = tab
            return
        }
        if (acceptingVisuals) {
            if (cameraUi.settingsOpen) cameraUi.closeTool()
            acceptingVisuals = false
            startActivity(Intent(this, GalleryActivity::class.java).putExtra("tab", tab))
        }
    }

    private fun notifySaved(result: PhotoSaveResult<Uri>) {
        val nextTab = afterCaptureTab
        afterCaptureTab = null
        val review = pendingReview
        if (result.originalUri != null && review != null) {
            pendingReview = null
            if (acceptingVisuals && !isFinishing && !isDestroyed) {
                review.data = result.originalUri
                review.putExtra("captured", result.preferredUri.toString())
                if (result.isPartialSuccess) {
                    review.putExtra("capture_filter", FilterPresetId.NATURAL.name)
                    review.removeExtra("capture_recipe")
                    toast(getString(R.string.filter_saved_partial))
                }
                latestReview = Intent(review)
                if (nextTab != null) openTab(nextTab) else reviewShot.launch(review)
                return
            }
        }
        if (nextTab != null && result.originalSaved) {
            openTab(nextTab)
            return
        }
        if (!result.originalSaved && cameraState.canRetrySave) {
            offerSaveRecovery()
            return
        }
        if (result.warning == com.example.ai_camera.camera.PhotoSaveWarning.MOTION_UNAVAILABLE && acceptingVisuals) {
            toast("已保存照片，本次动态片段不可用")
            return
        }
        if (acceptingVisuals) toast(getString(when {
            !result.originalSaved -> R.string.filter_save_failed
            result.filteredSaved -> R.string.filter_saved_both
            result.warning != null -> R.string.filter_saved_partial
            else -> R.string.filter_saved_original
        }))
    }

    private fun offerSaveRecovery() {
        if (!acceptingVisuals || isFinishing || isDestroyed || saveDialog != null ||
            !cameraState.canRetrySave || cameraState.capturing) return
        val engine = camera ?: return
        saveDialog = AlertDialog.Builder(this).setTitle("照片暂未保存")
            .setMessage("刚拍的画面已保留。可以释放存储空间后重试保存。")
            .setCancelable(false)
            .setNegativeButton("放弃这张") { _, _ -> pendingReview = null; engine.discardPendingSave() }
            .setPositiveButton("重试保存") { _, _ ->
                engine.retrySave { result ->
                    result.preferredUri?.let(::showCapturedThumbnail)
                    handler.post { if (!isDestroyed) notifySaved(result) }
                }
            }.create().also { dialog ->
                dialog.setOnDismissListener { saveDialog = null }
                dialog.show()
            }
    }

    private fun filterAnalysisAvailable() = analysisActive() && diagnosticMode >= 4

    private fun sampleDeviceFilters(image: androidx.camera.core.ImageProxy, now: Long, epoch: Long, session: Int, selection: Long) {
        if (!acceptingVisuals || manualZoomActive || zoomSettling ||
            now - lastDeviceSceneMs < SceneFeatureExtractor.SAMPLE_INTERVAL_MS) return
        val request = deviceLookRequest ?: return
        val subject = currentGuidance ?: return
        val target = subject.target ?: return
        val frameZoom = camera?.frameZoom(image.imageInfo.timestamp, cameraState) ?: return
        if (kotlin.math.abs(frameZoom / request.zoom - 1f) > .015f ||
            request.epoch != epoch || request.selection != selection || request.track != subject.trackId ||
            now <= request.startedAt || subject.trackingStatus != TrackingStatus.TRACKING || subject.identityUncertainty != null ||
            !subject.hasRecentObservation(now)) return
        lastDeviceSceneMs = now
        if (deviceSceneEpoch != epoch) {
            deviceSceneEpoch = epoch
            deviceSceneExtractor = SceneFeatureExtractor()
        }
        val sample = RawFilmThumbnail.copyFrom(image, cameraState.isFrontFacing, maxEdge = 128)
        try {
            val scene = deviceSceneExtractor.extract(sample, now, listOf(target), SceneMode.SUBJECT, selection, session)
            if (scene?.deviceStable == true) {
                val rules = sceneFilterRanking.recommend(scene, limit = LookCatalog.presets.size)
                val prior = learnedLooks?.takeIf { it.track == request.track && it.epoch == epoch && it.selection == selection &&
                    kotlin.math.abs(it.zoom / request.zoom - 1f) <= .015f &&
                    now - (it.ranked.firstOrNull()?.createdAtMs ?: -2501L) in 0..2500L }?.ranked.orEmpty()
                val ranked = when {
                    rules.size == 1 -> rules
                    request.trials.isNotEmpty() -> request.trials
                    prior.firstOrNull()?.reasonCode == "UNRELIABLE" -> prior
                    prior.firstOrNull()?.confidence?.let { it > 0f } == true -> (prior + rules).distinctBy { it.presetId }
                    else -> rules
                }
                val daylight = if (android.os.Build.VERSION.SDK_INT >= 33)
                    SunnyFilmTrials.rank(sample, request.style, sunnyRenderer.value, now, scene.personAreaRatio > .02f)
                    else emptyList()
                val offers = daylight.take(3).ifEmpty { AlignedLookTrials.compare(sample, request.style, ranked, now) }
                dispatchLiveThumbnail(sample, now, epoch, session, selection, scene = scene, lookRequest = request, offers = offers)
            }
        } finally { sample.recycle() }
    }

    private fun setPhotoLook(look: PhotoLook) {
        if (look != photoLook) cloud?.onLookChanged()
        photoLook = look
        camera?.setPhotoLook(look)
        cameraUi.updateLook(look.classic, look.beauty)
        if (aiEnabled) renderGuidance(currentGuidance)
    }

    private fun renderFilter() {
        val state = filters.currentState()
        cameraUi.updateFilter(state, filterAnalysisAvailable())
        camera?.applyPreviewFilter(state.recipe)
    }

    /** One pending UI result; ownership is recycled on replacement, rejection, pause and destruction. */
    private fun dispatchPhotography(result: PhotographyResult) {
        synchronized(photographyDeliveryLock) {
            if (!acceptingVisuals) { result.bitmap.recycle(); return }
            pendingPhotography?.bitmap?.recycle()
            pendingPhotography = result
            if (photographyPosted) return
            photographyPosted = true
        }
        handler.post {
            val latest = synchronized(photographyDeliveryLock) {
                pendingPhotography.also { pendingPhotography = null; photographyPosted = false }
            } ?: return@post
            val now = SystemClock.uptimeMillis()
            val state = currentGuidance
            val valid = aiMode == AiMode.DEVICE && acceptingVisuals && !isDestroyed && filterAnalysisAvailable() &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                latest.epoch == detectionEpoch && latest.selection == selectionVersion &&
                camera?.isCurrentSession(latest.session) == true && now - latest.timestampMs in 0..1500L &&
                kotlin.math.abs(latest.context.zoom - cameraState.zoomRatio) < .015f &&
                !zoomTransition.isBlocking && !manualZoomActive &&
                latest.context.target?.trackId == state?.trackId
            if (!valid) { latest.bitmap.recycle(); return@post }
            latest.bitmap.recycle()
            val assessment = latest.assessment
            compositionAdvice = assessment?.composition?.advice
            latestRankingFeatures = assessment?.rankingFeatures
            latestModelDiagnostics = assessment?.modelDiagnostics ?: emptyMap()
            state?.trackId?.let { track ->
                if (assessment != null && assessment.recommendations.isNotEmpty())
                    learnedLooks = LearnedLooks(track, latest.epoch, latest.selection, latest.context.zoom, assessment.recommendations)
            }
            renderGuidance(currentGuidance)
        }
    }

    private fun clearPhotographyFrames() {
        cloudSession?.reset()
        cameraB.clear()
        photography?.clearPending()
        synchronized(photographyDeliveryLock) {
            pendingPhotography?.bitmap?.recycle(); pendingPhotography = null
            pendingThumbnail?.bitmap?.recycle(); pendingThumbnail = null
        }
        compositionAdvice = null; compositionController.reset(); latestRankingFeatures = null
        learnedLooks = null
        appliedScene = null
        deviceLookRequest = null
        filters.clearAlignedLooks()
        if (::cameraUi.isInitialized) renderFilter()
        guidePresenter.reset()
        comparedFilters.clear(); preferenceChoiceTimestampMs = 0L; preferenceSelectionFeatures = null
        if (::cameraUi.isInitialized) cameraUi.clearFilterFrames()
    }

    private fun dispatchLiveThumbnail(source: Bitmap, timestampMs: Long, epoch: Long, session: Int, selection: Long,
                                      manual: Boolean = false, scene: SceneFeatures? = null, lookRequest: DeviceLookRequest? = null,
                                      offers: List<FilterRecommendation> = emptyList()) {
        val scale = minOf(1f, 256f / maxOf(source.width, source.height))
        val small = Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1), true)
        val owned = if (small === source) source.copy(Bitmap.Config.ARGB_8888, false) else small
        synchronized(photographyDeliveryLock) {
            if (!acceptingVisuals || (scene == null && pendingThumbnail?.scene != null)) { owned.recycle(); return }
            pendingThumbnail?.bitmap?.recycle()
            pendingThumbnail = LiveThumbnail(owned, timestampMs, epoch, session, selection, manual, scene, lookRequest, offers)
            if (thumbnailPosted) return
            thumbnailPosted = true
        }
        handler.post {
            val latest = synchronized(photographyDeliveryLock) {
                pendingThumbnail.also { pendingThumbnail = null; thumbnailPosted = false }
            } ?: return@post
            try {
                if (!acceptingVisuals || latest.epoch != detectionEpoch || latest.selection != selectionVersion ||
                    camera?.isCurrentSession(latest.session) != true ||
                    (if (latest.manual) !cameraUi.wantsFilterSamples else !filterAnalysisAvailable()) ||
                    SystemClock.uptimeMillis() - latest.timestampMs !in 0..1500L ||
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@post
                if (latest.scene != null) {
                    val subject = currentGuidance
                    val request = latest.lookRequest ?: return@post
                    if (deviceLookRequest !== request || aiMode != AiMode.DEVICE || pendingTap != null || zoomTransition.isBlocking || manualZoomActive ||
                        overlay.presentation?.phase != GuideVisualPhase.ALIGNED || subject?.trackId != request.track ||
                        subject?.trackingStatus != TrackingStatus.TRACKING || subject.identityUncertainty != null ||
                        !subject.hasRecentObservation(SystemClock.uptimeMillis())) return@post
                    val prior = appliedScene
                    val scene = latest.scene
                    if (latest.offers.isNotEmpty() && (prior == null ||
                        kotlin.math.abs(scene.meanLuma - prior.meanLuma) >= .08f ||
                        kotlin.math.abs(scene.meanSaturation - prior.meanSaturation) >= .10f ||
                        kotlin.math.abs(scene.warmth - prior.warmth) >= .12f ||
                        latest.offers.first().presetId.isFilmStock != (filters.currentState().recommendations.firstOrNull()?.presetId?.isFilmStock == true) ||
                        (latest.offers.size == 1) != (filters.currentState().recommendations.size == 1))) {
                        appliedScene = scene
                        filters.publishAlignedLooks(latest.offers)
                        renderFilter()
                    }
                }
                cameraUi.submitFilterFrame(latest.bitmap, latest.timestampMs)
            } finally { latest.bitmap.recycle() }
        }
    }

    private fun openRecent() {
        val uri = latestPhoto
        if (uri == null) { toast("还没有最近拍摄的照片或视频"); return }
        val mime = runCatching { contentResolver.getType(uri) }.getOrNull() ?: if (uri.scheme == "file") {
            uri.path?.let(::File)?.takeIf { it.isFile }?.let { java.net.URLConnection.guessContentTypeFromName(it.name) }
        } else null
        if (mime == null) { toast("这张照片或视频已不可用"); return }
        if (mime.startsWith("video/")) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: android.content.ActivityNotFoundException) {
                toast("设备上没有可打开视频的应用")
            } catch (_: SecurityException) {
                toast("当前无法读取这段视频")
            }
        } else {
            val review = latestReview?.takeIf { it.getStringExtra("captured") == uri.toString() }?.let { Intent(it) }
            if (review != null) reviewShot.launch(review)
            else diagnosticsWorker.execute {
                val stored = runCatching { ShotRecords(this).read(uri) }
                handler.post {
                    if (isDestroyed || !acceptingVisuals || latestPhoto != uri) return@post
                    val intent = Intent(this, ShotReviewActivity::class.java).setData(uri)
                    val record = stored.getOrElse {
                        toast("成片记录读取失败")
                        return@post
                    }
                    if (record != null) {
                        intent.data = Uri.parse(record.getString("original_uri"))
                        intent.putExtra("captured", uri.toString())
                        intent.putExtra("stored_record", record.toString())
                    }
                    reviewShot.launch(intent)
                }
            }
        }
    }

    private fun showCapturedThumbnail(uri: Uri) {
        if (latestReview?.getStringExtra("captured") != uri.toString()) latestReview = null
        latestPhoto = uri
        photoPrefs.edit().putString("last_shot", uri.toString()).apply()
        diagnosticsWorker.execute {
            val thumb = runCatching {
                if (contentResolver.getType(uri)?.startsWith("video/") == true) loadVideoThumbnail(this, uri)
                else loadShotThumbnail(this, uri)
            }.getOrNull() ?: return@execute
            handler.post {
                if (!isDestroyed && latestPhoto == uri) cameraUi.showLastPhoto(thumb) else thumb.recycle()
            }
        }
    }

    private fun showPermissionHint() {
        permissionHint.text = "需要相机权限才能取景和拍照，轻触此处授权"
        permissionHint.visibility = View.VISIBLE
    }

    private fun seekListener(onUserChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) { if (fromUser) onUserChange(value) }
        override fun onStartTrackingTouch(bar: SeekBar) = Unit
        override fun onStopTrackingTouch(bar: SeekBar) = Unit
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        // Conservative guard against a stalled inference restoring an obsolete view.
        const val MAX_RESULT_AGE_MS = 1000L
        const val MAX_TAP_FRAME_OFFSET_MS = 300L
        const val TAP_DETECTOR_GRACE_MS = 180L
        const val MAX_TAP_WAIT_MS = 1300L
    }
}
