package com.example.ai_camera.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.test.InstrumentationTestCase
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.example.ai_camera.R
import com.example.ai_camera.camera.LevelFilter
import com.example.ai_camera.camera.LevelMath
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterUiState
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import com.example.ai_camera.guidance.GuidePoint
import com.example.ai_camera.guidance.CompositionAdviceController
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidePresentationController
import com.example.ai_camera.guidance.GuidancePhase
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.GuideSource
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

/** Deterministic native UI references, using a public-domain test photo rather than a live camera. */
@Suppress("DEPRECATION")
class GuidanceOverlayInstrumentedTest : InstrumentationTestCase() {
    private val crop = NormalizedBox(.12f, .1f, .88f, .86f)
    private val subject = NormalizedBox(.42f, .22f, .82f, .85f)
    private val align = GuidancePresentation(GuideVisualPhase.ALIGN,
        destination = GuidePoint(.7f, .31f), cropFrame = crop, subjectBox = subject,
        message = "瞄准彩色圆环", detail = "向右上移动手机，让白色准星与彩环重合", source = GuideSource.MODEL_FRAMING)

    fun testLiveGuideSessionAndInlineRecommendations() {
        val output = File(instrumentation.targetContext.filesDir, "guide-reference-live").apply { mkdirs() }
        val report = JSONArray()
        instrumentation.runOnMainSync {
            val context = configuredContext(393, 852)
            lateinit var screen: CameraScreen
            var paused = false
            var analyzed = 0
            var chosen: FilterPresetId? = null
            screen = CameraScreen(context, CameraScreen.Actions({}, { analyzed++ }, { chosen = it }, {}, {}, {}, {},
                toggleAiPause = {
                    paused = !paused
                    screen.updateAiPaused(paused)
                }))
            val photo = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use(BitmapFactory::decodeStream)
            try {
                screen.permissionHint.visibility = View.GONE
                screen.updateAi(true)
                screen.updateZoom(1f, .7f, 10f, true)
                screen.shutter.isEnabled = true; screen.shutter.alpha = 1f
                val fixture = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(photo)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                (screen.overlay.parent as FrameLayout).addView(fixture, 1, FrameLayout.LayoutParams(-1, -1))
                screen.updateGuidancePresentation(align)
                layout(screen, 393, 852)
                assertInstruction(screen, align.message)
                assertFalse(screen.overlay.showDiagnosticGeometry)
                save(screen, output, "portrait_ring_fixture.png")
                report.put(stateReport(screen, "ring", align))

                fun control(description: String) = descendants(screen).first {
                    it.contentDescription?.toString() == description
                }
                fun label(value: String) = descendants(screen).filterIsInstance<TextView>().first { it.text == value }
                assertTrue((screen.status.parent as View).performClick())
                layout(screen, 393, 852)
                val session = descendants(screen).filterIsInstance<GuidanceSessionSheet>().single()
                assertEquals(View.VISIBLE, session.visibility)
                assertTrue(rect(screen, session.getChildAt(0)).contains(rect(screen, screen.shutter)))
                assertEquals(View.VISIBLE, label("本次辅助").visibility)
                assertNotNull(label("拍摄主体"))
                assertFalse(control("姿势提示").isEnabled)
                assertTrue(descendants(session).none { it.contentDescription == "使用基础构图" })
                assertTrue(control("读懂构图指引").performClick())
                assertNotNull(label("白点与彩环"))
                assertTrue(screen.navigateBack())
                assertTrue(control("暂停").performClick())
                assertTrue(paused)
                assertEquals(View.VISIBLE, session.visibility)
                assertNotNull(label("辅助已暂停"))
                assertTrue(control("继续").performClick())
                assertFalse(paused)
                assertEquals(View.GONE, session.visibility)
                assertTrue((screen.status.parent as View).performClick())
                assertTrue(control("重新分析").performClick())
                assertEquals(1, analyzed)
                assertInstruction(screen, align.message)
                val aligned = align.copy(phase = GuideVisualPhase.ALIGNED, destination = GuidePoint(.5f, .5f),
                    message = "已对齐，保持取景", detail = "主体会持续跟随")
                screen.updateFilter(FilterUiState(recipe = com.example.ai_camera.filter.LookCatalog.recipe(FilterPresetId.MONO), recommendations = listOf(
                    FilterRecommendation(FilterPresetId.MONO, .9f, .9f, "MONO_CANDIDATE", createdAtMs = android.os.SystemClock.uptimeMillis())
                )), true)
                screen.updateGuidancePresentation(aligned)
                screen.updateGuide(false)
                layout(screen, 393, 852)
                assertEquals(View.VISIBLE, (screen.status.parent as View).visibility)
                val monoTitle = screen.context.getString(FilterPresetId.MONO.titleResource())
                assertEquals("已应用「$monoTitle」 100%", screen.status.text.toString())
                assertTrue(screen.overlay.guideVisible)
                save(screen, output, "portrait_aligned_fixture.png")
                report.put(stateReport(screen, "aligned", aligned))

                val films = control("选择推荐滤镜")
                assertEquals(View.VISIBLE, films.visibility)
                assertTrue(screen.wantsFilterSamples)
                assertEquals(View.GONE, session.visibility)
                layout(screen, 393, 852)
                assertFalse(Rect.intersects(rect(screen, films), rect(screen, screen.shutter)))
                assertTrue(control("$monoTitle，黑白光影").performClick())
                assertEquals(FilterPresetId.MONO, chosen)
                assertTrue(control("原图").performClick())
                assertEquals(FilterPresetId.NATURAL, chosen)

                val recovering = align.copy(phase = GuideVisualPhase.RECOVERING, destination = null, cropFrame = null,
                    message = "已记住主体，正在找回", detail = "把原主体移回取景范围", uncertain = true)
                screen.updateGuidancePresentation(recovering)
                assertFalse("Recovery closes recommendations for the old alignment", screen.wantsFilterSamples)
                screen.updateGuide(true)
                layout(screen, 393, 852)
                assertInstruction(screen, recovering.message)
                assertEquals("An uncertain target must not offer a zoom action", View.GONE, screen.applyZoom.visibility)
                save(screen, output, "portrait_recovering_fixture.png")
                report.put(stateReport(screen, "recovering", recovering))
                // Match MainActivity's order: canApply arrives before the new presentation.
                screen.updateGuide(true)
                screen.updateGuidancePresentation(align.copy(phase = GuideVisualPhase.ZOOM))
                assertEquals("A recovered zoom recommendation must not inherit the previous hidden state",
                    View.VISIBLE, screen.applyZoom.visibility)

                val select = GuidancePresentation(GuideVisualPhase.SELECT_TARGET, message = "点选想保留的景物")
                screen.updateGuidancePresentation(select)
                screen.updateGuide(false)
                layout(screen, 393, 852)
                assertInstruction(screen, select.message)
                report.put(stateReport(screen, "scenery_waiting_for_selection", select))
                screen.updateAi(false)
                assertEquals(View.GONE, screen.status.parent.let { it as View }.visibility)
                assertFalse(screen.overlay.guideVisible)
            } finally {
                screen.closeFilterPreviews()
                photo.recycle()
            }
        }
        File(output, "report.json").writeText(JSONObject()
            .put("scope", "Offscreen native View rendering. Public-domain US Navy Grace Hopper fixture; no camera feed, tracking, real-scene quality or live presentation is established by these images.")
            .put("photoCredit", "US Navy; runtime/NOTICE.txt in the test APK")
            .put("samples", report).toString(2))
    }

