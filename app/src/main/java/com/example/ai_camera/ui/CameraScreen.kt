package com.example.ai_camera.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.camera.view.PreviewView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.ai_camera.R
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoHdr
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.PhotoFlash
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterSelectionSource
import com.example.ai_camera.filter.FilterUiState
import com.example.ai_camera.guidance.GuideSource
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.filter.render.SrgbMatrixFilter
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.camera.formatZoom
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native photo viewfinder. All scene geometry shares the measured camera viewport. */
class CameraScreen(context: Context, private val actions: Actions) : FrameLayout(context) {
    data class Actions(
        val toggleAi: () -> Unit,
        val resetTarget: () -> Unit,
        val selectFilter: (FilterPresetId) -> Unit,
        val presetZoom: (Float) -> Unit,
        val capture: () -> Unit,
        val switchLens: () -> Unit,
        val permission: () -> Unit,
        val filterIntensity: (Float) -> Unit = {},
        val setTimerSeconds: (Int) -> Unit = {},
        val toggleAiPause: () -> Unit = {},
        val startBurst: () -> Unit = {},
        val stopBurst: () -> Unit = {},
        val setFlashMode: (PhotoFlash) -> Unit = {},
        val setHdrMode: (PhotoHdr) -> Unit = {},
        val setMotionEnabled: (Boolean) -> Unit = {},
        val setMirrorSelfie: (Boolean) -> Unit = {},
        val setPhotoRatio: (String) -> Unit = {},
        val toggleBasicGuide: () -> Unit = {},
        val setBurstCount: (Int) -> Unit = {},
        val setPhotoSize: (android.util.Size) -> Unit = {},
        val setPhotoFormat: (PhotoFormat) -> Unit = {},
        val setMacro: (Boolean) -> Unit = {},
        val setWatermark: (Boolean) -> Unit = {},
        val togglePose: () -> Unit = {},
        val setClassicStyle: (Boolean) -> Unit = {},
        val setBeauty: (Int) -> Unit = {},
        val applyGuidedZoom: (Float) -> Unit = presetZoom,
        val startDeviceAi: () -> Unit = toggleAi,
        val startCloudAi: () -> Unit = toggleAi,
        val openRecent: () -> Unit = {},
        val recordVideo: () -> Unit = {},
        val setPalette: (Float, Float) -> Unit = { _, _ -> },
        val resetPalette: () -> Unit = {},
        val selectRecommendation: (FilterRecommendation) -> Boolean = { selectFilter(it.presetId); false },
        val resumeRecommendation: (FilterRecommendation) -> Boolean = { true },
        val openAppearance: () -> Unit = {},
        val beginManualPalette: () -> Unit = {},
    )

