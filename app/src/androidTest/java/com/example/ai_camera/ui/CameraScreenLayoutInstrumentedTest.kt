package com.example.ai_camera.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.ContextThemeWrapper
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ImageView
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.camera.PhotoHdr
import com.example.ai_camera.camera.PhotoFlash
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.R
import com.example.ai_camera.filter.FilterController
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterUiState
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.guidance.GuideSource
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.gallery.GalleryNavigation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/** Layout and interaction fixtures use the native camera UI without starting a camera stream. */
@Suppress("DEPRECATION")
class CameraScreenLayoutInstrumentedTest : InstrumentationTestCase() {
    private data class Size(val width: Int, val height: Int) {
        val landscape get() = width > height
        val name get() = "${if (landscape) "landscape" else "portrait"}_${width}x$height"
    }

    fun testFinderUsesLargestUndistortedFrameWithFloatingNavigation() {
        instrumentation.runOnMainSync {
            for (size in listOf(Size(360, 640), Size(360, 800), Size(800, 360))) {
                val config = Configuration(instrumentation.targetContext.resources.configuration).apply {
                    orientation = if (size.landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                    screenWidthDp = size.width
                    screenHeightDp = size.height
                    densityDpi = 160
                }
                val context = ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.Theme_AI_Camera)
                val screen = CameraScreen(context, CameraScreen.Actions({}, {}, {}, {}, {}, {}, {}))
                val nav = GalleryNavigation(context, "camera") {}
                screen.attachNavigation(nav)
                try {
                    screen.permissionHint.visibility = View.GONE
                    screen.updateCameraAvailability(true, false, false)
                    for ((label, portraitRatio) in listOf("9:16" to 9f / 16f, "3:4" to .75f, "1:1" to 1f)) {
                        screen.updateRatio(label)
                        layout(screen, size)
                        val finder = rect(screen, screen.preview)
                        val ratio = if (size.landscape) 1f / portraitRatio else portraitRatio
                        assertEquals("${size.name} $label width", minOf(size.width.toFloat(), size.height * ratio), finder.width().toFloat(), 1f)
                        assertEquals("${size.name} $label height", minOf(size.height.toFloat(), size.width / ratio), finder.height().toFloat(), 1f)
                        val centerX = if (size.landscape) minOf(size.width.toFloat(), size.height * 16f / 9f) / 2 else size.width / 2f
                        val centerY = if (size.landscape) size.height / 2f else minOf(size.height.toFloat(), size.width * 16f / 9f) / 2
                        assertEquals("Same screen center X across aspects", centerX, finder.exactCenterX(), 1f)
                        assertEquals("Same screen center Y across aspects", centerY, finder.exactCenterY(), 1f)
                        assertEquals("AI geometry uses the optical frame", finder, rect(screen, screen.overlay))
                        val navBounds = rect(screen, nav)
                        assertTrue(Rect(0, 0, size.width, size.height).contains(navBounds))
                        assertFalse("Shutter and navigation overlap", Rect.intersects(navBounds, rect(screen, screen.shutter)))
                        assertTrue(descendants(screen).single { it.contentDescription == "打开调色盘" }.performClick())
                        layout(screen, size)
                        val panel = descendants(screen).single { it.contentDescription == "推荐与调色托盘" && shown(it) }
                        val panelBounds = rect(screen, panel)
                        assertEquals("Opening the palette must preserve framing", finder, rect(screen, screen.preview))
                        assertFalse("Palette and navigation overlap", Rect.intersects(navBounds, panelBounds))
                        assertFalse("Palette and shutter overlap", Rect.intersects(panelBounds, rect(screen, screen.shutter)))
                        assertTrue(screen.closeTool())
                    }
                } finally { screen.closeFilterPreviews() }
            }
        }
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

    fun testNarrowViewfinderPaletteDragStrengthAccessibilityAndReset() {
        for (size in listOf(Size(320, 568), Size(393, 852), Size(640, 360))) {
            val config = Configuration(instrumentation.targetContext.resources.configuration).apply {
                orientation = if (size.landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                screenWidthDp = size.width; screenHeightDp = size.height; densityDpi = 160; fontScale = 1f
            }
            val context = ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.Theme_AI_Camera)
            val controller = FilterController { SystemClock.uptimeMillis() }
            val shutterCaptures = mutableListOf<com.example.ai_camera.filter.FilterRecipe>()
            lateinit var screen: CameraScreen
            var fixture: ImageView? = null
            val args = (instrumentation as CompatibilityTestRunner).replayArguments
            val evidence = if (args.getString("captureUi") == "true")
                File(context.filesDir, "palette-bottom-sheet-ui").apply { mkdirs() } else null
            val sample = if (evidence != null && args.getString("paletteScene") == "harbor")
                checkNotNull(BitmapFactory.decodeFile(File(context.filesDir, "palette-design-harbor.webp").absolutePath)) {
                    "Missing or unreadable test scene in files/palette-design-harbor.webp"
                }
            else instrumentation.context.assets.open("runtime/grace_hopper.jpg").use {
                checkNotNull(BitmapFactory.decodeStream(it))
            }
            fun refresh() {
                screen.updateFilter(controller.currentState(), true)
                fixture?.colorFilter = com.example.ai_camera.filter.render.SrgbMatrixFilter.colorFilter(controller.freezeForCapture())
            }
            fun show(phase: GuideVisualPhase, text: String) {
                screen.updateGuidancePresentation(GuidancePresentation(phase, message = text,
                    filterPlanId = if (size.landscape) "confirmed-cloud" else null))
            }
            fun step(action: () -> Unit) = instrumentation.runOnMainSync {
                layout(screen, size)
                action()
                layout(screen, size)
            }
            // Convert the rendered local rectangle to CameraScreen coordinates, including translations
            // applied to the dock/controls during the tray transition and any scrolled parent.
            fun renderedBounds(view: View): Rect {
                val box = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
                var child = view
                while (child !== screen) {
                    val parent = child.parent as View
                    child.matrix.mapRect(box)
                    box.offset((child.left - parent.scrollX).toFloat(), (child.top - parent.scrollY).toFloat())
                    child = parent
                }
                return Rect().also { box.round(it) }
            }
            // Let the Choreographer advance the tray/shutter animation before measuring its endpoint.
            // This wait is on the instrumentation thread; the application main looper stays free.
            fun settle() {
                SystemClock.sleep(450)
                instrumentation.waitForIdleSync()
            }
            fun control(label: String): View {
                val matches = descendants(screen).filter { it.contentDescription == label && shown(it) }.toList()
                assertEquals("${size.name}: expected one visible control named '$label'", 1, matches.size)
                return matches.single()
            }
            fun sheetVisible() = descendants(screen).any { it.contentDescription == "推荐与调色托盘" && shown(it) }
            fun padVisible() = descendants(screen).any { it is ColorPalettePad && shown(it) }
            fun capture(stage: String) {
                evidence?.let { screenshot(screen, it, "${size.name}_fixture_$stage.png") }
            }
            fun tapLive(index: Int) {
                val tray = descendants(control("选择推荐滤镜")).filterIsInstance<FilterRecommendationTray>().single()
                val card = tray.getChildAt(index)
                assertTrue("The confirmed live card must be selectable", shown(card) && card.isEnabled)
                assertTrue(card.performClick())
            }
            fun swipe(x0: Float, y0: Float, x1: Float, y1: Float) {
                val downTime = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float, y: Float, dt: Long) {
                    val event = MotionEvent.obtain(downTime, downTime + dt, action, x, y, 0)
                    try { assertTrue(screen.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                send(MotionEvent.ACTION_DOWN, x0, y0, 0L)
                send(MotionEvent.ACTION_MOVE, (x0+x1)/2f, (y0+y1)/2f, 40L)
                send(MotionEvent.ACTION_MOVE, x1, y1, 80L)
                send(MotionEvent.ACTION_UP, x1, y1, 100L)
            }
            fun dragPad(x0: Float, y0: Float, x1: Float, y1: Float) {
                val pad = descendants(screen).filterIsInstance<ColorPalettePad>().single { shown(it) }
                val r = renderedBounds(pad)
                swipe(r.left + x0*r.width(), r.top + y0*r.height(), r.left + x1*r.width(), r.top + y1*r.height())
            }
            fun chooseStrength(percent: Float) {
                val slider = descendants(screen).filterIsInstance<android.widget.SeekBar>()
                    .single { shown(it) && it.contentDescription == "滤镜强度" }
                val value = android.os.Bundle().apply {
                    putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, percent)
                }
                assertTrue(slider.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, value))
            }
            lateinit var sheet: View
            lateinit var first: FilterRecommendation
            lateinit var second: FilterRecommendation
            lateinit var edited: com.example.ai_camera.filter.FilterRecipe
            val index = if (size.landscape) 2 else 1
            val geometry = JSONObject().put("screenWidth", size.width).put("screenHeight", size.height)
            fun checkCollapsedControls(): JSONObject {
                val tray = renderedBounds(sheet)
                val fullScreen = Rect(0, 0, size.width, size.height)
                val positions = JSONObject()
                for (label in listOf("拍照模式", "查看最近成片", "切换至前置相机")) {
                    val view = control(label)
                    val rendered = renderedBounds(view)
                    val visible = Rect()
                    assertTrue("${size.name}: $label is an enabled control", view.isEnabled && view.isClickable)
                    assertTrue("${size.name}: $label has a visible area", view.getGlobalVisibleRect(visible))
                    assertTrue("${size.name}: $label is not clipped: $visible / $rendered", !visible.isEmpty &&
                        abs(visible.left - rendered.left) <= 1 && abs(visible.top - rendered.top) <= 1 &&
                        abs(visible.right - rendered.right) <= 1 && abs(visible.bottom - rendered.bottom) <= 1)
                    assertTrue("${size.name}: $label remains inside the screen: $rendered", fullScreen.contains(rendered))
                    assertFalse("${size.name}: $label overlaps the tray: $rendered / $tray", Rect.intersects(rendered, tray))
                    positions.put(label, rendered.toShortString())
                }
                val ai = renderedBounds(control("关闭 AI 构图模式"))
                val flip = renderedBounds(control("切换至前置相机"))
                assertFalse("${size.name}: AI and camera-switch hit targets overlap: $ai / $flip", Rect.intersects(ai, flip))
                positions.put("关闭 AI 构图模式", ai.toShortString())
                return positions
            }
            instrumentation.runOnMainSync {
                screen = CameraScreen(context, CameraScreen.Actions({}, {}, { id -> controller.selectPreset(id); refresh() }, {},
                    { shutterCaptures += controller.freezeForCapture() }, {}, {},
                    filterIntensity = { controller.setIntensity(it); refresh() },
                    setPalette = { x, y -> controller.setPalette(x, y); refresh() },
                    resetPalette = { controller.resetPalette(); refresh() },
                    selectRecommendation = { offer -> controller.beginPalette(offer).also { refresh() } },
                    resumeRecommendation = controller::resumePalette,
                    beginManualPalette = { controller.beginManualPalette(); refresh() }))
            }
            try {
                step {
                    fixture = sample.let { bitmap -> ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(bitmap)
                        screen.preview.addView(this, android.widget.FrameLayout.LayoutParams(-1, -1))
                    } }
                    screen.showLastPhoto(sample)
                    screen.permissionHint.visibility = View.GONE
                    screen.updateHardware(CameraState(ready = true, lensSwitchSupported = true))
                    screen.updateCameraAvailability(ready = true, front = false, busy = false)
                    screen.shutter.isEnabled = true
                    screen.shutter.alpha = 1f
                    refresh()
                    assertFalse(sheetVisible())
                    assertTrue(control("打开调色盘").performClick())
                    layout(screen, size)
                    assertTrue(padVisible() && screen.wantsFilterSamples)
                    screen.submitFilterFrame(sample, SystemClock.uptimeMillis())
                    dragPad(.5f, .5f, .73f, .28f)
                    chooseStrength(48f)
                    val manualOriginal = controller.freezeForCapture()
                    assertTrue(manualOriginal.hasPaletteAdjustment)
                    assertEquals(.48f, manualOriginal.intensity, .01f)
                    screen.clearFilterFrames()
                    assertTrue(padVisible())
                    assertEquals(manualOriginal, controller.freezeForCapture())
                    assertTrue(control("恢复初始").performClick())
                    assertTrue(controller.freezeForCapture().isNoOp)
                    assertTrue(control("收起调色").performClick())
                    assertFalse(padVisible())
                    descendants(screen).first { it.contentDescription?.startsWith("滤镜：") == true }.performClick()
                    layout(screen, size)
                    val manual = descendants(screen).filterIsInstance<FilterRecommendationTray>().single { it.parent is CameraFilmReel }
                    assertTrue(manual.getChildAt(1).performClick())
                    assertFalse("The catalog remains open for comparing manual choices", sheetVisible())
                    val selectedRecipe = controller.freezeForCapture()
                    assertTrue(control("调整当前滤镜").performClick())
                    assertTrue(padVisible())
                    assertEquals(selectedRecipe, controller.freezeForCapture())
                    screen.closeTool()
                    controller.selectPreset(FilterPresetId.NATURAL)
                    controller.setMode(com.example.ai_camera.filter.FilterMode.AUTO)
                    refresh()
                    screen.updateAi(true)
                    show(GuideVisualPhase.ANALYZING, "正在比较滤镜")
                }
                step {
                    assertFalse(sheetVisible())
                    capture("01-waiting")
                    first = FilterRecommendation(FilterPresetId.WARM_LIGHT, .9f, .9f,
                        if (size.landscape) "cloud" else "ALIGNED", createdAtMs = SystemClock.uptimeMillis(), strength = .43f)
                    second = first.copy(presetId = FilterPresetId.CLEAR, strength = .58f)
                    controller.submitRecommendations(listOf(first), allowAutoSwitch = false)
                    refresh()
                    show(GuideVisualPhase.ALIGNED, "已对齐")
                    assertFalse("A provisional ranking must not expose the tray", sheetVisible())
                    controller.publishAlignedLooks(listOf(first, second))
                    refresh()
                    screen.submitFilterFrame(sample, SystemClock.uptimeMillis())
                }
                settle()
                step {
                    sheet = control("推荐与调色托盘")
                    assertFalse("Publishing recommendations only shows the collapsed tray", padVisible())
                    val collapsed = renderedBounds(sheet)
                    val snapshot = renderedBounds(screen.shutter)
                    assertTrue(collapsed.contains(renderedBounds(control("选择推荐滤镜"))))
                    assertFalse("Collapsed tray overlaps shutter: ${size.name} $collapsed / $snapshot", Rect.intersects(collapsed, snapshot))
                    if (!size.landscape) assertTrue("Shutter must sit above collapsed tray: ${size.name} $snapshot / $collapsed",
                        snapshot.bottom <= collapsed.top)
                    geometry.put("collapsedSheet", collapsed.toShortString()).put("collapsedShutter", snapshot.toShortString())
                    geometry.put("initialControls", checkCollapsedControls())
                    capture("02-recommended")
                    assertTrue(screen.shutter.isEnabled && screen.shutter.performClick())
                    assertEquals(listOf(LookCatalog.recipe(FilterPresetId.NATURAL)), shutterCaptures)
                    if (size.landscape) {
                        tapLive(0)
                        assertFalse("A display-only original cannot expand the tuning tray", padVisible())
                    }
                    tapLive(index)
                    screen.submitFilterFrame(sample, SystemClock.uptimeMillis())
                }
                settle()
                step {
                    val expected = if (size.landscape) second else first
                    assertEquals(LookCatalog.recipe(expected.presetId, expected.strength!!), controller.freezeForCapture())
                    assertSame("The collapsed and expanded states use one tray", sheet, control("推荐与调色托盘"))
                    val tray = renderedBounds(sheet)
                    val pad = descendants(screen).filterIsInstance<ColorPalettePad>().single { shown(it) }
                    val p = renderedBounds(pad)
                    val s = renderedBounds(screen.shutter)
                    val handle = renderedBounds(control("收起调色"))
                    assertTrue("Bottom tray within screen: ${size.name} $tray", Rect(0,0,size.width,size.height).contains(tray))
                    assertTrue("Expanded tray occupies the lower screen: ${size.name} $tray", tray.exactCenterY() > size.height * .55f)
                    assertTrue("Pad is inside the bottom tray: $p / $tray", tray.contains(p))
                    assertEquals(p.width(), p.height())
                    assertTrue("Pad has a usable touch area", p.width() >= 64)
                    assertTrue("Pad horizontally centered in its tray: $p / $tray", abs(p.exactCenterX() - tray.exactCenterX()) <= 2f)
                    assertTrue("Gesture handle is inside the tray", tray.contains(handle))
                    assertFalse("Shutter must remain clear of the whole tray", Rect.intersects(tray, s))
                    if (!size.landscape) assertTrue("Portrait shutter is above tray", s.bottom <= tray.top)
                    assertTrue("Shutter remains on screen", Rect(0,0,size.width,size.height).contains(s))
                    geometry.put("preview", renderedBounds(screen.preview).toShortString()).put("expandedSheet", tray.toShortString())
                        .put("pad", p.toShortString()).put("shutter", s.toShortString()).put("handle", handle.toShortString())
                    // This downward gesture belongs to the colour pad, even on a collapsible sheet.
                    dragPad(.3f,.25f,.8f,.78f)
                    assertTrue(padVisible())
                    assertTrue(controller.freezeForCapture().paletteY > .70f)
                    dragPad(.8f,.78f,.8f,.28f)
                    edited = controller.freezeForCapture()
                    assertTrue(edited.paletteX > .75f && edited.paletteY < .3f && !edited.isNoOp)
                    capture("03-square-edited")
                    val h = renderedBounds(control("收起调色"))
                    swipe(h.exactCenterX(), h.exactCenterY(), h.exactCenterX(), minOf(h.exactCenterY()+84f,size.height-1f))
                }
                settle()
                step {
                    assertFalse("A downward handle swipe collapses the tuning controls", padVisible())
                    assertTrue(shown(control("选择推荐滤镜")))
                    assertEquals(edited, controller.freezeForCapture())
                    geometry.put("controlsAfterCollapse", checkCollapsedControls())
                    evidence?.let { File(it, "${size.name}_geometry.json").writeText(geometry.toString()) }
                    capture("05-collapsed-edits")
                    tapLive(index)
                }
                settle()
                step {
                    assertEquals("Reopening the same recommendation must preserve edits", edited, controller.freezeForCapture())
                    val pad = descendants(screen).filterIsInstance<ColorPalettePad>().single { shown(it) }
                    val brighten = pad.createAccessibilityNodeInfo().actionList.single { it.label == "提亮" }
                    assertTrue(pad.performAccessibilityAction(brighten.id,null))
                    assertTrue(controller.freezeForCapture().paletteY < edited.paletteY)
                    chooseStrength(38f)
                    assertEquals(.38f, controller.freezeForCapture().intensity, .001f)
                    chooseStrength(0f)
                    assertTrue(controller.freezeForCapture().isNoOp)
                    val reset = control("恢复初始")
                    assertTrue(reset is android.widget.ImageButton && reset.performClick())
                    val expected = if (size.landscape) second else first
                    assertEquals(LookCatalog.recipe(expected.presetId,expected.strength!!), controller.freezeForCapture())
                    capture("04-reset")
                    dragPad(.5f,.5f,.69f,.38f)
                    edited = controller.freezeForCapture()
                    assertTrue(control("收起调色").performClick())
                }
                settle()
                step {
                    assertFalse("The handle click also collapses the tray", padVisible())
                    assertEquals(edited, controller.freezeForCapture())
                    assertTrue(control("展开调色").performClick())
                }
                settle()
                step {
                    assertTrue(padVisible())
                    assertEquals(edited, controller.freezeForCapture())
                    assertTrue(shown(screen.shutter) && screen.shutter.isEnabled && screen.shutter.performClick())
                    assertEquals(2, shutterCaptures.size)
                    assertEquals(edited, shutterCaptures.last())
                    controller.clearAlignedLooks()
                    refresh()
                }
                settle()
                step {
                    assertFalse(padVisible())
                    assertFalse(descendants(screen).any { it.contentDescription == "展开调色" && shown(it) })
                    // The cloud may withdraw usable recipes before invalidating its comparison plan.
                    if (size.landscape) assertTrue(shown(control("推荐滤镜，正在核对取景，暂不可选")))
                    else assertFalse(sheetVisible())
                    assertEquals(edited, controller.freezeForCapture())
                    screen.updateGuidancePresentation(GuidancePresentation(GuideVisualPhase.ANALYZING,
                        message = "正在确认新的取景", filterPlanId = null))
                    assertFalse("With the plan withdrawn, its recommendation tray exits", sheetVisible())
                    assertEquals(edited, controller.freezeForCapture())
                }
            } finally {
                instrumentation.runOnMainSync {
                    screen.closeFilterPreviews()
                    screen.showLastPhoto(null)
                    fixture?.setImageDrawable(null)
                    sample.recycle()
                }
            }
        }
    }