    fun testCropMaskRetainsSourceAndUncertainStateSuppressesDirections() {
        instrumentation.runOnMainSync {
            val context = configuredContext(300, 400)
            val overlay = GuidanceOverlay(context).apply {
                showGrid = false
                presentation = align
                showDiagnosticGeometry = false
            }
            val ring = render(overlay, 300, 400)
            try {
                assertTrue("The destination ring/path must be visible without diagnostic geometry", colorfulPixels(ring) > 80)
                val center = countPixels(ring, Rect(132, 182, 168, 218)) { r, g, b -> r > 220 && g > 220 && b > 220 }
                assertTrue("The white center reticle must remain visible", center > 30)
            } finally { ring.recycle() }

            overlay.showFramingPreview = true
            val preview = render(overlay, 300, 400)
            try {
                assertEquals("The source pixels inside the recommended frame must remain untouched", Color.GRAY, preview.getPixel(150, 200))
                assertTrue("The outside region must be dimmed", Color.red(preview.getPixel(10, 200)) < Color.red(Color.GRAY) - 20)
                assertTrue("The recommended crop must have a visible gradient border", colorfulPixels(preview) > 500)
                // Same normalized width/height preserves the 3:4 source aspect, without an inset crop.
                val topColor = preview.getPixel(150, 40)
                val bottomColor = preview.getPixel(150, 344)
                assertTrue(Color.blue(topColor) > Color.red(topColor))
                assertTrue(Color.red(bottomColor) > Color.green(bottomColor))
            } finally { preview.recycle() }

            overlay.presentation = align.copy(phase = GuideVisualPhase.RECOVERING, uncertain = true,
                message = "已记住主体，正在找回")
            val recovering = render(overlay, 300, 400)
            try {
                assertEquals("Cached geometry must not leave colorful action rings, paths or crops", 0, colorfulPixels(recovering))
                assertEquals("A lost target must not dim the live view", Color.GRAY, recovering.getPixel(10, 200))
            } finally { recovering.recycle() }
        }
    }

