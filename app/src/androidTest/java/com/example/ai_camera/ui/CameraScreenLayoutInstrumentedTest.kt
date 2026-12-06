package com.example.ai_camera.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.ContextThemeWrapper
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.TextView
import com.example.ai_camera.camera.PhotoHdr
import com.example.ai_camera.camera.PhotoFlash
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.R
import com.example.ai_camera.filter.FilterController
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterUiState
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.guidance.GuideSource
import com.example.ai_camera.guidance.GuideVisualPhase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/** Native measure/layout only: no camera, window, screen wake or real-scene rendering is required. */
@Suppress("DEPRECATION")
class CameraScreenLayoutInstrumentedTest : InstrumentationTestCase() {
    private data class Size(val width: Int, val height: Int) {
        val landscape get() = width > height
        val name get() = "${if (landscape) "landscape" else "portrait"}_${width}x$height"
    }

    fun testPortraitAndLandscapeFilterTrayPreservesViewfinderAndShutter() {
        val samples = listOf(Size(320, 568), Size(360, 640), Size(393, 852), Size(412, 915),
            Size(640, 360), Size(852, 393), Size(915, 412), Size(960, 600))
        val output = File(instrumentation.targetContext.filesDir, "layout-compat-v040").apply { mkdirs() }
        val results = JSONArray()
        try {
            samples.forEach { size ->
                instrumentation.runOnMainSync {
                    val configuration = Configuration(instrumentation.targetContext.resources.configuration).apply {
                        orientation = if (size.landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                        screenWidthDp = size.width; screenHeightDp = size.height
                        smallestScreenWidthDp = minOf(size.width, size.height)
                        densityDpi = 160; fontScale = 1f
                    }
                    val configured = instrumentation.targetContext.createConfigurationContext(configuration)
                    val context = ContextThemeWrapper(configured, R.style.Theme_AI_Camera)
                    val screen = CameraScreen(context, CameraScreen.Actions({}, {}, {}, {}, {}, {}, {}))
                    try {
                        screen.permissionHint.visibility = View.GONE
                        screen.updateCameraAvailability(ready = true, front = false, busy = false)
                        val entry = descendants(screen).first { it.contentDescription == "滤镜" }
                        val toolbarControls = descendants(screen).filter {
                            it.contentDescription?.toString() in setOf("闪光灯：关", "展开快捷设置", "动态照片：关", "色彩风格：生动，点按切换")
                        }
                        assertEquals(4, toolbarControls.size)
                        val now = SystemClock.uptimeMillis()
                        screen.updateFilter(FilterUiState(recommendations = FilterPresetId.entries.map {
                            FilterRecommendation(it, .8f, .8f, "PREFERENCE_WARMUP", createdAtMs = now)
                        }), true)
                        layout(screen, size)
                        val closedPreview = rect(screen, screen.preview)
                        checkPreviewAndShutter(screen, size)
                        screenshot(screen, output, "${size.name}_closed.png")
                        assertTrue("${size.name}: real filter control click", entry.performClick())
                        layout(screen, size)
                        checkPreviewAndShutter(screen, size)
                        val preview = rect(screen, screen.preview)
                        val shutter = rect(screen, screen.shutter)
                        val tray = descendants(screen).filterIsInstance<FilterRecommendationTray>().single { it.parent is CameraFilmReel }
                        val cards = (0 until tray.childCount).map { tray.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
                        assertEquals("${size.name}: manual film reel exposes all available recipes", (if (FilterUiState().canPreviewFilm) com.example.ai_camera.filter.LookCatalog.availablePresets else com.example.ai_camera.filter.LookCatalog.presets).size, cards.size)
                        assertTrue("${size.name}: tray must have visible, measured bounds", tray.width > 0 && tray.height > 0)
                        val sheet = tray.parent as CameraFilmReel
                        val sheetBounds = rect(screen, sheet)
                        assertTrue("${size.name}: filter sheet must be inside the screen", Rect(0, 0, size.width, size.height).contains(sheetBounds))
                        assertEquals("${size.name}: opening filters preserves the optical viewport", closedPreview, preview)
                        assertFalse("${size.name}: filter sheet overlaps shutter: $sheetBounds / $shutter", Rect.intersects(sheetBounds, shutter))
                        toolbarControls.forEach { control ->
                            val bounds = rect(screen, control)
                            assertTrue("${size.name}: top control stays inside screen: ${control.contentDescription} $bounds",
                                Rect(0, 0, size.width, size.height).contains(bounds))
                            assertFalse("${size.name}: top control overlaps filter sheet: ${control.contentDescription} $bounds / $sheetBounds",
                                Rect.intersects(bounds, sheetBounds))
                        }
                        val filmScroll = sheet
                        assertTrue("${size.name}: first card centers on the shutter axis", abs(sheetBounds.centerX() - rect(screen, cards.first()).centerX()) <= 1)
                        val strength = descendants(screen).single { it.contentDescription == "滤镜强度" }
                        assertEquals("Original photo has no strength adjustment", View.GONE, (strength.parent as View).visibility)
                        filmScroll.scrollTo(tray.width, 0)
                        assertTrue("${size.name}: last card also reaches the center", abs(sheetBounds.centerX() - rect(screen, cards.last()).centerX()) <= 1)
                        screenshot(screen, output, "${size.name}_filter_open.png")
                        results.put(JSONObject().put("sizeDp", "${size.width}x${size.height}")
                            .put("orientation", if (size.landscape) "landscape" else "portrait")
                            .put("densityDpi", 160).put("previewClosed", closedPreview.toShortString())
                            .put("previewOpen", preview.toShortString()).put("shutter", shutter.toShortString())
                            .put("filterSheet", sheetBounds.toShortString()).put("visibleCandidates", cards.size)
                            .put("status", "passed"))
                        assertTrue(screen.closeTool())
                        layout(screen, size)
                        assertEquals("${size.name}: collapsing restores original viewport", closedPreview, rect(screen, screen.preview))
                    } finally { screen.closeTool(); screen.closeFilterPreviews() }
                }
            }
        } finally {
            File(output, "report.json").writeText(JSONObject().put("scope", "Offscreen native View measure/layout at 1x density and default font; black PreviewView has no camera. Screenshots do not establish camera stream quality or physical display presentation.")
                .put("samples", results).toString(2))
        }
    }

    fun testAlignedFinderShowsOriginalAndTwoTappableLooks() {
        instrumentation.runOnMainSync {
            val controller = FilterController()
            lateinit var screen: CameraScreen
            screen = CameraScreen(instrumentation.targetContext, CameraScreen.Actions(
                toggleAi = {}, resetTarget = {}, presetZoom = {}, capture = {}, switchLens = {}, permission = {},
                selectFilter = { controller.selectPreset(it); screen.updateFilter(controller.currentState(), true) },
            ))
            try {
                screen.updateCameraAvailability(true, false, false)
                screen.updateAi(true)
                screen.updateFilter(controller.currentState(), true)
                screen.updateGuidancePresentation(GuidancePresentation(GuideVisualPhase.ALIGNED,
                    message = "已对齐", source = GuideSource.MODEL_FRAMING))
                val row = descendants(screen).single { it.contentDescription == "选择推荐滤镜" }
                val tray = descendants(row).filterIsInstance<FilterRecommendationTray>().single()
                fun labels() = (0 until tray.childCount).map(tray::getChildAt).filter { it.visibility == View.VISIBLE }
                    .map { it.contentDescription.toString().substringBefore('，') }
                assertEquals(View.VISIBLE, row.visibility)
                assertEquals(listOf("原图", "负片", "自然"), labels())
                assertTrue(tray.getChildAt(0).isSelected)
                val ranked = listOf(FilterPresetId.GOLD_200, FilterPresetId.PROVIA_100F, FilterPresetId.EKTAR_100)
                controller.publishAlignedLooks(ranked.map {
                    FilterRecommendation(it, .9f, .9f, "daylight", createdAtMs = SystemClock.uptimeMillis(), strength = .64f)
                })
                screen.updateFilter(controller.currentState(), true)
                assertEquals(listOf("原图", "金色日光", "晴空"), labels())
                assertEquals("已对齐，推荐「金色日光」滤镜", screen.status.text.toString())
                assertTrue(tray.getChildAt(0).isSelected)
                assertTrue(tray.getChildAt(2).performClick())
                assertEquals("已对齐，使用「晴空」拍摄", screen.status.text.toString())
                assertTrue(tray.getChildAt(2).isSelected)
                assertEquals(FilterPresetId.PROVIA_100F, controller.freezeForCapture().presetId)
                assertEquals(.64f, controller.freezeForCapture().intensity, 0f)
                tray.getChildAt(0).performClick()
                assertTrue(controller.freezeForCapture().isNoOp)
                assertEquals("已对齐，推荐「金色日光」滤镜", screen.status.text.toString())
            } finally { screen.closeFilterPreviews() }
        }
    }

    fun testCloudCardsHoldPositionWithoutAcceptingTapsUntilTheSameViewIsVerified() {
        instrumentation.runOnMainSync {
            val selected = mutableListOf<FilterPresetId>()
            var shots = 0
            val screen = CameraScreen(instrumentation.targetContext, CameraScreen.Actions(
                toggleAi = {}, resetTarget = {}, selectFilter = { selected += it }, presetZoom = {},
                capture = { shots++ }, switchLens = {}, permission = {},
            ))
            val recommendation = FilterRecommendation(FilterPresetId.MONO, 1f, 1f, "cloud",
                createdAtMs = SystemClock.uptimeMillis(), strength = .65f)
            val looks = FilterUiState(recommendations = listOf(recommendation))
            fun phase(value: GuideVisualPhase, plan: String? = "A") {
                screen.updateGuidancePresentation(GuidancePresentation(value, message = value.name,
                    uncertain = value == GuideVisualPhase.RECOVERING, filterPlanId = plan))
            }
            fun shown(view: View) = generateSequence(view) { it.parent as? View }.all { it.visibility == View.VISIBLE }
            try {
                screen.permissionHint.visibility = View.GONE
                screen.updateCameraAvailability(true, false, false)
                screen.shutter.isEnabled = true // MainActivity enables capture when CameraX reports ready.
                screen.updateAi(true)
                val row = descendants(screen).single { it.contentDescription == "选择推荐滤镜" }
                val tray = descendants(row).filterIsInstance<FilterRecommendationTray>().single()
                phase(GuideVisualPhase.RECOVERING)
                screen.updateFilter(looks, true)
                assertFalse(shown(row))
                phase(GuideVisualPhase.ALIGNED)
                layout(screen, Size(900, 1600))
                val card = tray.getChildAt(1)
                val title = card.contentDescription
                val originalBounds = rect(screen, card)
                assertTrue(shown(card) && card.isEnabled)
                card.performClick()
                assertEquals(listOf(FilterPresetId.MONO), selected)

                // Withdrawing the usable recipes can arrive before the recovering presentation.
                screen.updateFilter(FilterUiState(), true)
                phase(GuideVisualPhase.RECOVERING)
                layout(screen, Size(900, 1600))
                assertTrue(shown(card))
                assertEquals(title, card.contentDescription)
                assertEquals(originalBounds, rect(screen, card))
                assertTrue(row.alpha < 1f)
                assertFalse(card.isEnabled)
                assertFalse(card.isClickable)
                card.performClick()
                tray.selectCard(card)
                assertTrue(shown(screen.shutter) && screen.shutter.isEnabled)
                screen.shutter.performClick()
                assertEquals(1, shots)
                assertEquals(1, selected.size)
                phase(GuideVisualPhase.HOLD_STILL)
                screen.updateFilter(looks, true)
                card.performClick()
                assertEquals(1, selected.size)
                phase(GuideVisualPhase.ALIGNED)
                assertTrue(shown(card) && card.isEnabled)
                card.performClick()
                assertEquals(2, selected.size)

                phase(GuideVisualPhase.RECOVERING, "B")
                assertFalse(shown(card))
                card.performClick()
                phase(GuideVisualPhase.RECOVERING, "A")
                assertFalse(shown(row))
                phase(GuideVisualPhase.ALIGNED, null)
                assertFalse(shown(row))
                phase(GuideVisualPhase.ALIGNED)
                assertTrue(shown(row))
                screen.updateLook(true, 0)
                assertFalse(shown(row))
                phase(GuideVisualPhase.RECOVERING)
                assertFalse(shown(row))
                phase(GuideVisualPhase.ALIGNED)
                screen.updateAi(false)
                assertFalse(shown(row))
                card.performClick()
                assertEquals(2, selected.size)
            } finally { screen.closeFilterPreviews() }
        }
    }

    fun testInlineBeautyTapeTracksFingerAndResets() {
        instrumentation.runOnMainSync {
            var strength = 0
            lateinit var screen: CameraScreen
            screen = CameraScreen(instrumentation.targetContext, CameraScreen.Actions(
                {}, {}, {}, {}, {}, {}, {}, setBeauty = { strength = it; screen.updateLook(false, it) },
            ))
            try {
                screen.updateCameraAvailability(true, false, false)
                layout(screen, Size(1080, 1920))
                descendants(screen).first { it.contentDescription == "美颜，当前 0%" }.performClick()
                layout(screen, Size(1080, 1920))
                val tape = descendants(screen).single { it.contentDescription == "美颜强度" }
                val start = SystemClock.uptimeMillis()
                fun touch(action: Int, x: Float) {
                    val event = MotionEvent.obtain(start, start + 20, action, x, tape.height / 2f, 0)
                    try { tape.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, tape.width * .6f)
                touch(MotionEvent.ACTION_MOVE, tape.width * .4f)
                touch(MotionEvent.ACTION_UP, tape.width * .4f)
                assertTrue("Sliding the tape to the left increases beauty", strength in 30..35)
                descendants(screen).first { it.contentDescription == "重置美颜强度" }.performClick()
                assertEquals(0, strength)
                assertTrue(screen.closeTool())
                assertEquals(View.VISIBLE, screen.shutter.visibility)
            } finally { screen.closeFilterPreviews() }
        }
    }

    fun testToolbarOptionPlacementAndQuickNavigation() {
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            lateinit var screen: CameraScreen
            var state = CameraState(ready = true, flashSupported = true, hdrSupported = true, hdrAutoSupported = true)
            var motion = false
            var shots = 0
            screen = CameraScreen(context, CameraScreen.Actions(
                toggleAi = {}, resetTarget = {}, selectFilter = {}, presetZoom = {}, capture = { shots++ },
                switchLens = {}, permission = {},
                setFlashMode = { state = state.copy(flashMode = it); screen.updateHardware(state) },
                setHdrMode = { state = state.copy(hdrMode = it); screen.updateHardware(state) },
                setMotionEnabled = { motion = it; screen.updateMotionEnabled(it) },
            ))
            fun control(label: String) = descendants(screen).single { it.contentDescription == label }
            fun buttonShown(view: View) = generateSequence(view) { it.parent as? View }.all { it.visibility == View.VISIBLE }
            val dimensions = Size(1080, 2200)
            try {
                screen.permissionHint.visibility = View.GONE
                screen.updateHardware(state)
                screen.updateCameraAvailability(ready = true, front = false, busy = false)
                layout(screen, dimensions)
                val preview = rect(screen, screen.preview)
                val shutter = rect(screen, screen.shutter)
                control("闪光灯：关").performClick()
                layout(screen, dimensions)
                for (mode in listOf("关", "自动", "开", "常亮")) {
                    val choice = control("闪光灯：" + mode)
                    assertTrue("Flash selection belongs in the toolbar above the finder", rect(screen, choice).bottom <= preview.top)
                    assertEquals(mode == "关", choice.isSelected)
                }
                assertTrue("Finder controls stay available while choosing flash", buttonShown(control("开启 AI 构图模式")))
                assertEquals(shutter, rect(screen, screen.shutter))
                control("闪光灯：自动").performClick()
                assertEquals(PhotoFlash.AUTO, state.flashMode)
                control("动态照片：关").performClick()
                assertTrue(motion)
                assertEquals(PhotoHdr.AUTO, state.hdrMode)
                control("展开快捷设置").performClick()
                layout(screen, dimensions)
                assertFalse("Only quick settings hide the shutter deck", buttonShown(screen.shutter))
                val grid = control("快捷设置")
                assertTrue("Quick grid reaches the shutter deck", rect(screen, grid).bottom > shutter.top)
                control("画幅，3:4").performClick()
                assertTrue(screen.navigateBack())
                control("HDR，自动").performClick()
                layout(screen, dimensions)
                assertTrue(buttonShown(screen.shutter))
                assertTrue(rect(screen, control("HDR：开启")).bottom <= preview.top)
                control("HDR：开启").performClick()
                assertEquals(PhotoHdr.ON, state.hdrMode)
                assertFalse(motion)
                control("闪光灯：自动").performClick()
                screen.shutter.isEnabled = true
                screen.shutter.performClick()
                assertEquals(1, shots)
                assertFalse(screen.navigateBack())
                state = state.copy(analysisAvailable = false)
                screen.updateHardware(state)
                assertFalse(control("动态照片：当前镜头不支持同时采集动态画面").isEnabled)
                screen.updateHardware(state.copy(analysisAvailable = true))
                assertTrue(control("动态照片：关").isEnabled)
            } finally {
                screen.closeTool()
                screen.closeFilterPreviews()
            }
        }
    }

    fun testCalibratedCropAndWheelShareTheViewfinder() {
        instrumentation.runOnMainSync {
            val screen = CameraScreen(instrumentation.targetContext, CameraScreen.Actions({}, {}, {}, {}, {}, {}, {}))
            try {
                screen.updateCameraAvailability(ready = true, front = false, busy = false)
                screen.updateAi(true)
                screen.updateZoom(1f, .7f, 50f, true)
                screen.recommendedZoom = 2.4f
                val guide = com.example.ai_camera.guidance.calibratedZoom(2.4f, null, 1f)
                screen.updateGuidancePresentation(guide, true)
                layout(screen, Size(900,1600))
                assertEquals(1f/2.4f, checkNotNull(screen.overlay.presentation?.cropFrame).width, .0001f)
                assertEquals(View.VISIBLE, screen.applyZoom.visibility)
                val chip = descendants(screen).first { it.contentDescription?.toString()?.startsWith("当前变焦") == true && it.visibility == View.VISIBLE }
                chip.performClick()
                assertTrue(screen.overlay.guideVisible)
                screen.updateGuidancePresentation(GuidancePresentation(GuideVisualPhase.SETTLING, message = "正在调整倍率", uncertain = true), false)
                screen.updateZoom(1.8f, .7f, 50f, true)
                assertEquals(.75f, checkNotNull(screen.overlay.presentation?.cropFrame).width, .0001f)
                assertTrue(screen.closeTool())
                screen.updateGuidancePresentation(GuidancePresentation(GuideVisualPhase.ALIGNED, message = "已对齐"), false)
                assertTrue(screen.overlay.guideVisible)
            } finally { screen.closeFilterPreviews() }
        }
    }

    fun testAiModeChoicesAndCameraModesShareThePhotoViewfinder() {
        instrumentation.runOnMainSync {
            val dimensions = Size(900, 1600)
            lateinit var screen: CameraScreen
            var starts = ""
            var videos = 0
            var photos = 0
            screen = CameraScreen(instrumentation.targetContext, CameraScreen.Actions(
                toggleAi = { screen.updateAi(false) }, resetTarget = {}, selectFilter = {}, presetZoom = {},
                capture = { photos++ }, switchLens = {}, permission = {},
                startDeviceAi = { starts += "D"; screen.updateAi(true) },
                startCloudAi = { starts += "C"; screen.updateAi(true) }, recordVideo = { videos++ },
            ))
            fun control(label: String) = descendants(screen).first { it.contentDescription == label }
            try {
                screen.updateCameraAvailability(ready = true, front = false, busy = false)
                screen.updateAiOptions(deviceAvailable = true, cloudAvailable = true)
                screen.permissionHint.visibility = View.GONE
                layout(screen, dimensions)
                val preview = rect(screen, screen.preview)
                val shutter = rect(screen, screen.shutter)
                for (label in listOf("专业", "录像", "拍照", "人像", "文档")) assertNotNull(control(label + "模式"))
                control("开启 AI 构图模式").performClick()
                assertEquals("", starts)
                layout(screen, dimensions)
                assertEquals(preview, rect(screen, screen.preview))
                assertEquals(shutter, rect(screen, screen.shutter))
                assertTrue(rect(screen, control("端侧模式")).intersect(rect(screen, screen.preview)))
                assertFalse(Rect.intersects(rect(screen, control("端侧模式")), rect(screen, control("云端模式"))))
                assertTrue(screen.navigateBack())
                control("开启 AI 构图模式").performClick()
                control("端侧模式").performClick()
                assertEquals("D", starts)
                control("关闭 AI 构图模式").performClick()
                control("开启 AI 构图模式").performClick()
                control("云端模式").performClick()
                assertEquals("DC", starts)
                control("关闭 AI 构图模式").performClick()
                screen.updateAiOptions(deviceAvailable = true, cloudAvailable = false)
                control("开启 AI 构图模式").performClick()
                assertFalse(descendants(screen).any { it.contentDescription == "云服务设置" })
                val configure = control("配置云端模式")
                assertTrue(configure.isEnabled)
                assertTrue(screen.navigateBack())
                control("录像模式").performClick()
                screen.shutter.isEnabled = true
                screen.shutter.performClick()
                assertEquals(1, videos)
                assertEquals(0, photos)
                control("文档模式").performClick()
                screen.shutter.performClick()
                assertEquals(1, photos)
                control("拍照模式").performClick()
                layout(screen, dimensions)
                assertEquals(preview, rect(screen, screen.preview))
                assertEquals(shutter, rect(screen, screen.shutter))
            } finally { screen.closeFilterPreviews() }
        }
    }

    fun testQuickRatioTimerAndContinuousShutterDispatch() {
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            lateinit var screen: CameraScreen
            var ratio = "3:4"
            var taps = 0
            var bursts = 0
            screen = CameraScreen(context, CameraScreen.Actions(
                toggleAi = {}, resetTarget = {}, selectFilter = {}, presetZoom = {},
                capture = { taps++ }, switchLens = {}, permission = {},
                setPhotoRatio = { ratio = it; screen.updateRatio(it) },
                setTimerSeconds = { screen.updateTimer(it) }, startBurst = { bursts++ },
            ))
            fun control(label: String) = descendants(screen).first { it.contentDescription == label }
            fun choice(label: String) = descendants(screen).filterIsInstance<TextView>().first { it.text == label && it.isClickable }
            try {
                screen.permissionHint.visibility = View.GONE
                screen.updateHardware(CameraState(ready = true))
                screen.updateCameraAvailability(ready = true, front = false, busy = false)
                layout(screen, Size(900, 1600))
                control("展开快捷设置").performClick()
                control("画幅，3:4").performClick()
                choice("1:1").performClick()
                assertEquals("1:1", ratio)
                layout(screen, Size(900, 1600))
                assertTrue(abs(screen.preview.width - screen.preview.height) <= 1)
                control("倒计时，关").performClick()
                choice("3秒").performClick()
                screen.closeTool()
                screen.shutter.isEnabled = true
                assertFalse("Timer captures retain the ordinary shutter action", screen.shutter.performLongClick())
                screen.shutter.performClick()
                assertEquals(1, taps)
                screen.updateTimer(0)
                assertTrue(screen.shutter.performLongClick())
                assertEquals(1, bursts)
                assertEquals(1, taps)
            } finally {
                screen.closeTool()
                screen.closeFilterPreviews()
            }
        }
    }

    private fun checkPreviewAndShutter(screen: CameraScreen, size: Size) {
        val preview = rect(screen, screen.preview)
        assertTrue("${size.name}: preview has nonzero dimensions", preview.width() > 0 && preview.height() > 0)
        val expectedRatio = if (size.landscape) 4f / 3f else 3f / 4f
        assertTrue("${size.name}: 4:3 viewport was stretched: $preview",
            abs(preview.width() - preview.height() * expectedRatio) <= 1.5f)
        val shutter = rect(screen, screen.shutter)
        assertEquals(View.VISIBLE, screen.shutter.visibility)
        assertTrue("${size.name}: shutter has nonzero dimensions", shutter.width() > 0 && shutter.height() > 0)
        assertTrue("${size.name}: shutter remains inside screen", Rect(0, 0, size.width, size.height).contains(shutter))
        assertFalse("${size.name}: preview overlaps shutter", Rect.intersects(preview, shutter))
    }
    private fun layout(screen: CameraScreen, size: Size) {
        repeat(2) {
            screen.measure(View.MeasureSpec.makeMeasureSpec(size.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size.height, View.MeasureSpec.EXACTLY))
            screen.layout(0, 0, size.width, size.height)
        }
    }
    private fun rect(root: ViewGroup, child: View): Rect = Rect().also {
        child.getDrawingRect(it); root.offsetDescendantRectToMyCoords(child, it)
    }
    private fun descendants(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(descendants(root.getChildAt(i)))
    }
    private fun screenshot(screen: CameraScreen, directory: File, name: String) {
        val bitmap = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
        try {
            screen.draw(Canvas(bitmap))
            File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }
}