    private enum class Tool { ZOOM, EXPOSURE, BEAUTY, FILMS, PALETTE }
    private val colors = CameraControlColors(context)
    private val dark = colors.dark
    private val surface = if (dark) Color.BLACK else 0xfff6f6f6.toInt()
    private val controlFill = colors.inset
    private val ink = colors.ink
    private val gold = colors.amber
    private val ice = colors.assist
    private val pink = if (dark) CameraSpectrum.pink else 0xff943368.toInt()
    private val glass = if (dark) 0xc6181716.toInt() else 0xeef8f8f8.toInt()
    private val glassEdge = if (dark) CameraSpectrum.edge else 0x38919b9f
    private val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Three 51dp mode slots remain fully readable beside the landscape shutter.
    private val landscapeDockWidth = dp(153)
    private val prefs = context.getSharedPreferences("camera-viewfinder", Context.MODE_PRIVATE)
    private var hardware = CameraState()
    private var activeTool: Tool? = null
    @Volatile var needsFilterFrames = false
        private set
    private var dismissingPickerGesture = false
    private var toolbarPicker: ToolbarPicker? = null
    private var motionEnabled = false
    private enum class ToolbarPicker { FLASH, HDR, RATIO }
    private var photoRatio = "3:4"
    private var timerSeconds = 0
    private var burstCount = 0
    private var remainingSeconds = 0
    private var heldShutter = false
    private var fingerOnPresets = false
    private var continueOnWheel = false
    private var wheelDownSent = false
    private var wheelOriginX = 0f
    private var wheelOriginY = 0f
    private var ready = false
    private var busy = false
    private var front = false
    private var deviceAiAvailable = true
    private var cloudAiAvailable = com.example.ai_camera.BuildConfig.CLOUD_CAMERA_URL.isNotBlank()
    private var choosingAi = false
    private var captureMode = "拍照"
    val selectedCaptureMode: String get() = captureMode
    private val guideLensAvailable get() = (captureMode == "拍照" || captureMode == "人像")
    private var aiEnabled = false
    private var aiPaused = false
    private var poseEnabled = false
    private var poseAvailable = false
    private var classic = false
    private var beauty = 0
    private val lookLayer = FrameLayout(context)
    private var canApplyZoom = false
    private var guidancePresentation: GuidancePresentation? = null
    private var filterState = FilterUiState()
    private var analysisAvailable = false
    private var presetValues = emptyList<Float>()
    private val zoomButtons = mutableListOf<Pair<Float, Button>>()
    private var lastZoom = 1f
    var recommendedZoom = 1f
    private val frame = PreviewFrame(context)
    val preview = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
        contentDescription = "相机取景，轻触对焦，长按锁定，双指缩放"
    }
    val overlay = GuidanceOverlay(context)
    private val comparison = FilmComparison(context)
    private val compositionGrid = object : View(context) {
        val line = Paint().apply { color = Color.argb(120, 255, 255, 255); strokeWidth = resources.displayMetrics.density }
        override fun onDraw(canvas: Canvas) {
            for (third in 1..2) {
                val x = width * third / 3f
                val y = height * third / 3f
                canvas.drawLine(x, 0f, x, height.toFloat(), line)
                canvas.drawLine(0f, y, width.toFloat(), y, line)
            }
        }
    }.apply { visibility = if (prefs.getBoolean("grid", false)) VISIBLE else GONE }
    val permissionHint = text("正在打开相机", 15f).apply {
        setPadding(dp(18), dp(8), dp(18), dp(8))
        minimumHeight = dp(48)
        background = rounded(glass, 24)
        setOnClickListener { actions.permission() }
    }
    val status = text("", 14f).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val zoom = PhotoRuler(context, curved = true).apply { max = 10000; contentDescription = "变焦倍率" }
    val exposure = PhotoRuler(context).apply { contentDescription = "曝光补偿" }
    val zoomLabel = text("1×", 15f, gold)
    val exposureLabel = text("0 EV", 15f, gold)
    val applyZoom = button("应用倍率", ink) { actions.applyGuidedZoom(recommendedZoom) }
    private var aiCloud = false
    private val aiLens = text("", 12f, ink).apply {
        background = aiGlass()
        setPadding(dp(10), dp(5), dp(10), dp(5))
        visibility = GONE
    }
    private val shutterFace = ShutterDrawable()
    val shutter = Button(context).apply {
        text = ""
        background = shutterFace
        contentDescription = "拍照"
        stateListAnimator = null
        isEnabled = false
        alpha = .4f
        setOnClickListener { closeTool(); if (captureMode == "录像") actions.recordVideo() else actions.capture() }
        setOnLongClickListener {
            if (captureMode == "录像" || !ready || busy || remainingSeconds > 0 || timerSeconds > 0 || burstCount > 0) return@setOnLongClickListener false
            closeTool()
            heldShutter = true
            actions.startBurst()
            true
        }
    }
    private val thumbnail = ImageView(context).apply {
        setOnClickListener { actions.openRecent() }
        isEnabled = false
        scaleType = ImageView.ScaleType.CENTER
        setImageDrawable(iconDrawable(CameraIcon.GALLERY, colors.secondary))
        background = rounded(controlFill, 9)
        clipToOutline = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val flip = iconButton(CameraIcon.SWITCH_CAMERA, "切换前后相机") { closeTool(); actions.switchLens() }
    private val flash = iconButton(CameraIcon.FLASH_OFF, "闪光灯：关") { openToolbarPicker(ToolbarPicker.FLASH) }
    private val motion = iconButton(CameraIcon.MOTION_OFF, "动态照片：关") { setMotion(!motionEnabled) }
    private val more = iconButton(CameraIcon.CHEVRON_DOWN, "展开快捷设置") { toggleQuickTools() }
    private val ratioButton = button(photoRatioLabel(photoRatio, landscape)) { openToolbarPicker(ToolbarPicker.RATIO) }.apply {
        contentDescription = "照片画幅：$text，点按切换"
    }
    private val hdr = button("HDR") { openToolbarPicker(ToolbarPicker.HDR) }
    private val colorStyle = button("COLOR\n生动") { actions.setClassicStyle(!classic) }.apply { textSize = 12f; includeFontPadding = false }
    private val aiButton = button("AI") { toggleAiEntry() }.apply {
        textSize = 16f
        setOnLongClickListener { if (aiEnabled) { openGuideSession(); true } else false }
    }
    private val deviceMode = modeButton("端侧模式", CameraIcon.PHONE, ice) { startChoice(false) }
    private val cloudMode = modeButton("云端模式", CameraIcon.CLOUD, pink) { startChoice(true) }
    private val aiPicker = row().apply {
        gravity = Gravity.CENTER
        setPadding(dp(2), dp(2), dp(2), dp(2))
        background = aiGlass()
        addView(deviceMode, size(-2, 44))
        addView(View(context).apply { setBackgroundColor(glassEdge) }, size(1, 16))
        addView(cloudMode, size(-2, 44))
    }
    private val filterButton = iconButton(CameraIcon.FILTER, "滤镜") { toggle(Tool.FILMS) }
    private val paletteButton = button("调色") { openManualPalette() }.apply {
        contentDescription = "打开调色盘"
        background = finderBackground(false)
    }
    private val exposureButton = iconButton(CameraIcon.EXPOSURE, "调整曝光") { toggle(Tool.EXPOSURE) }
    private val beautyButton = iconButton(CameraIcon.PORTRAIT, "美颜，当前 0%") { toggle(Tool.BEAUTY) }
    private val beautyRuler = PhotoRuler(context).apply { max = 100; contentDescription = "美颜强度" }
    private val beautyLabel = text("0%", 14f, gold)
    private val guidePill = row().apply {
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        background = aiGlass()
        setOnClickListener { if (aiEnabled) openGuideSession() }
    }
    private val guideIcon = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val retry = button("重试") {
        if (aiPaused) actions.toggleAiPause() else actions.resetTarget()
    }.apply { background = ripple(aiGlass()); setPadding(dp(14), 0, dp(14), 0) }
    private val basic = button("基础构图") { actions.toggleBasicGuide() }.apply {
        background = ripple(aiGlass()); setPadding(dp(12), 0, dp(12), 0)
    }
    private val recoveryActions = row().apply {
        gravity = Gravity.CENTER
        addView(retry, size(-2, 44))
        addView(basic, size(-2, 44).apply { marginStart = dp(4) })
    }
    @Volatile private var liveFilmsSelectable = false
    private var displayedFilmPlan: String? = null
    private var displayedFilmState: FilterUiState? = null
    private var trayVisible = false
    @Volatile private var wantsTraySample = false
    val wantsFilterSamples get() = needsFilterFrames || liveFilmsSelectable || wantsTraySample || quickPanel.wantsFrame
    private var paletteOffers = emptyList<FilterRecommendation>()
    private var palettePlan: String? = null
    private var openedOffer: FilterRecommendation? = null
    private var lastPaletteOffer: FilterRecommendation? = null
    private val liveFilmCards = FilterRecommendationTray(context, live = true) { id ->
        val offer = paletteOffers.firstOrNull { it.presetId == id }
        if (liveFilmsSelectable) {
            if (offer == null) {
                lastPaletteOffer = null
                actions.selectFilter(id)
            } else openPalette(offer)
        }
    }.apply {
        setSelectionEnabled(false)
    }
    private val liveFilms = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        background = aiGlass()
        clipToOutline = true
        contentDescription = "选择推荐滤镜"
        setPadding(dp(2), dp(2), dp(2), dp(2))
        addView(liveFilmCards)
        visibility = GONE
    }
    private val guideSession = GuidanceSessionSheet(context,
        dismiss = ::closeGuideSession, pause = actions.toggleAiPause, pose = actions.togglePose,
        analyze = actions.resetTarget, basic = actions.toggleBasicGuide, end = actions.toggleAi)
    private val focusRing = View(context).apply {
        val edge = rounded(Color.TRANSPARENT, 8).apply { setStroke(dp(3), 0xb0000000.toInt()) }
        val marker = rounded(Color.TRANSPARENT, 7).apply { setStroke(dp(2), 0xffffc044.toInt()) }
        background = LayerDrawable(arrayOf(edge, InsetDrawable(marker, dp(1))))
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val lockLabel = text("AE/AF 已锁定", 12f, gold).apply {
        background = rounded(glass, 18)
        visibility = GONE
    }
    private val captureLabel = text("", 42f, Color.WHITE).apply {
        setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val zoomRail = row().apply { gravity = Gravity.CENTER }
    private val zoomScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        background = rounded(glass, 24)
        clipToOutline = true
        addView(zoomRail)
    }
    private val finderControls = FrameLayout(context)
    private val toolLayer = FrameLayout(context).apply { visibility = GONE; setOnClickListener { closeTool() } }
    private val inlinePanel = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
    private var adjustmentRuler: View? = null
    private val photoMode = CameraModeStrip(context, ::selectCaptureMode).apply { background = rounded(glass, 22) }
    private val dock = FrameLayout(context)
    private val finderArea = FrameLayout(context)
    private val safeArea = FrameLayout(context)
    private val workArea = FrameLayout(context)
    private var navigation: View? = null
    private val captures = FrameLayout(context)
    private val trayCameraControls = FrameLayout(context)
    private val modeAdjustment = row().apply {
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, 0)
        visibility = GONE
    }
    private val toolbar = row()
    private val quickPanel: PhotoQuickPanel = PhotoQuickPanel(context, actions,
        close = { closeQuickControls() },
        openHdr = { openToolbarPicker(ToolbarPicker.HDR) },
        toggleGrid = {
            val show = compositionGrid.visibility != VISIBLE
            compositionGrid.visibility = if (show) VISIBLE else GONE
            prefs.edit().putBoolean("grid", show).apply()
            refreshQuickPanel()
        },
        setMotion = ::setMotion,
    )
    private var recommendationReason = ""
    private var hasReviewLooks = false
    private val filterTray = FilterRecommendationTray(context) { actions.selectFilter(it) }
    private val intensity = PhotoRuler(context).apply { max = 100; contentDescription = "滤镜强度" }
    private val intensityLabel = text("100%", 14f, gold)
    private val reelScroll = CameraFilmReel(context, filterTray)
    private val palette = ColorPalettePad(context, actions.setPalette)
    private val trayGlass = PaletteGlassDrawable(context)
    private val paletteTray = RecommendationPaletteTray(context, liveFilms, palette,
        iconButton(CameraIcon.RESET_PALETTE, "恢复初始", actions.resetPalette), landscape,
        onExpand = { currentPaletteOffer()?.let(::openPalette) }, onCollapse = { closeTool() },
        onTune = { currentPaletteOffer()?.let(::openPalette) ?: openManualPalette() },
        onChooseFilter = { openTool(Tool.FILMS) },
        onHeight = ::positionTrayShutter, onStrength = { actions.filterIntensity(it / 100f) }
    ).apply { background = trayGlass }

    init {
        // Only the selected sensor crop is drawn here. Keep the space beyond its edge neutral
        // in both themes, including when a square or 4:3 shot leaves room for the controls.
        setBackgroundColor(0xff151618.toInt())
        val frameGravity = if (landscape) Gravity.LEFT or Gravity.CENTER_VERTICAL else Gravity.TOP or Gravity.CENTER_HORIZONTAL
        addView(frame, LayoutParams(-1, -1, frameGravity))
        addView(safeArea, LayoutParams(-1, -1))
        safeArea.addView(workArea, LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            safeArea.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val shell = LinearLayout(context).apply { orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        workArea.addView(shell, LayoutParams(-1, -1))
        val cameraColumn = column()
        if (landscape) shell.addView(cameraColumn, LinearLayout.LayoutParams(0, -1, 1f))
        val column = if (landscape) cameraColumn else shell
        toolbar.setPadding(dp(4), 0, dp(4), 0)
        toolbar.background = rounded(glass, 24)
        buildToolbar()
        column.addView(toolbar, size(-1, 48).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6); bottomMargin = dp(4)
        })
        column.addView(finderArea, LinearLayout.LayoutParams(-1, 0, 1f))
        frame.addView(lookLayer)
        lookLayer.addView(preview)
        frame.addView(comparison)
        filterTray.onComparisonFrames = { before, after ->
            if (needsFilterFrames && aiEnabled && guideLensAvailable && !aiPaused) {
                comparison.setFrames(before, after)
                toolLayer.isClickable = before == null || after == null
            } else comparison.setFrames(null, null)
        }
        frame.addView(compositionGrid)
        frame.addView(overlay)
        frame.addView(focusRing, place(64, 64, Gravity.TOP or Gravity.LEFT))
        frame.addView(permissionHint, place(-2, -2, Gravity.CENTER).apply { leftMargin = dp(12); rightMargin = dp(12) })
        finderArea.addView(finderControls)
        finderArea.addView(lockLabel, place(96, 30, Gravity.TOP or Gravity.LEFT).apply { topMargin = dp(52); leftMargin = dp(8) })
        finderArea.addView(aiLens, place(-2, -2, Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(12); bottomMargin = dp(114)
        })
        finderArea.addView(guidePill, place(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(6) })
        guidePill.minimumHeight = dp(36)
        guidePill.addView(guideIcon, size(16, 16).apply { marginEnd = dp(6) })
        status.textSize = 12.5f
        status.setPadding(0, dp(5), 0, dp(5))
        guidePill.addView(status, LinearLayout.LayoutParams(-2, -2))
        applyZoom.background = ripple(aiGlass())
        finderControls.addView(applyZoom, actionRow(44))
        finderControls.addView(aiPicker, actionRow(48))
        finderControls.addView(recoveryActions, actionRow(44).apply { bottomMargin = dp(60) })
        finderArea.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGuideWidth() }
        frame.addView(captureLabel, place(-1, 68, Gravity.CENTER))
        listOf(exposureButton, filterButton, beautyButton).forEach { it.background = finderBackground(false) }
        finderControls.addView(exposureButton, corner(Gravity.LEFT, 8))
        finderControls.addView(filterButton, corner(Gravity.RIGHT, 8))
        finderControls.addView(paletteButton, place(58, 48, Gravity.BOTTOM or Gravity.RIGHT).apply {
            rightMargin = dp(9); bottomMargin = dp(110)
        })
        finderControls.addView(aiButton, corner(Gravity.RIGHT, 60))
        finderControls.addView(beautyButton, corner(Gravity.LEFT, 60))
        finderControls.addView(zoomScroll, actionRow(44).apply { leftMargin = dp(68); rightMargin = dp(68) })
        // Guide options are accessed from the hint; the action row stays free for zoom and filters.
        finderArea.addView(liveFilms, floatingFilmRow())

        toolLayer.addView(inlinePanel, LayoutParams(-1, -2, Gravity.BOTTOM))
        zoom.onDismiss = { closeTool() }
        finderArea.addView(toolLayer)
        setupDock()
        workArea.addView(trayCameraControls, LayoutParams(-1, -1))
        workArea.addView(paletteTray, LayoutParams(-1, dp(136), Gravity.BOTTOM).apply {
            if (landscape) rightMargin = landscapeDockWidth
        })
        workArea.addView(quickPanel, LayoutParams(-1, -1))
        workArea.addView(guideSession, LayoutParams(-1, -1))
        if (landscape) shell.addView(dock, LinearLayout.LayoutParams(landscapeDockWidth, -1))
        else shell.addView(dock, size(-1, 128))
        setSliderListener(intensity) { actions.filterIntensity(it / 100f) }
        setSliderListener(beautyRuler, actions.setBeauty)
        updateLook(false, 0)
        updateZoom(1f, 1f, 1f, false)
        updateAi(false)
        photoMode.select(captureMode, false)
        renderAvailability()
    }

    fun attachNavigation(bar: View) {
        navigation?.let(safeArea::removeView)
        navigation = bar
        bar.background = rounded(glass, 30)
        bar.isClickable = true
        bar.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        safeArea.addView(bar, place(232, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(3) })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = (MeasureSpec.getSize(widthMeasureSpec) - safeArea.paddingLeft - safeArea.paddingRight).coerceAtLeast(0)
        val height = MeasureSpec.getSize(heightMeasureSpec) - safeArea.paddingTop - safeArea.paddingBottom
        val navSpace = navigation?.let { bar ->
            val barWidth = minOf(dp(232), width)
            bar.layoutParams.width = barWidth
            bar.measure(MeasureSpec.makeMeasureSpec(barWidth, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            bar.measuredHeight + dp(6)
        } ?: 0
        (workArea.layoutParams as LayoutParams).bottomMargin = navSpace
        val controlWidth = (width - if (landscape) landscapeDockWidth else 0).coerceAtLeast(0)
        toolbar.layoutParams.width = minOf((controlWidth - dp(12)).coerceAtLeast(0), dp(336))
        if (!landscape) photoMode.layoutParams.width = minOf((width - dp(32)).coerceAtLeast(0), dp(300))
        paletteTray.fit((height - navSpace).coerceAtLeast(0), 0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Leave the long-screen control strip outside the widest photo. Every other
        // aspect keeps this same optical center while PreviewFrame fits its true crop.
        if (landscape) {
            val wide = minOf(width, (height * 16f / 9f).roundToInt())
            frame.offsetLeftAndRight((wide - frame.width) / 2)
        } else {
            val tall = minOf(height, (width * 16f / 9f).roundToInt())
            frame.offsetTopAndBottom((tall - frame.height) / 2)
        }
    }

    private fun setupDock() {
        flip.background = ripple(rounded(controlFill, 32))
        if (landscape) {
            dock.addView(photoMode, place(-1, 44, Gravity.TOP).apply { topMargin = dp(4) })
            dock.addView(shutter, place(68, 68, Gravity.CENTER))
            dock.addView(thumbnail, place(48, 48, Gravity.BOTTOM or Gravity.LEFT).apply { leftMargin = dp(5); bottomMargin = dp(8) })
            dock.addView(flip, place(48, 48, Gravity.BOTTOM or Gravity.RIGHT).apply { rightMargin = dp(5); bottomMargin = dp(8) })
        } else {
            dock.addView(photoMode, dockModePosition())
            dock.addView(modeAdjustment, place(-1, 54, Gravity.TOP))
            dock.addView(captures, place(-1, 70, Gravity.TOP))
            dock.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionDockCaptures() }
            captures.addView(shutter, place(70, 70, Gravity.CENTER))
            captures.addView(thumbnail, place(48, 48, Gravity.LEFT or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(32) })
            captures.addView(flip, place(52, 52, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(32) })
        }
    }

    private fun dockModePosition() = place(-1, 44, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
        leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(2)
    }

    private fun positionDockCaptures() {
        if (captures.parent !== dock) return
        val available = dock.height - dock.paddingTop - dock.paddingBottom
        val modeHeight = (dock.width * .154f).coerceIn(dp(48).toFloat(), dp(66).toFloat())
        captures.translationY = maxOf(modeHeight + dp(2), (available - captures.height) / 2f)
            .coerceAtMost((available - captures.height).coerceAtLeast(0).toFloat())
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The preset buttons disappear when the wheel opens. Keep the original finger in control.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            fingerOnPresets = activeTool == null && finderControls.isShown &&
                android.graphics.Rect().also { zoomRail.getGlobalVisibleRect(it) }.contains(event.rawX.toInt(), event.rawY.toInt())
            wheelOriginX = event.rawX
            continueOnWheel = false
            wheelDownSent = false
        }
        if (continueOnWheel && activeTool == Tool.ZOOM && zoom.width > 0) {
            val location = IntArray(2).also(zoom::getLocationOnScreen)
            val local = MotionEvent.obtain(event)
            if (!wheelDownSent) {
                local.action = MotionEvent.ACTION_DOWN
                local.setLocation(wheelOriginX - location[0], zoom.height / 2f)
                zoom.dispatchTouchEvent(local)
                wheelDownSent = true
            }
            local.action = event.action
            // Expansion started at the preset row. Preserve its drag distance on the wheel.
            local.setLocation(event.rawX - location[0], zoom.height / 2f + event.rawY - wheelOriginY)
            zoom.dispatchTouchEvent(local)
            local.recycle()
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                fingerOnPresets = false
                continueOnWheel = false
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) fingerOnPresets = false
        wheelOriginY = event.rawY
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            dismissingPickerGesture = false
            if (toolbarPicker != null && !containsTouch(toolbar, event)) {
                val target = clickableAt(this, event)
                // The first tap on bare preview dismisses the strip without selecting a new AI target.
                dismissingPickerGesture = containsTouch(preview, event) && (target == null || target === preview)
                closeQuickControls()
            }
        }
        if (dismissingPickerGesture) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                dismissingPickerGesture = false
            }
            return true
        }
        val release = heldShutter && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
        val handled = super.dispatchTouchEvent(event)
        if (release) {
            heldShutter = false
            actions.stopBurst()
        }
        return handled
    }

    private fun containsTouch(view: View, event: MotionEvent): Boolean {
        val bounds = android.graphics.Rect()
        return view.getGlobalVisibleRect(bounds) && bounds.contains(event.rawX.toInt(), event.rawY.toInt())
    }

    private fun clickableAt(view: View, event: MotionEvent): View? {
        if (view.visibility != VISIBLE || !containsTouch(view, event)) return null
        if (view is android.view.ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                clickableAt(view.getChildAt(i), event)?.let { return it }
            }
        }
        return view.takeIf { it.isClickable || it === preview }
    }

    private fun setSliderListener(slider: SeekBar, changed: (Int) -> Unit) {
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) changed(progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    fun updateCameraAvailability(ready: Boolean, front: Boolean, busy: Boolean) {
        if (this.ready == ready && this.front == front && this.busy == busy) return
        this.ready = ready
        this.front = front
        this.busy = busy
        if (busy || (!ready && quickPanel.visibility != VISIBLE)) closeTool()
        renderAvailability()
    }

    fun updateHardware(state: CameraState) {
        val capabilitiesChanged = state.flashSupported != hardware.flashSupported || state.hdrSupported != hardware.hdrSupported ||
            state.lensSwitchSupported != hardware.lensSwitchSupported || state.flashMode != hardware.flashMode ||
            state.hdrMode != hardware.hdrMode || state.hdrAutoSupported != hardware.hdrAutoSupported ||
            state.mirrorSelfie != hardware.mirrorSelfie ||
            state.photoSizes != hardware.photoSizes || state.photoSize != hardware.photoSize ||
            state.macroSupported != hardware.macroSupported || state.macroEnabled != hardware.macroEnabled ||
            state.watermarkEnabled != hardware.watermarkEnabled || state.photoFormat != hardware.photoFormat ||
            state.analysisAvailable != hardware.analysisAvailable
        hardware = state
        exposure.zeroProgress = -state.exposureMin
        exposure.exposureStep = state.exposureStepEv
        exposure.stepsPerMark = if (state.exposureStepEv > 0f) 1f / (3f * state.exposureStepEv) else 1f
        lockLabel.visibility = if (state.focusLocked) VISIBLE else GONE
        renderAvailability()
        if (capabilitiesChanged) {
            renderMotionButton()
            if (toolbarPicker != null) buildToolbar()
            refreshQuickPanel()
        }
    }

    private fun renderAvailability() {
        val available = ready && !busy && remainingSeconds == 0
        enabled(flash, available && hardware.flashSupported)
        enabled(hdr, available && hardware.hdrSupported)
        enabled(flip, available && hardware.lensSwitchSupported)
        enabled(motion, available && hardware.analysisAvailable)
        enabled(more, available)
        enabled(ratioButton, available)
        enabled(colorStyle, available)
        enabled(exposureButton, available && exposure.isEnabled)
        enabled(filterButton, available)
        enabled(paletteButton, available)
        enabled(beautyButton, available)
        aiButton.visibility = if (guideLensAvailable) VISIBLE else GONE
        enabled(aiButton, available)
        val flashGlyph = flashGlyph(hardware.flashMode)
        flash.setImageDrawable(iconDrawable(flashGlyph, if (hardware.flashMode == PhotoFlash.OFF) ink else gold))
        flash.contentDescription = "闪光灯：" + flashName(hardware.flashMode)
        hdr.text = hdrWordmark(hardware.hdrMode)
        hdr.setTextColor(if (hardware.hdrMode != PhotoHdr.OFF && hardware.hdrSupported) gold else ink)
        hdr.contentDescription = if (hardware.hdrSupported) "HDR：" + hdrName(hardware.hdrMode) else "当前镜头不支持 HDR"
        flip.contentDescription = if (front) "切换至后置相机" else "切换至前置相机"
        finderControls.visibility = if (busy || remainingSeconds > 0 || activeTool != null || quickPanel.visibility == VISIBLE) GONE else VISIBLE
        updateGuide(canApplyZoom)
    }

    val matchesSelectedRatio get() = frame.matchesSelectedRatio

    fun updateRatio(value: String) {
        if (value !in photoRatios) return
        photoRatio = value
        ratioButton.text = photoRatioLabel(value, landscape)
        ratioButton.contentDescription = "照片画幅：${ratioButton.text}，点按切换"
        frame.portraitRatio = when (value) { "1:1" -> 1f; "9:16" -> 9f / 16f; else -> 3f / 4f }
        refreshQuickPanel()
    }

    fun updateTimer(seconds: Int) {
        timerSeconds = seconds
        refreshQuickPanel()
    }

    fun updateBurstCount(count: Int) {
        burstCount = count
        refreshQuickPanel()
    }

    fun updateCountdown(remaining: Int) {
        remainingSeconds = remaining
        if (remaining > 0) captureLabel.textSize = 42f
        captureLabel.text = if (remaining > 0) remaining.toString() else ""
        captureLabel.visibility = if (remaining > 0) VISIBLE else GONE
        shutterFace.stoppable = remaining > 0
        shutter.contentDescription = if (remaining > 0) "取消倒计时" else if (shutterFace.video) "录制视频" else "拍照"
        renderAvailability()
    }

    fun updateBurstProgress(count: Int?) {
        if (remainingSeconds > 0) return
        shutterFace.stoppable = count != null && burstCount > 0
        if (shutterFace.stoppable) shutter.contentDescription = "结束定时连拍"
        captureLabel.text = count?.let {
            if (burstCount > 0) "定时连拍  $it / $burstCount" else "连拍中  $it"
        }.orEmpty()
        captureLabel.textSize = if (count != null) 24f else 42f
        captureLabel.visibility = if (count != null) VISIBLE else GONE
    }

    fun showLastPhoto(bitmap: Bitmap?) {
        if (bitmap == null) {
            thumbnail.scaleType = ImageView.ScaleType.CENTER
            thumbnail.setImageDrawable(iconDrawable(CameraIcon.GALLERY, colors.secondary))
        } else {
            thumbnail.scaleType = ImageView.ScaleType.CENTER_CROP
            thumbnail.setImageBitmap(bitmap)
        }
        thumbnail.isEnabled = bitmap != null
        thumbnail.contentDescription = if (bitmap != null) "查看最近成片" else null
        thumbnail.importantForAccessibility = if (bitmap == null) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun updateAi(enabled: Boolean, cloud: Boolean = false) {
        aiCloud = cloud
        aiEnabled = enabled
        if (enabled) choosingAi = false
        if (!enabled) { aiPaused = false; setFramingPreview(false) }
        renderAiEntry()
        updateGuide(canApplyZoom)
    }

    fun updateAiOptions(deviceAvailable: Boolean, cloudAvailable: Boolean) {
        if (deviceAiAvailable == deviceAvailable && cloudAiAvailable == cloudAvailable) return
        deviceAiAvailable = deviceAvailable
        cloudAiAvailable = cloudAvailable
        if (!guideLensAvailable) choosingAi = false
        renderAiEntry()
        renderAvailability()
    }

    private fun toggleAiEntry() {
        if (aiEnabled) { actions.toggleAi(); return }
        choosingAi = !choosingAi
        renderAiEntry()
        updateGuide(canApplyZoom)
        if (choosingAi) (if (deviceAiAvailable) deviceMode else cloudMode).requestFocus()
    }

    private fun startChoice(cloud: Boolean) {
        if (!choosingAi || (!cloud && !deviceAiAvailable)) return
        choosingAi = false
        if (cloud) actions.startCloudAi() else actions.startDeviceAi()
        renderAiEntry()
        updateGuide(canApplyZoom)
    }

    private fun renderAiEntry() {
        val assisted = (choosingAi || aiEnabled) && guideLensAvailable
        shutterFace.assisted = assisted || trayVisible
        photoMode.select(captureMode, assisted)
        aiButton.setTextColor(if (assisted) ice else ink)
        aiButton.background = finderBackground(assisted)
        aiButton.isSelected = assisted
        aiButton.contentDescription = if (aiEnabled) "关闭 AI 构图模式" else if (choosingAi) "收起 AI 模式选择" else "开启 AI 构图模式"
        val params = aiButton.layoutParams as? LayoutParams
        val offset = dp(if (assisted) 8 else 60)
        if (!trayVisible && params != null && params.bottomMargin != offset) { params.bottomMargin = offset; aiButton.layoutParams = params }
        enabled(deviceMode, deviceAiAvailable)
        deviceMode.text = if (deviceAiAvailable) "端侧模式" else "仅后摄"
        cloudMode.text = if (cloudAiAvailable) "云端模式" else "配置云端"
        deviceMode.contentDescription = if (deviceAiAvailable) "端侧模式" else "端侧模式，当前镜头不可用"
        cloudMode.contentDescription = if (cloudAiAvailable) "云端模式" else "配置云端模式"
    }

    private fun selectCaptureMode(mode: String) {
        if (!ready || busy || remainingSeconds > 0) return
        if (mode == captureMode) { toggleQuickTools(); return }
        closeTool()
        if (aiEnabled) actions.toggleAi()
        choosingAi = false
        restoreCaptureMode(mode)
        when (mode) {
            "专业" -> if (exposure.isEnabled) openTool(Tool.EXPOSURE) else Toast.makeText(context, "当前镜头仅支持自动曝光", Toast.LENGTH_SHORT).show()
            "人像" -> openTool(Tool.BEAUTY)
            "文档" -> Toast.makeText(context, "用网格对齐纸张，按快门保存照片", Toast.LENGTH_SHORT).show()
        }
    }

    fun restoreCaptureMode(mode: String?) {
        if (mode == null || mode !in CameraModeStrip.modes || mode == captureMode) return
        captureMode = mode
        shutterFace.video = mode == "录像"
        shutter.contentDescription = if (shutterFace.video) "录制视频" else "拍照"
        compositionGrid.visibility = if (mode == "文档" || prefs.getBoolean("grid", false)) VISIBLE else GONE
        renderAiEntry()
        renderAvailability()
    }

    fun updatePose(enabled: Boolean, available: Boolean) {
        if (poseEnabled == enabled && poseAvailable == available) return
        poseEnabled = enabled
        poseAvailable = available
        updateGuideSession()
    }

    fun updateLook(classic: Boolean, beauty: Int) {
        val changed = this.classic != classic || this.beauty != beauty
        this.classic = classic
        this.beauty = beauty.coerceIn(0, 100)
        val style = if (classic) "经典" else "生动"
        colorStyle.text = SpannableString("COLOR\n$style").apply {
            setSpan(RelativeSizeSpan(.62f), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        colorStyle.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        colorStyle.contentDescription = "色彩风格：$style，点按切换"
        beautyButton.contentDescription = "美颜，当前 ${this.beauty}%"
        beautyButton.setImageDrawable(iconDrawable(CameraIcon.PORTRAIT, if (this.beauty > 0) gold else ink))
        beautyLabel.text = "${this.beauty}%"
        if (!beautyRuler.isPressed) beautyRuler.progress = this.beauty
        if (changed) {
            renderPreviewLook()
            val look = PhotoLook(classic, this.beauty)
            comparison.setLook(look)
            liveFilmCards.setPhotoLook(look)
            filterTray.setPhotoLook(look)
            if (displayedFilmPlan != null) displayLiveFilms(false, false, null)
        }
    }

    private fun renderPreviewLook() {
        val look = PhotoLook(classic, beauty)
        if (look.isOriginal) {
            lookLayer.setLayerType(LAYER_TYPE_NONE, null)
        } else {
            val paint = Paint().apply { colorFilter = look.colorFilter() }
            lookLayer.setLayerType(LAYER_TYPE_HARDWARE, paint)
        }
    }

    fun updateAiPaused(paused: Boolean) {
        aiPaused = paused
        updateGuide(canApplyZoom)
        updateGuideSession()
    }

    fun updateGuidancePresentation(presentation: GuidancePresentation, canApply: Boolean = canApplyZoom, reviewLooks: Boolean = false) {
        val previous = guidancePresentation
        val locked = previous?.recommendedZoom?.takeIf { previous.phase == GuideVisualPhase.ZOOM ||
            previous.phase == GuideVisualPhase.ALIGNED || previous.phase == GuideVisualPhase.SETTLING }
        val displayed = if (presentation.phase == GuideVisualPhase.SETTLING && locked != null)
            presentation.copy(cropFrame = com.example.ai_camera.guidance.calibratedCrop(lastZoom, locked), recommendedZoom = locked)
        else presentation
        guidancePresentation = displayed
        hasReviewLooks = reviewLooks
        updateGuideSession()
        overlay.presentation = displayed
        if (presentation.uncertain || presentation.phase == GuideVisualPhase.OFF ||
            (presentation.cropFrame == null && overlay.framingWindow == null)) setFramingPreview(false)
        else if (overlay.framingWindow != null) setFramingPreview(true)
        updateGuidanceInstruction()
        updateGuide(canApply)
    }

    fun setFramingPreview(enabled: Boolean) {
        overlay.showFramingPreview = enabled
        updateGuidanceInstruction()
    }

    private fun updateGuidanceInstruction() {
        val presentation = guidancePresentation ?: return
        if (presentation.phase == GuideVisualPhase.ALIGNED && liveFilmsSelectable) return
        val cropPreview = overlay.framingPreview(presentation) != null
        val message = if (cropPreview) context.getString(R.string.guide_crop_preview) else presentation.message
        if (status.text.toString() != message) status.text = message
        val explanation = if (cropPreview) context.getString(R.string.guide_crop_preview_detail) else presentation.detail
        val description = listOf(message, explanation, "查看本次辅助").filter { it.isNotBlank() }.joinToString("。")
        if (guidePill.contentDescription != description) guidePill.contentDescription = description
    }

    fun updateGuide(canApply: Boolean) {
        canApplyZoom = canApply
        val p = guidancePresentation
        val unobstructed = activeTool == null && quickPanel.visibility != VISIBLE && !busy && remainingSeconds == 0
        val active = aiEnabled && guideLensAvailable && unobstructed && guideSession.visibility != VISIBLE
        val show = active && p != null && p.phase != GuideVisualPhase.OFF
        val assisted = (choosingAi || aiEnabled) && guideLensAvailable
        val picker = choosingAi && !aiEnabled && unobstructed && guideLensAvailable
        finderControls.visibility = if (unobstructed && guideSession.visibility != VISIBLE) VISIBLE else GONE
        listOf(exposureButton, filterButton, beautyButton).forEach { it.visibility = if (assisted) GONE else VISIBLE }
        aiLens.visibility = if (active && p?.phase !in listOf(GuideVisualPhase.ZOOM, GuideVisualPhase.ALIGNED, GuideVisualPhase.SETTLING)) VISIBLE else GONE
        zoomScroll.visibility = if (picker) GONE else VISIBLE
        if (active) updateAiLens()
        aiPicker.visibility = if (picker) VISIBLE else GONE
        val showFilmRow = show && !aiPaused && analysisAvailable
        val planId = p?.filterPlanId
        val recommendations = filterState.recommendations
        val firstReason = recommendations.firstOrNull()?.reasonCode
        val cloudFilm = firstReason == "cloud" || firstReason == "cloud_original"
        val validComparison = aiEnabled && guideLensAvailable && !aiPaused && analysisAvailable &&
            p?.phase == GuideVisualPhase.ALIGNED && !p.uncertain && (planId != null || !cloudFilm)
        val offers = if (validComparison) filterState.alignedPaletteOffers else emptyList()
        if (paletteOffers != offers || palettePlan != planId) {
            val newBatch = palettePlan != planId || offers.size != paletteOffers.size || !offers.containsAll(paletteOffers)
            paletteOffers = offers
            palettePlan = planId
            if (newBatch) lastPaletteOffer = null
            if (activeTool == Tool.PALETTE && openedOffer != null && (newBatch || openedOffer?.presetId != filterState.recipe.presetId)) {
                closeTool()
                return
            }
        }
        val hasFilms = showFilmRow && validComparison && (recommendations.isNotEmpty() ||
            p?.source == GuideSource.MODEL_FRAMING && !aiCloud)
        // The cloud session only supplies this key while the same comparison can still be verified.
        val holdingFilms = showFilmRow && !hasFilms && planId != null && planId == displayedFilmPlan &&
            when (p?.phase) {
                GuideVisualPhase.RECOVERING, GuideVisualPhase.ALIGN, GuideVisualPhase.HOLD_STILL, GuideVisualPhase.ALIGNED -> true
                else -> false
            }
        val editing = activeTool == Tool.PALETTE && (openedOffer == null || validComparison) && !busy && remainingSeconds == 0 &&
            quickPanel.visibility != VISIBLE && guideSession.visibility != VISIBLE
        displayLiveFilms(hasFilms, holdingFilms, planId, editing)
        paletteButton.visibility = if (trayVisible) GONE else VISIBLE
        val offerZoom = show && !aiPaused && canApply && p?.phase == GuideVisualPhase.ZOOM && !p.uncertain
        applyZoom.visibility = if (offerZoom) VISIBLE else GONE
        if (offerZoom) {
            val target = formatZoom(recommendedZoom)
            val caption = "推荐  $target"
            if (applyZoom.text.toString() != caption) {
                applyZoom.text = SpannableString(caption).apply {
                    setSpan(android.text.style.ForegroundColorSpan(ice), 4, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(RelativeSizeSpan(1.16f), 4, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                applyZoom.contentDescription = "采用建议倍率 $target"
                applyZoom.setPadding(dp(15), 0, dp(15), 0)
            }
        }
        val canRetry = show && (aiPaused || p?.phase == GuideVisualPhase.PAUSED || p?.phase == GuideVisualPhase.LOST)
        recoveryActions.visibility = if (canRetry) VISIBLE else GONE
        basic.visibility = if (p?.phase == GuideVisualPhase.LOST && !aiPaused) VISIBLE else GONE
        retry.text = if (aiPaused) "继续构图" else if (p?.phase == GuideVisualPhase.LOST) "重新识别" else "重试"
        if (picker) {
            status.text = "选择 AI 模式"
            guidePill.contentDescription = "选择 AI 模式"
        } else if (hasFilms) {
            val selected = filterState.recipe.presetId
            val best = recommendations.firstOrNull()?.presetId ?: filterState.liveFilmChoices[1]
            val message = when {
                filterState.recipe.hasPaletteAdjustment -> "已微调「${context.getString(selected.titleResource())}」 ${(filterState.recipe.intensity * 100).roundToInt()}%"
                selected != FilterPresetId.NATURAL -> "已对齐，使用「${context.getString(selected.titleResource())}」拍摄"
                best == FilterPresetId.NATURAL -> "已对齐，建议保留原图"
                else -> "已对齐，推荐「${context.getString(best.titleResource())}」滤镜"
            }
            if (status.text != message) status.text = message
            val detail = if (hasReviewLooks) "拍后可试选滤镜。" else ""
            guidePill.contentDescription = "$message。$detail$recommendationReason。查看本次辅助"
        } else if (holdingFilms && p?.phase == GuideVisualPhase.ALIGNED) {
            status.text = "正在复核当前取景"
            guidePill.contentDescription = "正在复核当前取景，滤镜暂不可选。查看本次辅助"
        }
        guidePill.visibility = if (picker || show && status.text.isNotBlank()) VISIBLE else GONE
        guidePill.isClickable = show
        guidePill.isFocusable = show
        val icon = if (hasFilms) CameraIcon.CHECK else CameraIcon.SCAN
        if (guideIcon.tag != icon) {
            guideIcon.tag = icon
            guideIcon.setImageDrawable(CameraIconDrawable(icon, ice, dp(16)))
        }
        val wheelOpen = activeTool == Tool.ZOOM && aiEnabled && guideLensAvailable && !busy && !aiPaused
        if (wheelOpen && p?.recommendedZoom != null) guidePill.visibility = VISIBLE
        overlay.guideVisible = (show || wheelOpen) && !aiPaused
        positionZoomRail(offerZoom || hasFilms || holdingFilms)
        updateGuideWidth()
    }

    private fun currentPaletteOffer(): FilterRecommendation? {
        val id = filterState.recipe.presetId
        lastPaletteOffer?.takeIf { it in paletteOffers && it.presetId == id }?.let { return it }
        if (filterState.selectionSource != FilterSelectionSource.AUTO_RECOMMENDATION || filterState.userLocked) return null
        return paletteOffers.firstOrNull { it.presetId == id }
    }

    private fun openPalette(offer: FilterRecommendation) {
        if (!liveFilmsSelectable || offer !in paletteOffers) return
        // Reopening this confirmed recipe is navigation. Only a new choice records a preference.
        val reopen = currentPaletteOffer() == offer
        val accepted = if (reopen) actions.resumeRecommendation(offer) else actions.selectRecommendation(offer)
        if (!accepted) return
        if (!liveFilmsSelectable || offer !in paletteOffers) return
        lastPaletteOffer = offer
        openedOffer = offer
        openTool(Tool.PALETTE)
    }

    private fun openManualPalette() {
        if (!ready || busy || remainingSeconds > 0) return
        choosingAi = false
        openedOffer = null
        lastPaletteOffer = null
        actions.beginManualPalette()
        openTool(Tool.PALETTE)
        renderAiEntry()
    }

    private fun floatingFilmRow() = actionRow(48).apply { leftMargin = dp(62); rightMargin = dp(62) }

    private fun positionTrayShutter(trayHeight: Int, screenHeight: Int) {
        if (captures.parent === trayCameraControls) {
            val margin = trayHeight + dp(if (screenHeight < dp(690)) 11 else 17)
            val captureParams = captures.layoutParams as LayoutParams
            val modeParams = photoMode.layoutParams as LayoutParams
            if (captureParams.bottomMargin != margin) captures.layoutParams = captureParams.apply { bottomMargin = margin }
            val modeMargin = margin + captureParams.height + dp(2)
            if (modeParams.bottomMargin != modeMargin) photoMode.layoutParams = modeParams.apply { bottomMargin = modeMargin }
        }
    }

    private fun setTrayVisible(visible: Boolean) {
        if (trayVisible == visible) return
        trayVisible = visible
        shutterFace.assisted = visible || (choosingAi || aiEnabled) && guideLensAvailable
        if (visible) {
            paletteTray.mountRail()
            liveFilms.background = null
            aiButton.layoutParams = place(48, 48, Gravity.TOP or Gravity.LEFT).apply { leftMargin = dp(8) }
            if (!landscape) {
                dock.visibility = INVISIBLE
                captures.translationY = 0f
                mount(trayCameraControls, captures, place(-1, 70, Gravity.BOTTOM))
                mount(trayCameraControls, photoMode, dockModePosition().apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL })
            }
        } else {
            paletteTray.hide()
            trayGlass.clearFrame()
            (liveFilms.parent as? android.view.ViewGroup)?.removeView(liveFilms)
            // Insert below toolLayer so an inactive comparison row cannot intercept tool gestures.
            finderArea.addView(liveFilms, finderArea.indexOfChild(toolLayer), floatingFilmRow())
            liveFilms.background = aiGlass()
            aiButton.layoutParams = corner(Gravity.RIGHT, if ((choosingAi || aiEnabled) && guideLensAvailable) 8 else 60)
            if (!landscape) {
                mount(dock, captures, place(-1, 70, Gravity.TOP))
                mount(dock, photoMode, dockModePosition())
                positionDockCaptures()
                photoMode.translationY = 0f
                photoMode.visibility = if (activeTool == null) VISIBLE else GONE
                flip.visibility = VISIBLE
                thumbnail.visibility = VISIBLE
                dock.visibility = if (quickPanel.visibility == VISIBLE) INVISIBLE else VISIBLE
            }
        }
    }

    private fun displayLiveFilms(selectable: Boolean, holding: Boolean, planId: String?, editing: Boolean = false) {
        if (selectable) {
            if (displayedFilmState != filterState || displayedFilmPlan != planId) {
                liveFilmCards.update(filterState, true, includeOriginal = true)
            }
            displayedFilmState = filterState
            displayedFilmPlan = planId
        } else if (!holding && !editing && displayedFilmState != null) {
            liveFilmCards.clearFrames()
            displayedFilmState = null
            displayedFilmPlan = null
        }
        liveFilmsSelectable = selectable
        val verifiedTray = editing || selectable && paletteOffers.isNotEmpty()
        if (wantsTraySample && !verifiedTray) trayGlass.clearFrame()
        wantsTraySample = verifiedTray
        // Keep a briefly unverified cloud plan's disabled cards at their existing coordinates.
        setTrayVisible(verifiedTray || holding && trayVisible)
        if (trayVisible) {
            paletteTray.show(editing, currentPaletteOffer() != null, selectable)
            if (!landscape) {
                val chrome = if (editing) GONE else VISIBLE
                photoMode.visibility = chrome
                flip.visibility = chrome
                thumbnail.visibility = chrome
            }
        }
        liveFilmCards.setSelectionEnabled(selectable)
        liveFilmCards.setActive(selectable)
        liveFilms.alpha = if (holding) .58f else 1f
        val description = if (holding) "推荐滤镜，正在核对取景，暂不可选" else "选择推荐滤镜"
        if (liveFilms.contentDescription != description) liveFilms.contentDescription = description
        liveFilms.visibility = if (selectable || holding) VISIBLE else GONE
    }

    private fun openGuideSession() {
        guideSession.show()
        setBackgroundAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        updateGuideSession()
        updateGuide(canApplyZoom)
    }

    private fun closeGuideSession() {
        guideSession.visibility = GONE
        setBackgroundAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO)
        updateGuide(canApplyZoom)
        guidePill.requestFocus()
    }

    private fun updateGuideSession() {
        val target = when (val label = overlay.state?.target?.label) {
            null -> "待点选"
            "person" -> "人物"
            "laptop" -> "笔记本电脑"
            "tv" -> "显示器"
            "keyboard" -> "键盘"
            "cup" -> "杯子"
            "bottle" -> "瓶子"
            "potted plant" -> "盆栽"
            else -> label
        }
        guideSession.update(guidancePresentation?.phase, target, aiPaused, poseEnabled, poseAvailable, recommendationReason)
    }

    private fun updateGuideWidth() {
        if (finderArea.width > 0) status.maxWidth = (finderArea.width - dp(if (trayVisible) 164 else 76)).coerceAtLeast(dp(32))
    }

    fun updateFilter(state: FilterUiState, analysisAvailable: Boolean) {
        this.analysisAvailable = analysisAvailable
        if (state.recipe != filterState.recipe) {
            val filter = if (state.recipe.isNoOp) null else SrgbMatrixFilter.colorFilter(state.recipe)
            trayGlass.colorFilter = filter
            quickPanel.setBackdropFilter(filter)
        }
        filterState = state
        filterTray.update(state, analysisAvailable, showAll = activeTool == Tool.FILMS)
        val rec = state.recommendations.firstOrNull { it.presetId == state.recipe.presetId } ?: state.recommendations.firstOrNull()
        recommendationReason = rec?.let {
            it.reasonText.ifBlank { context.getString(filterReasonResource(it.reasonCode)) }
        }.orEmpty()
        updateGuideSession()
        val selected = state.recipe.presetId
        val title = context.getString(selected.titleResource())
        filterButton.contentDescription = "滤镜：$title"
        filterButton.setImageDrawable(iconDrawable(CameraIcon.FILTER, if (state.recipe.isNoOp) ink else gold))
        palette.showLook(selected)
        paletteTray.showRecipe(state.recipe, state.resetIntensity)
        if (activeTool == Tool.FILMS) adjustmentRuler?.visibility = if (selected != FilterPresetId.NATURAL) VISIBLE else GONE
        enabled(intensity, selected != FilterPresetId.NATURAL || state.recipe.hasPaletteAdjustment)
        if (!intensity.isPressed) intensity.progress = (100 * state.recipe.intensity).roundToInt()
        intensityLabel.text = "浓度 " + context.getString(R.string.filter_percent, intensity.progress)
        updateGuide(canApplyZoom)
    }

    fun submitFilterFrame(bitmap: Bitmap, timestampMs: Long) {
        quickPanel.updateBackdrop(bitmap, frame)
        if (wantsTraySample && frame.width > 0 && frame.height > 0) {
            trayGlass.updateFrame(bitmap, frame.width, frame.height)
        }
        if (liveFilmsSelectable) liveFilmCards.submitFrame(bitmap, timestampMs)
        else if (needsFilterFrames) filterTray.submitFrame(bitmap, timestampMs)
    }
    fun clearFilterFrames() {
        if (activeTool == Tool.PALETTE && openedOffer != null) closeTool()
        lastPaletteOffer = null
        quickPanel.clearBackdrop()
        trayGlass.clearFrame()
        displayLiveFilms(false, false, null, activeTool == Tool.PALETTE)
        filterTray.clearFrames()
        liveFilmCards.clearFrames()
    }
    fun closeFilterPreviews() { quickPanel.clearBackdrop(); trayGlass.clearFrame(); filterTray.close(); liveFilmCards.close() }

    fun updateExposure(value: Float) {
        exposureButton.setImageDrawable(iconDrawable(CameraIcon.EXPOSURE, if (abs(value) > .01f) gold else ink))
        exposureButton.contentDescription = "调整曝光，当前${exposureLabel.text}"
        enabled(exposureButton, ready && !busy && remainingSeconds == 0 && exposure.isEnabled)
    }

    private fun updateAiLens() {
        val mode = if (aiCloud) "云端" else "端侧"
        val plan = guidancePresentation?.takeIf { !it.uncertain && it.source == GuideSource.MODEL_FRAMING }
        val suggestion = plan?.recommendedZoom
        val caption = if (suggestion != null && abs(suggestion / lastZoom - 1f) > .015f)
            "$mode · 当前 ${formatZoom(lastZoom)} · 建议 ${formatZoom(suggestion)}"
        else "$mode · 当前 ${formatZoom(lastZoom)}"
        if (aiLens.text != caption) aiLens.text = caption
    }

    fun updateZoom(ratio: Float, min: Float, max: Float, enabled: Boolean) {
        lastZoom = ratio
        val guide = guidancePresentation
        if (guide?.recommendedZoom != null && (guide.phase == GuideVisualPhase.ZOOM || guide.phase == GuideVisualPhase.SETTLING)) {
            overlay.presentation = guide.copy(cropFrame = com.example.ai_camera.guidance.calibratedCrop(ratio, guide.recommendedZoom))
        }
        if (aiEnabled) updateAiLens()
        zoom.minZoom = min
        zoom.maxZoom = max
        if (activeTool == Tool.ZOOM) {
            val deck = if (landscape) inlinePanel else modeAdjustment
            (deck.getChildAt(deck.childCount - 1) as? LinearLayout)?.let(::shadeZoomStops)
        }
        val values = buildList {
            val outer = minOf(max, 50f)
            listOf(min, 1f, 2f, 5f, 10f, outer).filterTo(this) { it in min..max }
        }.distinct()
        if (values != presetValues) {
            presetValues = values
            zoomRail.removeAllViews()
            zoomButtons.clear()
            values.forEach { value ->
                val b = button(formatZoom(value)) {
                    if (closestPreset() == value) toggle(Tool.ZOOM) else actions.presetZoom(value)
                }.apply {
                    setOnLongClickListener { toggle(Tool.ZOOM); true }
                    var downY = 0f
                    var opened = false
                    setOnTouchListener { _, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> { downY = event.rawY; opened = false }
                            MotionEvent.ACTION_MOVE -> if (!opened && downY - event.rawY > dp(15)) {
                                opened = true
                                cancelLongPress()
                                openTool(Tool.ZOOM)
                            }
                        }
                        opened
                    }
                }
                zoomRail.addView(b, size(if (values.size > 4) 37 else 42, 44))
                zoomButtons.add(value to b)
            }
        }
        val selectedStop = closestPreset()
        zoomButtons.forEach { (value, b) ->
            val selected = value == selectedStop
            b.text = if (selected) formatZoom(ratio) else formatZoom(value).removeSuffix("×")
            b.setTextColor(if (selected) gold else ink)
            b.isEnabled = enabled
            b.contentDescription = if (selected) "当前变焦 ${formatZoom(ratio)}，上滑精细调节" else "变焦至 ${formatZoom(value)}"
        }
        positionZoomRail(compactZoomRail)
        zoomRail.alpha = if (enabled) 1f else .45f
    }

    private var compactZoomRail = false

    private fun positionZoomRail(compact: Boolean) {
        compactZoomRail = compact
        val params = zoomScroll.layoutParams as? LayoutParams ?: return
        val gravity = when {
            trayVisible -> Gravity.TOP or Gravity.RIGHT
            compact -> Gravity.BOTTOM or Gravity.LEFT
            else -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        if (params.gravity != gravity) {
            params.gravity = gravity
            params.leftMargin = if (compact || trayVisible) dp(8) else dp(68)
            params.rightMargin = params.leftMargin
            zoomScroll.layoutParams = params
        }
        val selected = closestPreset()
        for ((value, button) in zoomButtons) button.visibility = if (!compact || selected == value) VISIBLE else GONE
    }

    private fun closestPreset() = presetValues.minByOrNull { abs(kotlin.math.ln(it / lastZoom)) }

    fun showFocus(x: Float, y: Float) {
        focusRing.animate().cancel()
        focusRing.x = (x - dp(32)).coerceIn(0f, (frame.width - dp(64)).coerceAtLeast(0).toFloat())
        focusRing.y = (y - dp(32)).coerceIn(0f, (frame.height - dp(64)).coerceAtLeast(0).toFloat())
        focusRing.visibility = VISIBLE
        focusRing.alpha = 1f
        focusRing.scaleX = 1.15f
        focusRing.scaleY = 1.15f
        focusRing.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(150).withEndAction {
            focusRing.animate().alpha(0f).setStartDelay(700).setDuration(220).withEndAction { focusRing.visibility = GONE }.start()
        }.start()
    }

    fun navigateBack(): Boolean = (guideSession.visibility == VISIBLE && guideSession.popHelp()) || quickPanel.back() || closeTool()

    fun closeTool(): Boolean {
        if (guideSession.visibility == VISIBLE) { closeGuideSession(); return true }
        if (choosingAi) { choosingAi = false; renderAiEntry(); updateGuide(canApplyZoom); return true }
        if (closeQuickControls()) return true
        if (activeTool == null) return false
        activeTool = null
        openedOffer = null
        needsFilterFrames = false
        inlinePanel.removeAllViews()
        adjustmentRuler = null
        comparison.setFrames(null, null)
        filterTray.setActive(false)
        toolLayer.visibility = GONE
        photoMode.visibility = VISIBLE
        modeAdjustment.visibility = GONE
        finderControls.visibility = VISIBLE
        more.rotation = 0f
        more.contentDescription = "展开快捷设置"
        updateGuide(canApplyZoom)
        return true
    }

    /** Tap the picture or the same control to finish an inline adjustment. */
    private fun toggle(tool: Tool) {
        if (tool == activeTool) closeTool() else openTool(tool)
    }

    private fun openTool(tool: Tool) {
        closeQuickControls()
        if (tool != Tool.PALETTE) openedOffer = null
        activeTool = tool
        if (tool == Tool.PALETTE) modeAdjustment.visibility = GONE
        continueOnWheel = tool == Tool.ZOOM && fingerOnPresets
        comparison.progress = 56
        toolLayer.contentDescription = when (tool) {
            Tool.ZOOM -> "收起变焦滚轮"
            Tool.PALETTE -> null
            else -> "完成调整，返回取景"
        }
        needsFilterFrames = tool == Tool.FILMS
        toolLayer.isClickable = tool != Tool.PALETTE
        if (!needsFilterFrames) comparison.setFrames(null, null)
        filterTray.setActive(needsFilterFrames)
        finderControls.visibility = GONE
        toolLayer.visibility = if (tool == Tool.PALETTE) GONE else VISIBLE
        if (tool != Tool.PALETTE) renderSheet()
        updateGuide(canApplyZoom)
    }

    private fun renderSheet() {
        val tool = activeTool ?: return
        inlinePanel.removeAllViews()
        modeAdjustment.removeAllViews()
        adjustmentRuler = null
        photoMode.visibility = GONE
        modeAdjustment.visibility = if (landscape) GONE else VISIBLE
        val deck = if (landscape) inlinePanel else modeAdjustment
        when (tool) {
            Tool.ZOOM -> {
                val wheel = FrameLayout(context)
                inlinePanel.addView(wheel, size(-1, if (landscape) 72 else 110))
                mount(wheel, zoom, place(-1, -1, Gravity.FILL))
                mount(wheel, zoomLabel, place(-1, 30, Gravity.TOP).apply { topMargin = dp(24) })
                guidancePresentation?.recommendedZoom?.takeIf { aiEnabled && it > 0f }?.let { target ->
                    val suggestion = text("建议 ${formatZoom(target)}", 13f, ice)
                    wheel.addView(suggestion, place(-1, 22, Gravity.TOP).apply { topMargin = dp(50) })
                }
                val stops = row().apply { gravity = Gravity.CENTER; setBackgroundColor(surface) }
                deck.addView(stops, size(-1, 44))
                presetValues.forEach { value ->
                    val stop = button(formatZoom(value).removeSuffix("×")) { actions.presetZoom(value) }
                    stop.tag = value
                    stops.addView(stop, weighted(44))
                }
                shadeZoomStops(stops)
            }
            Tool.EXPOSURE -> addRuler(deck, exposure, exposureLabel, "重置曝光补偿") { exposure.choose(-hardware.exposureMin) }
            Tool.BEAUTY -> {
                inlinePanel.addView(text("美颜", 14f).apply { setBackgroundColor(glass) }, size(-1, 40))
                addRuler(deck, beautyRuler, beautyLabel, "重置美颜强度") { beautyRuler.choose(0) }
            }
            Tool.FILMS -> {
                val title = row().apply { setBackgroundColor(glass) }
                title.addView(text("滤镜", 15f), weighted(48))
                title.addView(button("调色") { openManualPalette() }.apply {
                    contentDescription = "调整当前滤镜"
                }, weighted(48))
                title.addView(button("完成") { closeTool() }.apply {
                    contentDescription = "完成滤镜选择"
                }, weighted(48))
                inlinePanel.addView(title, size(-1, -2))
                filterTray.update(filterState, analysisAvailable, showAll = true)
                attach(inlinePanel, reelScroll, size(-1, -2))
                reelScroll.centerSelection()
                addRuler(deck, intensity, intensityLabel)
                adjustmentRuler?.visibility = if (filterState.recipe.presetId != FilterPresetId.NATURAL) VISIBLE else GONE
            }
            Tool.PALETTE -> {
                // Rendered by RecommendationPaletteTray, outside the ordinary tool deck.
            }
        }
    }

    private fun mount(parent: FrameLayout, child: View, params: LayoutParams) {
        (child.parent as? android.view.ViewGroup)?.removeView(child)
        parent.addView(child, params)
    }

    private fun shadeZoomStops(stops: LinearLayout) {
        for (i in 0 until stops.childCount) {
            val stop = stops.getChildAt(i) as? Button ?: continue
            stop.setTextColor(if (abs((stop.tag as Float) - lastZoom) < .05f) gold else ink)
        }
    }

    private fun addRuler(deck: LinearLayout, bar: PhotoRuler, label: TextView, resetLabel: String? = null, reset: () -> Unit = {}) {
        val box = FrameLayout(context).apply { setBackgroundColor(surface) }
        deck.addView(box, size(-1, 52))
        adjustmentRuler = box
        mount(box, bar, place(-1, -1, Gravity.FILL))
        label.setTextColor(ink)
        mount(box, label, place(-2, 24, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        if (resetLabel != null) {
            val control = iconButton(CameraIcon.RESET, resetLabel, reset)
            control.background = ripple(rounded(controlFill, 20))
            box.addView(control, place(38, 38, Gravity.LEFT or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(16) })
        }
    }

    private fun setMotion(on: Boolean) {
        if (on && !hardware.analysisAvailable) return
        if (on && hardware.hdrAutoSupported && hardware.hdrMode != PhotoHdr.AUTO) actions.setHdrMode(PhotoHdr.AUTO)
        actions.setMotionEnabled(on)
    }

    fun updateMotionEnabled(on: Boolean) {
        motionEnabled = on
        renderMotionButton()
        refreshQuickPanel()
    }

    private fun renderMotionButton() {
        val on = motionEnabled && hardware.analysisAvailable
        motion.setImageDrawable(iconDrawable(if (on) CameraIcon.MOTION else CameraIcon.MOTION_OFF, if (on) gold else ink))
        motion.contentDescription = if (hardware.analysisAvailable) "动态照片：" + (if (on) "开" else "关")
            else "动态照片：当前镜头不支持同时采集动态画面"
        motion.isSelected = on
    }

    private fun buildToolbar() {
        toolbar.removeAllViews()
        toolbar.contentDescription = when (toolbarPicker) {
            ToolbarPicker.FLASH -> "闪光灯模式"
            ToolbarPicker.HDR -> "HDR模式"
            ToolbarPicker.RATIO -> "选择照片画幅"
            null -> "相机工具栏"
        }
        when (toolbarPicker) {
            ToolbarPicker.FLASH -> PhotoFlash.entries.forEach { mode ->
                val selected = mode == hardware.flashMode
                val control = iconButton(flashGlyph(mode), "闪光灯：" + flashName(mode)) {
                    closeQuickControls()
                    actions.setFlashMode(mode)
                }
                control.isSelected = selected
                control.setImageDrawable(iconDrawable(flashGlyph(mode), if (selected) gold else ink))
                toolbar.addView(control, weighted(48))
            }
            ToolbarPicker.HDR -> PhotoHdr.entries.filter { it != PhotoHdr.AUTO || hardware.hdrAutoSupported }.forEach { mode ->
                val selected = mode == hardware.hdrMode
                val control = button("", if (selected) gold else ink) {
                    closeQuickControls()
                    if (motionEnabled && mode == PhotoHdr.ON) actions.setMotionEnabled(false)
                    actions.setHdrMode(mode)
                }.apply {
                    text = hdrWordmark(mode)
                    textSize = 18f
                    contentDescription = "HDR：" + hdrName(mode)
                    isSelected = selected
                }
                toolbar.addView(control, weighted(48))
            }
            ToolbarPicker.RATIO -> photoRatios.forEach { ratio ->
                val selected = ratio == photoRatio
                val label = photoRatioLabel(ratio, landscape)
                val control = button(label, if (selected) gold else ink) {
                    closeQuickControls()
                    actions.setPhotoRatio(ratio)
                    ratioButton.requestFocus()
                }.apply { isSelected = selected; contentDescription = "照片画幅：$label" }
                toolbar.addView(control, weighted(48))
            }
            null -> {
                toolbar.addView(flash, weighted(48))
                toolbar.addView(motion, weighted(48))
                toolbar.addView(more, weighted(48))
                toolbar.addView(ratioButton, weighted(48))
                toolbar.addView(hdr, weighted(48))
                toolbar.addView(colorStyle, weighted(48))
            }
        }
    }

    private fun openToolbarPicker(picker: ToolbarPicker) {
        closeTool()
        toolbarPicker = picker
        buildToolbar()
    }

    private fun toggleQuickTools() {
        if (quickPanel.visibility == VISIBLE) closeQuickControls() else openQuickTools()
    }

    internal val settingsOpen: Boolean get() = quickPanel.settingsOpen

    internal fun openQuickTools(settings: Boolean = false) {
        closeTool()
        quickPanel.open(settings)
        setBackgroundAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        refreshQuickPanel()
        dock.visibility = INVISIBLE
        more.rotation = 180f
        more.setImageDrawable(iconDrawable(CameraIcon.CHEVRON_DOWN, gold))
        more.contentDescription = "收起快捷设置"
        renderAvailability()
    }

    internal fun refreshQuickPanel() {
        if (quickPanel.visibility == VISIBLE) {
            quickPanel.update(hardware, photoRatio, timerSeconds, burstCount, front,
                motionEnabled, compositionGrid.visibility == VISIBLE)
        }
    }

    private fun closeQuickControls(): Boolean {
        if (toolbarPicker == null && quickPanel.visibility != VISIBLE) return false
        toolbarPicker = null
        quickPanel.dismiss()
        setBackgroundAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO)
        buildToolbar()
        dock.visibility = VISIBLE
        more.rotation = 0f
        more.setImageDrawable(iconDrawable(CameraIcon.CHEVRON_DOWN))
        more.contentDescription = "展开快捷设置"
        renderAvailability()
        return true
    }

    private fun setBackgroundAccessibility(importance: Int) {
        frame.importantForAccessibility = importance
        workArea.getChildAt(0).importantForAccessibility = importance
        trayCameraControls.importantForAccessibility = importance
        paletteTray.importantForAccessibility = importance
    }

    private fun flashGlyph(mode: PhotoFlash) = when (mode) {
        PhotoFlash.OFF -> CameraIcon.FLASH_OFF
        PhotoFlash.ON -> CameraIcon.FLASH
        PhotoFlash.AUTO -> CameraIcon.FLASH_AUTO
        PhotoFlash.TORCH -> CameraIcon.FLASH_TORCH
    }

    private fun hdrName(mode: PhotoHdr) = when (mode) {
        PhotoHdr.AUTO -> "自动"
        PhotoHdr.OFF -> "关闭"
        PhotoHdr.ON -> "开启"
    }

    private fun hdrWordmark(mode: PhotoHdr): CharSequence = when (mode) {
        PhotoHdr.ON -> "HDR"
        PhotoHdr.OFF -> SpannableString("HDR").apply {
            setSpan(StrikethroughSpan(), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        PhotoHdr.AUTO -> SpannableString("HDRA").apply {
            setSpan(RelativeSizeSpan(.56f), 3, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun flashName(mode: PhotoFlash) = when (mode) {
        PhotoFlash.OFF -> "关"
        PhotoFlash.AUTO -> "自动"
        PhotoFlash.ON -> "开"
        PhotoFlash.TORCH -> "常亮"
    }

    private fun enabled(view: View, enabled: Boolean) { view.isEnabled = enabled; view.alpha = if (enabled) 1f else .38f }
    private fun attach(parent: LinearLayout, child: View, params: LinearLayout.LayoutParams) {
        (child.parent as? android.view.ViewGroup)?.removeView(child)
        parent.addView(child, params)
    }
    private fun iconButton(icon: CameraIcon, label: String, click: () -> Unit) = ImageButton(context).apply {
        setImageDrawable(iconDrawable(icon))
        scaleType = ImageView.ScaleType.CENTER
        setPadding(0, 0, 0, 0)
        contentDescription = label
        background = ripple(rounded(Color.TRANSPARENT, 24))
        setOnClickListener { click() }
    }
    private fun button(title: String, color: Int = ink, action: () -> Unit) = Button(context).apply {
        text = title
        textSize = 13f
        isAllCaps = false
        setTextColor(color)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(3), 0, dp(3), 0)
        stateListAnimator = null
        background = ripple(rounded(Color.TRANSPARENT, 24))
        setOnClickListener { action() }
    }
    private fun text(value: String, size: Float, color: Int = ink) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER; includeFontPadding = false
    }
    private fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun iconDrawable(icon: CameraIcon, tint: Int = ink) = CameraIconDrawable(icon, tint, dp(23))
    private fun modeButton(label: String, icon: CameraIcon, tint: Int, click: () -> Unit) = button(label, ink, click).apply {
        setPadding(dp(8), 0, dp(8), 0)
        setCompoundDrawablesWithIntrinsicBounds(CameraIconDrawable(icon, tint, dp(16)), null, null, null)
        compoundDrawablePadding = dp(4)
    }
    private fun aiGlass() = rounded(if (dark) CameraSpectrum.glass else glass, 30).apply { setStroke(dp(1), glassEdge) }
    private fun actionRow(height: Int) = place(-2, height, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(8) }
    private fun finderBackground(assist: Boolean): android.graphics.drawable.Drawable {
        val inset = dp(4)
        val disk = if (assist) {
            val ring = GradientDrawable(GradientDrawable.Orientation.TL_BR, CameraSpectrum.ring).apply {
                gradientType = GradientDrawable.SWEEP_GRADIENT
                shape = GradientDrawable.OVAL
            }
            LayerDrawable(arrayOf(ring, InsetDrawable(rounded(if (dark) 0xff18202b.toInt() else 0xfff3fbfc.toInt(), 25), dp(2))))
        } else rounded(glass, 25)
        return RippleDrawable(ColorStateList.valueOf(colors.ripple), InsetDrawable(disk, inset), rounded(Color.WHITE, 25))
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun ripple(content: GradientDrawable) = RippleDrawable(ColorStateList.valueOf(colors.ripple), content, rounded(Color.WHITE, 24))
    private fun dp(v: Int) = if (v < 0) v else (v * resources.displayMetrics.density).roundToInt()
    private fun size(w: Int, h: Int) = LinearLayout.LayoutParams(dp(w), dp(h))
    private fun weighted(h: Int) = LinearLayout.LayoutParams(0, dp(h), 1f)
    private fun place(w: Int, h: Int, gravity: Int) = LayoutParams(dp(w), dp(h), gravity)
    private fun corner(side: Int, offset: Int) = place(48, 48, Gravity.BOTTOM or side).apply {
        bottomMargin = dp(offset); leftMargin = dp(16); rightMargin = dp(16)
    }

    override fun onDetachedFromWindow() {
        needsFilterFrames = false
        if (heldShutter) { heldShutter = false; actions.stopBurst() }
        closeFilterPreviews()
        super.onDetachedFromWindow()
    }

}