    fun testInstructionStaysInsideSmallPortraitAndLandscapeViewports() {
        instrumentation.runOnMainSync {
            listOf(320 to 568, 360 to 640, 640 to 360, 852 to 393).forEach { (width, height) ->
                val context = configuredContext(width, height)
                val screen = CameraScreen(context, CameraScreen.Actions({}, {}, {}, {}, {}, {}, {}))
                try {
                    screen.permissionHint.visibility = View.GONE
                    screen.updateAi(true)
                    screen.updateGuidancePresentation(align.copy(message = "已记住主体，正在找回", uncertain = true))
                    layout(screen, width, height)
                    assertInstruction(screen, "已记住主体，正在找回")
                    val instruction = rect(screen, screen.status.parent as View)
                    val viewport = rect(screen, screen.preview)
                    assertTrue("$width x $height: guide strip must stay inside viewport: $instruction / $viewport", viewport.contains(instruction))
                    assertFalse("$width x $height: guide must not overlap the shutter", Rect.intersects(instruction, rect(screen, screen.shutter)))
                    assertTrue("$width x $height: instruction must have room for two complete lines", (screen.status.parent as View).height >= 35 && screen.status.lineCount <= 2)
                } finally { screen.closeFilterPreviews() }
            }
        }
    }

    fun testLevelStepOverridesPreviousCropAndZoomInstructions() {
        instrumentation.runOnMainSync {
            val context = configuredContext(320, 568)
            val screen = CameraScreen(context, CameraScreen.Actions({}, {}, {}, {}, {}, {}, {}))
            try {
                screen.updateAi(true)
                screen.overlay.framingWindow = crop
                screen.updateGuidancePresentation(align.copy(phase = GuideVisualPhase.ZOOM))
                screen.updateGuide(true)
                assertEquals(View.VISIBLE, screen.applyZoom.visibility)
                val level = align.copy(phase = GuideVisualPhase.LEVEL, message = "转动手机，让两条水平线重合")
                screen.overlay.levelDegrees = 1.8f
                screen.updateGuidancePresentation(level)
                layout(screen, 320, 568)
                assertInstruction(screen, level.message)
                assertEquals(View.GONE, screen.applyZoom.visibility)
                val bitmap = render(screen.overlay, 300, 400)
                try {
                    assertEquals(Color.GRAY, bitmap.getPixel(12, 12))
                    // Outside the shorter inclination line, the fixed reference has no independent green success cue.
                    val reference = bitmap.getPixel(181, 200)
                    assertTrue(Color.red(reference) > Color.red(Color.GRAY))
                    assertEquals(Color.red(reference), Color.green(reference))
                } finally { bitmap.recycle() }
            } finally { screen.closeFilterPreviews() }
        }
    }