    fun testAttachedWindowPaletteTrayAndShutterAnimateTogether() {
        val activity = (instrumentation as CompatibilityTestRunner).foregroundActivity
        val scale = android.provider.Settings.Global.getFloat(activity.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val animated = scale > 0 && (android.os.Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled())
        val portrait = activity.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        data class Frame(val phase: String, val timeMs: Long, val tray: Rect, val row: Rect, val shutter: Rect)
        val frames = mutableListOf<Frame>()
        val firstDraw = java.util.concurrent.CountDownLatch(1)
        val start = SystemClock.uptimeMillis()
        var phase = "collapsed"
        lateinit var screen: CameraScreen
        lateinit var sheet: View
        fun windowRect(view: View): Rect {
            val xy = IntArray(2).also { view.getLocationInWindow(it) }
            return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
        }
        val observeDraw = android.view.ViewTreeObserver.OnDrawListener {
            if (sheet.isShown && sheet.height > 0 && screen.shutter.isShown && screen.shutter.height > 0) {
                val frame = Frame(phase, SystemClock.uptimeMillis() - start, windowRect(sheet),
                    windowRect(screen.shutter.parent as View), windowRect(screen.shutter))
                val last = frames.lastOrNull()
                if (last == null || last.phase != phase || last.tray != frame.tray || last.row != frame.row ||
                    last.shutter != frame.shutter) frames.add(frame)
                // The geometry and the latch come from the same window draw traversal.
                firstDraw.countDown()
            }
        }
        fun transition(next: String, click: () -> Boolean) {
            instrumentation.runOnMainSync {
                phase = next
                assertTrue("$next control must accept the click in the window", click())
            }
            // Allow the 320 ms platform animator (and the final window traversal) to finish.
            SystemClock.sleep((320 * scale).toLong() + 500L)
            instrumentation.waitForIdleSync()
        }
        instrumentation.runOnMainSync {
            val controller = FilterController { SystemClock.uptimeMillis() }
            screen = CameraScreen(activity, CameraScreen.Actions({}, {}, {}, {}, {}, {}, {},
                selectRecommendation = controller::beginPalette, resumeRecommendation = controller::resumePalette))
            screen.permissionHint.visibility = View.GONE
            screen.updateCameraAvailability(true, false, false)
            screen.updateAi(true)
            screen.updateGuidancePresentation(GuidancePresentation(GuideVisualPhase.ALIGNED, message = "已对齐"))
            controller.publishAlignedLooks(listOf(FilterRecommendation(FilterPresetId.WARM_LIGHT, .9f, .9f, "ALIGNED",
                createdAtMs = SystemClock.uptimeMillis(), strength = .43f)))
            screen.updateFilter(controller.currentState(), true)
            sheet = descendants(screen).single { it.contentDescription == "推荐与调色托盘" }
        }
        try {
            instrumentation.runOnMainSync {
                activity.findViewById<ViewGroup>(android.R.id.content).addView(screen, -1, -1)
                assertTrue(screen.isAttachedToWindow)
                screen.viewTreeObserver.addOnDrawListener(observeDraw)
            }
            assertTrue("The foreground activity must draw the collapsed tray", firstDraw.await(8, java.util.concurrent.TimeUnit.SECONDS))
            // Wait for a frame submitted after the collapsed geometry was drawn. Registering
            // inside that same traversal can miss the commit on a cold hardware renderer.
            if (android.os.Build.VERSION.SDK_INT >= 29 && screen.isHardwareAccelerated) {
                val committed = java.util.concurrent.CountDownLatch(1)
                instrumentation.runOnMainSync {
                    screen.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                    screen.invalidate()
                }
                assertTrue("Collapsed controls must be presented before tapping", committed.await(15, java.util.concurrent.TimeUnit.SECONDS))
            }
            transition("opening") {
                val cards = descendants(sheet).filterIsInstance<FilterRecommendationTray>().single { shown(it) }
                cards.getChildAt(1).performClick()
            }
            transition("closing") {
                descendants(sheet).single { it.contentDescription == "收起调色" && it.isShown }.performClick()
            }
        } finally {
            instrumentation.runOnMainSync {
                screen.viewTreeObserver.removeOnDrawListener(observeDraw)
                (screen.parent as? ViewGroup)?.removeView(screen)
                screen.closeFilterPreviews()
            }
            val output = File(activity.filesDir, "palette-bottom-sheet-ui").apply { mkdirs() }
            val samples = JSONArray()
            frames.forEach { samples.put(JSONObject().put("phase", it.phase).put("uptimeOffsetMs", it.timeMs)
                .put("tray", it.tray.toShortString()).put("shutterRow", it.row.toShortString()).put("shutter", it.shutter.toShortString())
                .put("rowToTrayGapPx", if (portrait) it.tray.top - it.row.bottom else it.row.left - it.tray.right)) }
            File(output, "window-transition.json").writeText(JSONObject().put("coordinateSpace", "window pixels")
                .put("portrait", portrait).put("animatorDurationScale", scale.toDouble()).put("animationsEnabled", animated)
                .put("frames", samples).toString(2))
        }
        val initial = frames.last { it.phase == "collapsed" }
        val expanded = frames.last { it.phase == "opening" }
        val closed = frames.last { it.phase == "closing" }
        assertTrue("Expanded tray must grow", expanded.tray.height() > initial.tray.height())
        assertEquals(initial.tray, closed.tray)
        assertEquals(initial.row, closed.row)
        assertEquals(initial.shutter, closed.shutter)
        if (portrait) assertTrue("Opening must lift the shutter row", expanded.row.bottom < initial.row.bottom)
        if (animated) for (direction in listOf("opening", "closing")) {
            assertTrue("$direction never drew an intermediate height", frames.any { it.phase == direction &&
                it.tray.height() > initial.tray.height() && it.tray.height() < expanded.tray.height() })
        }
        for (frame in if (animated) frames else listOf(initial, expanded, closed)) {
            assertFalse("Shutter row intersects the tray on screen: $frame", Rect.intersects(frame.row, frame.tray))
            assertFalse("Shutter intersects the tray on screen: $frame", Rect.intersects(frame.shutter, frame.tray))
        }
    }

    fun testCloudCardsHoldPositionWithoutAcceptingTapsUntilTheSameViewIsVerified() {
        instrumentation.runOnMainSync {
            val selected = mutableListOf<FilterPresetId>()
            var shots = 0
            val screen = CameraScreen(instrumentation.targetContext, CameraScreen.Actions(
                toggleAi = {}, resetTarget = {}, selectFilter = { selected += it }, presetZoom = {},
                capture = { shots++ }, switchLens = {}, permission = {},
                // Probe tap delivery only. The host declines tuning so the visible row remains comparable.
                selectRecommendation = { offer -> selected += offer.presetId; false },
            ))
            val recommendation = FilterRecommendation(FilterPresetId.MONO, 1f, 1f, "cloud",
                createdAtMs = SystemClock.uptimeMillis(), strength = .65f)
            val looks = FilterUiState(recommendations = listOf(recommendation), alignedPaletteOffers = listOf(recommendation))
            fun phase(value: GuideVisualPhase, plan: String? = "A") {
                screen.updateGuidancePresentation(GuidancePresentation(value, message = value.name,
                    uncertain = value == GuideVisualPhase.RECOVERING, filterPlanId = plan))
            }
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
                assertTrue(descendants(screen).none { it is ColorPalettePad && shown(it) })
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
                assertTrue(descendants(screen).any { it.contentDescription == "推荐与调色托盘" && shown(it) })
                assertFalse(descendants(screen).any { shown(it) &&
                    (it is ColorPalettePad || it.contentDescription == "展开调色" || it.contentDescription == "收起调色") })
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
                val shutter = rect(screen, screen.shutter)
                control("闪光灯：关").performClick()
                layout(screen, dimensions)
                for (mode in listOf("关", "自动", "开", "常亮")) {
                    val choice = control("闪光灯：" + mode)
                    assertTrue("Floating flash choices stay above the shutter", rect(screen, choice).bottom <= shutter.top)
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
                val fullLabel = photoRatioLabel("3:4", context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                control("画幅，$fullLabel").performClick()
                assertTrue(screen.navigateBack())
                control("HDR，自动").performClick()
                layout(screen, dimensions)
                assertTrue(buttonShown(screen.shutter))
                assertTrue(rect(screen, control("HDR：开启")).bottom <= shutter.top)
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
                val deviceMode = rect(screen, control("端侧模式"))
                assertTrue("AI choices stay inside the window", Rect(0, 0, dimensions.width, dimensions.height).contains(deviceMode))
                assertFalse("AI choices leave the shutter free", Rect.intersects(deviceMode, shutter))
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
                val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                control("画幅，" + photoRatioLabel("3:4", landscape)).performClick()
                choice("1:1").performClick()
                assertEquals("1:1", ratio)
                layout(screen, Size(900, 1600))
                assertTrue(abs(screen.preview.width - screen.preview.height) <= 1)
                assertTrue("Selecting an active photo aspect returns to the finder", shown(screen.shutter))
                control("照片画幅：1:1，点按切换").performClick()
                val wideLabel = photoRatioLabel("9:16", landscape)
                control("照片画幅：$wideLabel").performClick()
                assertEquals("9:16", ratio)
                layout(screen, Size(900, 1600))
                control("展开快捷设置").performClick()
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
        assertTrue("${size.name}: shutter keeps its touch target", shutter.width() >= 48 && shutter.height() >= 48)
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
    private fun shown(view: View) = generateSequence(view) { it.parent as? View }.all { it.visibility == View.VISIBLE }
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