    fun testHandheldReplayFollowsDiagonalRingFromLevelToReady() {
        instrumentation.runOnMainSync {
            val screen = CameraScreen(configuredContext(360, 640), CameraScreen.Actions({}, {}, {}, {}, {}, {}, {}))
            try {
                screen.updateAi(true)
                val filter = LevelFilter()
                val controller = CompositionAdviceController()
                val presenter = GuidePresentationController().also { it.selectionStarted() }
                val steps = mutableListOf<GuideVisualPhase>()
                var time = 1000L
                fun frame(tilt: Double, x: Float, y: Float): GuidancePresentation {
                    time += 100L
                    val r = Math.toRadians(tilt)
                    val gravity = LevelMath.rollDegrees((9.81 * sin(r)).toFloat(), (9.81 * cos(r)).toFloat(), 0f, 0)
                    val roll = filter.update(gravity, 0, time * 1_000_000L)
                    val subject = DetectedObject("person", .95f, NormalizedBox(x-.1f, y-.1f, x+.1f, y+.1f))
                    val raw = GuidanceState(GuidancePhase.READY, subject, null, null, 1f, 1f, trackId = 7, observedAtMs = time)
                    val state = controller.reduce(raw, null, time)
                    val guide = presenter.present(state, null, time, rollDegrees = roll)
                    screen.overlay.levelDegrees = roll
                    screen.overlay.state = state
                    screen.updateGuidancePresentation(guide, false)
                    assertInstruction(screen, guide.message)
                    if (steps.lastOrNull() != guide.phase) steps.add(guide.phase)
                    return guide
                }
                fun assertDiagonalRing(x: Float, y: Float) {
                    val bitmap = render(screen.overlay, 300, 400)
                    try {
                        val cx = (x * bitmap.width).toInt()
                        val cy = (y * bitmap.height).toInt()
                        val aroundRing = Rect(cx - 17, cy - 17, cx + 18, cy + 18)
                        val ringPixels = countPixels(bitmap, aroundRing) { r, g, b ->
                            maxOf(r, g, b) - minOf(r, g, b) > 20 && maxOf(r, g, b) > 165
                        }
                        assertTrue("The color ring must be at ($x, $y)", ringPixels > 80)
                        assertEquals("The reticle stays at the finder center", Color.rgb(250, 255, 255), bitmap.getPixel(150, 200))
                        val mx = (cx + 150) / 2
                        val my = (cy + 200) / 2
                        val dashes = countPixels(bitmap, Rect(mx - 10, my - 10, mx + 11, my + 11)) { r, g, b ->
                            r > 220 && g > 220 && b > 220
                        }
                        assertTrue("The guide must connect the center and the ring diagonally", dashes > 2)
                    } finally { bitmap.recycle() }
                }
                repeat(12) { frame(9.0, .82f, .78f) }
                repeat(14) { frame(1.0, .82f, .78f) }
                assertDiagonalRing(.82f, .78f)
                for (i in 1..8) {
                    val x = .82f - .02f * i
                    val y = .78f - .02f * i
                    val guide = frame(if (i % 2 == 0) 1.7 else 3.2, x, y)
                    assertEquals(GuideVisualPhase.ALIGN, guide.phase)
                    assertEquals(x, guide.destination!!.x, .0001f)
                    assertEquals(y, guide.destination!!.y, .0001f)
                }
                assertDiagonalRing(.66f, .62f)
                repeat(12) { assertEquals(GuideVisualPhase.ALIGN, frame(1.0, .5f, .62f).phase) }
                repeat(16) { frame(1.0, .5f, .5f) }
                assertEquals(listOf(GuideVisualPhase.ANALYZING, GuideVisualPhase.LEVEL, GuideVisualPhase.ALIGN,
                    GuideVisualPhase.HOLD_STILL, GuideVisualPhase.ALIGNED), steps)
            } finally { screen.closeFilterPreviews() }
        }
    }

    private fun configuredContext(width: Int, height: Int): ContextThemeWrapper {
        val config = Configuration(instrumentation.targetContext.resources.configuration).apply {
            orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = width; screenHeightDp = height; smallestScreenWidthDp = minOf(width, height)
            densityDpi = 160; fontScale = 1f
        }
        return ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.Theme_AI_Camera)
    }
    private fun assertInstruction(screen: CameraScreen, message: String) {
        assertEquals(message, screen.status.text.toString())
        assertEquals(View.VISIBLE, (screen.status.parent as View).visibility)
        assertTrue(screen.overlay.guideVisible)
    }
    private fun stateReport(screen: CameraScreen, name: String, p: GuidancePresentation) = JSONObject()
        .put("name", name).put("phase", p.phase.name).put("message", screen.status.text)
        .put("cropPreview", screen.overlay.showFramingPreview).put("diagnosticGeometry", screen.overlay.showDiagnosticGeometry)
    private fun layout(view: View, width: Int, height: Int) {
        repeat(2) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
        }
    }
    private fun render(overlay: GuidanceOverlay, width: Int, height: Int): Bitmap {
        layout(overlay, width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it); canvas.drawColor(Color.GRAY); overlay.draw(canvas)
        }
    }
    private fun save(view: View, dir: File, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }
    private fun colorfulPixels(bitmap: Bitmap) = countPixels(bitmap, Rect(0, 0, bitmap.width, bitmap.height)) { r, g, b ->
        maxOf(r, g, b) - minOf(r, g, b) > 20 && maxOf(r, g, b) > 165
    }
    private fun countPixels(bitmap: Bitmap, region: Rect, predicate: (Int, Int, Int) -> Boolean): Int {
        var count = 0
        for (y in region.top until region.bottom) for (x in region.left until region.right) {
            val pixel = bitmap.getPixel(x, y)
            if (predicate(Color.red(pixel), Color.green(pixel), Color.blue(pixel))) count++
        }
        return count
    }
    private fun rect(root: ViewGroup, child: View): Rect = Rect().also {
        child.getDrawingRect(it); root.offsetDescendantRectToMyCoords(child, it)
    }
    private fun descendants(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(descendants(root.getChildAt(i)))
    }
}
