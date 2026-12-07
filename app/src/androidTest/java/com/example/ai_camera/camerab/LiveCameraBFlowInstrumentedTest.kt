package com.example.ai_camera.camerab

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.test.InstrumentationTestCase
import android.view.Choreographer
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.camera.view.PreviewView
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModelProvider
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.BuildConfig
import com.example.ai_camera.MainActivity
import com.example.ai_camera.ShotReviewActivity
import com.example.ai_camera.review.ShotReviewModel
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.gallery.GalleryNavigation
import com.example.ai_camera.ui.ColorPalettePad
import com.example.ai_camera.ui.CameraScreen
import com.example.ai_camera.ui.FilterRecommendationTray
import com.example.ai_camera.camera.ShotRecords
import com.example.ai_camera.camera.canonicalRecipe
import com.example.ai_camera.ui.titleResource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Drives CameraX, the user-facing mode controls and MediaStore, including AVD file cameras. */
@Suppress("DEPRECATION")
class LiveCameraBFlowInstrumentedTest : InstrumentationTestCase() {
    /** Change the real finder, press the shutter, then inspect the published, EXIF-oriented JPEG. */
    fun testPhotoRatiosMatchLiveFinderAndSavedJpeg() {
        if (Build.VERSION.SDK_INT < 29) return // Uses the scoped MediaStore originals.
        val context = instrumentation.targetContext
        val arguments = (instrumentation as CompatibilityTestRunner).replayArguments
        val captureUi = arguments.getString("captureUi") == "true"
        val verifyTwoX = arguments.getString("ratioZoom") == "2"
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val captures = mutableListOf<android.net.Uri>()
        val records = ShotRecords(context)
        try {
            val screen = ui { descendants(activity.window.decorView).filterIsInstance<CameraScreen>().first() }
            fun streaming() = screen.shutter.isEnabled && screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING
            // A cold emulator may spend more than one minute starting its camera service.
            // Only initial startup gets this allowance. Each aspect rebind still has 25s.
            if (!until(120_000) { ui { streaming() } }) fail(ui {
                "Camera startup timed out: stream=${screen.preview.previewStreamState.value}, " +
                    "frame=${screen.preview.width}x${screen.preview.height}, aspectReady=${screen.matchesSelectedRatio}, " +
                    "shutter=${screen.shutter.isEnabled}"
            })
            ui { click(activity, "切换至后置相机") }
            assertTrue(until(25_000) { ui { streaming() } })
            fun atTwoX() = screen.zoomLabel.text.toString().removeSuffix("×").toFloatOrNull()?.let { kotlin.math.abs(it - 2f) < .01f } == true
            if (verifyTwoX) {
                ui { if (!atTwoX()) assertTrue("This camera must advertise a 2× preset", click(activity, "变焦至 2×")) }
                assertTrue("2× was not applied before aspect switching", until(10_000) { ui { atTwoX() && streaming() } })
            }
            val config = screen.resources.configuration
            val night = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val directory = if (captureUi) File(context.filesDir,
                "camera-viewport/${screen.width}x${screen.height}-${if (night) "night" else "day"}").apply { mkdirs() } else null
            val rows = JSONArray()
            val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
            for ((label, portraitAspect) in listOf("9:16" to 9.0 / 16, "1:1" to 1.0, "3:4" to .75)) {
                val visibleLabel = if (landscape) label.split(":").reversed().joinToString(":") else label
                val changed = ui {
                    val button = descendants(screen).filterIsInstance<TextView>().single { it.isShown && it.contentDescription?.startsWith("照片画幅：") == true }
                    val different = button.text.toString() != visibleLabel
                    assertTrue(button.performClick())
                    different
                }
                if (directory != null && label == "9:16") {
                    instrumentation.waitForIdleSync()
                    val menu = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try { File(directory, "ratio-picker.png").outputStream().use { menu.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                    finally { menu.recycle() }
                }
                ui {
                    assertTrue(click(activity, "照片画幅：$visibleLabel"))
                    if (changed) assertFalse("Cannot capture the old stream during layout", screen.shutter.isEnabled)
                    assertTrue(descendants(screen).any { it.isShown && it.contentDescription == "照片画幅：$visibleLabel，点按切换" })
                }
                val expected = if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) 1 / portraitAspect else portraitAspect
                assertTrue("New $label camera stream was not ready", until(25_000) { ui {
                    streaming() && kotlin.math.abs(screen.preview.width - screen.preview.height * expected) <= 2.0
                } })
                if (verifyTwoX) assertTrue("Shutter reopened before restoring 2× for $label", ui { atTwoX() })
                val finder = ui { Rect().also { assertTrue(screen.preview.getGlobalVisibleRect(it)) } }
                val windowPosition = ui { IntArray(2).also(screen::getLocationOnScreen) }
                val centerX = if (landscape) minOf(screen.width.toDouble(), screen.height * 16.0 / 9) / 2 else screen.width / 2.0
                val centerY = if (landscape) screen.height / 2.0 else minOf(screen.height.toDouble(), screen.width * 16.0 / 9) / 2
                assertEquals("Stable optical center X", windowPosition[0] + centerX, finder.exactCenterX().toDouble(), 1.0)
                assertEquals("Stable optical center Y", windowPosition[1] + centerY, finder.exactCenterY().toDouble(), 1.0)
                awaitLiveFrames(screen)
                if (label == "9:16") verifyLivePalette(activity, screen, finder, directory)
                val name = label.replace(':', '-')
                val previous = photos(context).keys
                val window = if (directory != null) checkNotNull(instrumentation.uiAutomation.takeScreenshot()) else null
                // Snapshot the actual texture and press the real shutter on the same main-loop turn.
                val reference = ui {
                    displayedPreview(screen.preview).also {
                        assertTrue("Shutter blocked for $label", tapControl(activity, screen.shutter))
                    }
                }
                try {
                    assertEquals(finder.width(), reference.width)
                    assertEquals(finder.height(), reference.height)
                    if (directory != null) {
                        File(directory, "$name-preview.png").outputStream().use { check(reference.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        File(directory, "$name-screen.png").outputStream().use { check(checkNotNull(window).compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    }
                } finally { window?.recycle(); reference.recycle() }
                var savedName: String? = null
                assertTrue("No published $label JPEG", until(30_000) {
                    savedName = photos(context).keys.firstOrNull { it !in previous && it.endsWith("_original.jpg") }
                    savedName != null
                })
                val id = checkNotNull(resolver.query(collection, arrayOf("_id"), "relative_path = ? AND _display_name = ?",
                    arrayOf("Pictures/AICamera/", checkNotNull(savedName)), null)).use { check(it.moveToFirst()); it.getLong(0) }
                val uri = ContentUris.withAppendedId(collection, id)
                captures.add(uri)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                checkNotNull(resolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
                val rotation = checkNotNull(resolver.openInputStream(uri)).use { ExifInterface(it).rotationDegrees }
                val quarterTurn = rotation == 90 || rotation == 270
                val width = if (quarterTurn) bounds.outHeight else bounds.outWidth
                val height = if (quarterTurn) bounds.outWidth else bounds.outHeight
                assertTrue(width > 0 && height > 0)
                val record = checkNotNull(records.read(uri)).getJSONObject("capture")
                val viewport = record.getString("viewport_aspect")
                val shotZoom = record.getDouble("shutter_zoom")
                if (verifyTwoX) assertEquals("Saved shot must use the selected zoom", 2.0, shotZoom, .01)
                assertEquals(android.util.Rational(finder.width(), finder.height()).toString(), viewport)
                assertEquals("Saved $label crop differs from the live finder", finder.width().toDouble() / finder.height(),
                    width.toDouble() / height, .004)
                rows.put(JSONObject().put("ratio", label).put("finderPx", finder.flattenToString())
                    .put("savedWidth", width).put("savedHeight", height).put("exifRotation", rotation)
                    .put("viewport", viewport).put("shutterZoom", shotZoom))
                if (directory != null) {
                    checkNotNull(resolver.openInputStream(uri)).use { source ->
                        File(directory, "$name-original.jpg").outputStream().use { source.copyTo(it) }
                    }
                    File(directory, "metrics.json").writeText(rows.toString(2))
                }
                assertTrue(until(8_000) { ui { streaming() } })
            }
        } finally {
            captures.forEach { resolver.delete(it, null, null); records.remove(it) }
            ui { activity.finish() }
        }
    }

    private fun displayedPreview(preview: PreviewView): Bitmap {
        val texture = checkNotNull(preview.bitmap)
        // PreviewView.bitmap contains its CameraX transformation. Its parent also
        // applies this View matrix when zoom exceeds the camera's hardware range.
        if (preview.matrix.isIdentity) return texture
        return try {
            Bitmap.createBitmap(preview.width, preview.height, Bitmap.Config.ARGB_8888).also { displayed ->
                Canvas(displayed).drawBitmap(texture, preview.matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        } finally { texture.recycle() }
    }

    private fun awaitLiveFrames(screen: CameraScreen) {
        // STREAMING can still describe the previous binding while CameraX replaces its TextureView.
        // Wait for three distinct producer frames on the same surface after layout has settled.
        instrumentation.waitForIdleSync()
        var surface: android.graphics.SurfaceTexture? = null
        var timestamp = 0L
        var frames = 0
        assertTrue("No fresh preview frames after changing ratio", until(20_000) { ui {
            val texture = descendants(screen.preview).filterIsInstance<TextureView>().firstOrNull { it.isAvailable }
            val current = texture?.surfaceTexture
            if (current !== surface) {
                surface = current
                timestamp = 0L
                frames = 0
            }
            val next = current?.timestamp ?: 0L
            if (next > timestamp) { timestamp = next; frames++ }
            frames >= 3 && screen.shutter.isEnabled && screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING
        } })
    }

    private fun verifyLivePalette(activity: Activity, screen: CameraScreen, finder: Rect, directory: File?) {
        fun bounds(view: View) = Rect().also {
            assertTrue("Clipped or hidden: ${view.contentDescription}", view.isShown && view.getGlobalVisibleRect(it))
            assertEquals(view.width, it.width())
            assertEquals(view.height, it.height())
        }
        // Changing ratio posts a CameraX rebind on the main queue. The control can be
        // temporarily disabled between the first correctly sized layout and the new OPEN event.
        val paletteLabel = "打开调色盘"
        val tapped = until(10_000) { ui {
            val entry = control(activity, paletteLabel)
            entry != null && touchable(entry) && screen.shutter.isEnabled &&
                screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING && tapControl(activity, entry)
        } }
        if (!tapped) {
            val state = ui {
                val entry = descendants(screen).first { it.contentDescription == paletteLabel }
                generateSequence(entry) { it.parent as? View }.joinToString(" / ") {
                    val rect = Rect(); it.getGlobalVisibleRect(rect)
                    "${it.javaClass.simpleName} $rect enabled=${it.isEnabled} alpha=${it.alpha} visible=${it.visibility}"
                }
            }
            fail("Could not tap palette after rebind: $state")
        }
        assertTrue("Palette did not open", until(5_000) { ui { control(activity, "收起调色") != null } })
        // The pad glass uses an animated tray. Measure its completed on-screen position.
        val scale = android.provider.Settings.Global.getFloat(activity.contentResolver, "animator_duration_scale", 1f)
        SystemClock.sleep((320 * scale).toLong() + 250)
        instrumentation.waitForIdleSync()
        ui {
            val tray = checkNotNull(control(activity, "推荐与调色托盘"))
            val panel = bounds(tray)
            val nav = bounds(descendants(screen).filterIsInstance<GalleryNavigation>().single())
            val shutter = bounds(screen.shutter)
            assertTrue(panel.contains(bounds(descendants(tray).filterIsInstance<ColorPalettePad>().first { it.isShown })))
            assertFalse("Palette obscures shutter: $panel / $shutter", Rect.intersects(panel, shutter))
            assertFalse("Palette obscures navigation: $panel / $nav", Rect.intersects(panel, nav))
            assertFalse("Shutter obscures navigation: $shutter / $nav", Rect.intersects(shutter, nav))
            assertEquals(finder, bounds(screen.preview))
        }
        if (directory != null) {
            val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                File(directory, "9-16-palette.png").outputStream().use { check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { screenshot.recycle() }
        }
        assertTrue(ui { tapControl(activity, checkNotNull(control(activity, "收起调色"))) })
        assertTrue("Manual palette did not close", until(5_000) { ui {
            control(activity, "推荐与调色托盘") == null && bounds(screen.preview) == finder
        } })
    }

    fun testRearWheelProducesTheDisplayedHighZoomCrop() {
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT < 29) return
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val captures = mutableListOf<android.net.Uri>()
        try {
            val screen = ui { descendants(activity.window.decorView).filterIsInstance<CameraScreen>().first() }
            ui { click(activity, "切换至后置相机") }
            assertTrue(until(20_000) { ui { screen.shutter.isEnabled &&
                screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING } })
            val scales = mutableListOf<Float>()
            val sizes = listOf(10f, 50f).map { ratio ->
                assertTrue(until(8_000) { ui { screen.shutter.isEnabled } })
                ui {
                    if (!screen.zoom.isShown) {
                        val current = descendants(screen).first { it.isShown && it.contentDescription?.startsWith("当前变焦") == true }
                        assertTrue(current.performLongClick())
                    }
                    val ruler = screen.zoom
                    assertTrue(ruler.isShown)
                    assertTrue(ruler.maxZoom >= ratio)
                    ruler.choose(Math.round((ratio - ruler.minZoom) * ruler.max / (ruler.maxZoom - ruler.minZoom)))
                }
                assertTrue("Wheel did not settle at $ratio", until(8_000) { ui {
                    kotlin.math.abs(screen.zoomLabel.text.toString().removeSuffix("×").toFloat() - ratio) < .02f
                } })
                scales.add(ui { screen.preview.scaleX })
                val previous = photos(context).keys
                assertTrue(ui { screen.shutter.performClick() })
                var name: String? = null
                assertTrue("No JPEG at $ratio", until(20_000) {
                    name = photos(context).keys.firstOrNull { it !in previous && it.endsWith("_original.jpg") }
                    name != null
                })
                val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val resolver = context.contentResolver
                val id = resolver.query(collection, arrayOf("_id"), "relative_path = ? AND _display_name = ?",
                    arrayOf("Pictures/AICamera/", name!!), null)!!.use { check(it.moveToFirst()); it.getLong(0) }
                val uri = android.content.ContentUris.withAppendedId(collection, id)
                captures += uri
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                assertTrue(bounds.outWidth > 0 && bounds.outHeight > 0)
                bounds.outWidth to bounds.outHeight
            }
            val scaleChange = scales.last() / scales.first()
            assertEquals(sizes.first().first / scaleChange, sizes.last().first.toFloat(), 2f)
            assertEquals(sizes.first().second / scaleChange, sizes.last().second.toFloat(), 2f)
            android.util.Log.i("FieldZoom", "10x to 50x: preview scales=$scales, saved JPEG dimensions=$sizes")
        } finally {
            captures.forEach { context.contentResolver.delete(it, null, null) }
            ui { activity.finish() }
        }
    }

    fun testRealRearCameraAiAndSingleShot() = runRearCamera(false)

    /** adb reverse routes the device to the configured real VLM service. Optional tapX/tapY select
     * the known subject in the emulator's camera video. The operator can pan a physical camera. */
    fun testCloudRearCameraAiAndSingleShot() = runRearCamera(true)

    fun testCloudShutterDuringPlanning() = runRearCamera(true, earlyShutter = true)

    private fun runRearCamera(cloud: Boolean, earlyShutter: Boolean = false) {
        if (cloud) assertTrue("Cloud backend URL missing from build", BuildConfig.CLOUD_CAMERA_URL.isNotBlank())
        val args = (instrumentation as CompatibilityTestRunner).replayArguments
        val autoLookOnly = args.getString("autoLookOnly") == "true"
        val requireReady = autoLookOnly || args.getString("requireReady") == "true"
        val context = instrumentation.targetContext
        val modeName = if (earlyShutter) "cloud-early" else if (cloud) "cloud" else "device"
        val captureUi = args.getString("captureUi") == "true"
        val diagnostics = args.getString("diagnostics") == "true"
        val evidence = if (captureUi || diagnostics)
            File(context.filesDir, "dual-mode-ui/$modeName").apply { mkdirs() } else null
        val capturedStages = mutableSetOf<String>()
        fun screenshot(stage: String) {
            if (!captureUi || evidence == null || !capturedStages.add(stage)) return
            val committed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                val frames = Choreographer.getInstance()
                frames.postFrameCallback { frames.postFrameCallback { committed.countDown() } }
            }
            check(committed.await(3, TimeUnit.SECONDS)) { "Screen did not draw $stage" }
            SystemClock.sleep(240)
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Missing screenshot for $stage" }
            try {
                File(evidence, "$stage.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
        val baseline = photos(context).keys
        val states = JSONArray()
        val report = JSONObject().put("device", Build.MODEL).put("sample", "live rear camera")
            .put("requestedMode", if (cloud) "cloud" else "device").put("earlyShutter", earlyShutter).put("autoLookOnly", autoLookOnly)
            .put("sourceSnapshot", BuildConfig.SOURCE_SNAPSHOT_SHA256)
            .put("reviewOpened", false).put("zoomApplied", false).put("sdkReview", false)
            .put("copySaved", false).put("selectionConfirmed", false).put("guidance", states)
        val reviewMonitor = instrumentation.addMonitor(ShotReviewActivity::class.java.name, null, false)
        var camera: MainActivity? = null
        var review: ShotReviewActivity? = null
        try {
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as MainActivity
            camera = activity
            val screen = ui { descendants(activity.window.decorView).filterIsInstance<CameraScreen>().first() }
            assertTrue("Rear camera did not open", until(25_000) { ui { screen.shutter.isEnabled } })
            ui { click(activity, "切换至后置相机") }
            assertTrue("No real CameraX stream", until(20_000) { ui {
                screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING && screen.shutter.isEnabled
            } })
            report.put("previewStreaming", true)
            args.getString("startZoom")?.let { label ->
                val changed = ui { click(activity, "变焦至 $label") || screen.zoomLabel.text.toString() == label }
                assertTrue("Starting zoom unavailable", changed && until(10_000) { ui { screen.zoomLabel.text.toString() == label } })
                report.put("startZoom", label)
            }
            ui { click(activity, "开启 AI 构图模式") }
            val choice = if (cloud) "云端模式" else "端侧模式"
            assertTrue("AI mode picker did not open", until(5_000) { ui { control(activity, choice) != null } })
            screenshot("01-mode-picker")
            assertTrue("Could not select $choice", ui { click(activity, choice) })
            report.put("selectedModeButton", choice)
            assertTrue("AI mode not enabled", until(10_000) { ui { control(activity, "关闭 AI 构图模式") != null } })
            report.put("aiEnabled", true)
            // Allow CameraX to rebind its shared analysis stream before selecting a real subject.
            assertTrue(until(15_000) { ui { screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING } })
            val warmup = args.getString("tapWarmupMs")?.toLong()?.coerceIn(0, 30_000) ?: 1500L
            report.put("tapWarmupMs", warmup)
            SystemClock.sleep(warmup)
            screenshot("02-select-subject")
            val tapX = args.getString("tapX")?.toFloat() ?: .5f
            val tapY = args.getString("tapY")?.toFloat() ?: .5f
            report.put("tapX", tapX).put("tapY", tapY)
            val handled = ui { tap(screen.preview, tapX, tapY) }
            report.put("centerTapHandled", handled)
            assertTrue(handled)
            var lastState = ""
            var zoomAt = 0L
            val started = SystemClock.uptimeMillis()
            var lastTapAt = started
            var missed = false
            var pressedEarly = false
            val fixedTap = args.getString("fixedTap") == "true"
            val deadline = if (!requireReady) Long.MAX_VALUE else started + if (cloud) 120_000L else 47_000L
            var livePreset: FilterPresetId? = null
            var lastCardTap = -1000L
            var strictShot = false
            var readiness = ""
            var pausedCards = false
            val transitions = JSONArray()
            report.put("cardAvailability", transitions)
            fun observe(durationMs: Long, stopOnMiss: Boolean) = until(minOf(durationMs, deadline - SystemClock.uptimeMillis())) {
                var stage: String? = null
                val done = ui {
                    val now = SystemClock.uptimeMillis()
                    val p = screen.overlay.presentation
                    val phase = p?.phase?.name.orEmpty()
                    val tracking = screen.overlay.state?.trackingStatus?.name.orEmpty()
                    val text = screen.status.text.toString()
                    val zoom = screen.zoomLabel.text.toString()
                    val signature = listOf(phase, tracking, text, zoom).joinToString("|")
                    if (signature != lastState) {
                        if (diagnostics) android.util.Log.i("FieldCameraTest", "$modeName $signature crop=${p?.cropFrame}")
                        val entry = JSONObject().put("elapsedMs", now - started).put("phase", phase)
                            .put("tracking", tracking).put("status", text).put("zoom", zoom)
                        p?.destination?.let { entry.put("targetCenter", JSONArray(listOf(it.x, it.y))) }
                        states.put(entry)
                        lastState = signature
                        stage = when {
                            text.contains("正在比较云端取景方案") -> "03-planning"
                            phase == "ALIGN" -> "04-calibration"
                            text.contains("正在比较实际滤镜") -> "05-filter-selection"
                            else -> null
                        }
                    }
                    if (tracking == "TRACKING" && screen.overlay.state?.trackId != null)
                        report.put("selectionConfirmed", true)
                    if (zoomAt == 0L && screen.applyZoom.isShown && screen.applyZoom.isEnabled) {
                        report.put("zoomButton", screen.applyZoom.contentDescription)
                        if (screen.applyZoom.performClick()) {
                            zoomAt = now
                            report.put("zoomApplied", true)
                        }
                    }
                    missed = phase == "SUBJECT_MISSED" || (fixedTap && phase == "SELECT_TARGET" &&
                        now - lastTapAt > 1500L && !report.getBoolean("selectionConfirmed"))
                    if (earlyShutter && !pressedEarly && text.contains("正在比较云端取景方案")) {
                        report.put("shutterEnabledDuringPlanning", screen.shutter.isEnabled)
                        report.put("shutterPhase", text).put("shutterDuringPlanningAtMs", now - started)
                        pressedEarly = screen.shutter.isEnabled && screen.shutter.performClick()
                    }
                    if (requireReady && !autoLookOnly && livePreset != null) {
                        control(activity, "收起调色")?.let { handle -> tapControl(activity, handle) }
                    }
                    val original = control(activity, "原图")
                    val tray = original?.parent as? FilterRecommendationTray
                    val cards = tray?.let { (0 until it.childCount).map(it::getChildAt).filter { card ->
                        card.isShown && card.isClickable && !card.contentDescription.isNullOrBlank()
                    } }.orEmpty()
                    val candidate = if (autoLookOnly) original?.takeIf { tray?.selectedCard() === it && cards.size == 3 }
                        else cards.firstOrNull { it !== original } ?: original
                    val available = original != null && candidate != null && phase == "ALIGNED" &&
                        tracking == "TRACKING" && touchable(original) && touchable(candidate)
                    val availability = when {
                        available -> "selectable"
                        original != null -> "visible_paused"
                        else -> "hidden"
                    }
                    if (readiness != availability) {
                        transitions.put(JSONObject().put("elapsedMs", now - started).put("state", availability))
                        if (availability == "visible_paused") pausedCards = true
                        if (pausedCards && available) {
                            report.put("cardsResumedAtMs", now - started)
                            pausedCards = false
                        }
                        readiness = availability
                    }
                    if (requireReady && available && candidate != null && tray != null && now <= deadline) {
                        val label = candidate.contentDescription.toString()
                        val preset = if (candidate === original) FilterPresetId.NATURAL else FilterPresetId.entries.single {
                            activity.getString(it.titleResource()) == label.substringBefore('，')
                        }
                        if (!report.has("firstSelectableAtMs")) report.put("firstSelectableAtMs", now - started)
                        if (autoLookOnly) {
                            assertTrue("Banner must present the suggestion", text.contains("已对齐") && (text.contains("推荐") || text.contains("建议保留原图")))
                            livePreset = preset
                            report.put("liveCard", label).put("liveStatus", text)
                                .put("previewLayerType", screen.preview.layerType)
                        } else if ((livePreset != preset || tray.selectedCard() !== candidate) && now - lastCardTap > 500L) {
                            if (tapControl(activity, candidate)) {
                                if (!report.has("firstUsableCardTapAtMs")) report.put("firstUsableCardTapAtMs", now - started)
                                lastCardTap = now
                                livePreset = preset
                                report.put("liveCard", label)
                            }
                        }
                        if (livePreset == preset && now > lastCardTap && tray.selectedCard() === candidate) {
                            if (captureUi && "06-live-filters" !in capturedStages) stage = "06-live-filters"
                            else if (touchable(screen.shutter) && tapControl(activity, screen.shutter)) {
                                strictShot = true
                                report.put("shutterAfterSelectionAtMs", now - started).put("zoomAtShutter", zoom)
                            }
                        }
                    }
                    (stopOnMiss && missed) || when {
                        earlyShutter -> pressedEarly
                        requireReady -> strictShot
                        cloud -> available
                        else -> (available || text.contains("拍摄并试选滤镜")) &&
                            (zoomAt == 0L || now - zoomAt > 1500)
                    }
                }
                if (!earlyShutter) stage?.let(::screenshot)
                done
            }
            observe(if (cloud) 120_000 else 35_000, true)
            var tries = 1
            val maxTries = if (fixedTap) 4 else 2
            while (tries < maxTries && SystemClock.uptimeMillis() < deadline && (missed || !report.getBoolean("selectionConfirmed"))) {
                tries++
                val retap = ui {
                    val objectBox = screen.overlay.detectionBoxes.maxByOrNull { it.score }?.box
                    val point = if (fixedTap) {
                        report.put("retrySelection", "same subject and fixed coordinates")
                        tapX to tapY
                    } else if (objectBox != null) {
                        report.put("retrySelection", "visible detection")
                        objectBox.centerX to objectBox.centerY
                    } else {
                        report.put("retrySelection", "live preview texture")
                        texturedPoint(screen.preview)
                    }
                    lastTapAt = SystemClock.uptimeMillis()
                    point != null && tap(screen.preview, point.first, point.second)
                }
                report.put("retryTapHandled", retap)
                if (retap) observe(if (cloud) 150_000 else 12_000, fixedTap)
                else break
            }
            report.put("tapAttempts", tries)
            val hasLiveCards = if (requireReady) report.has("firstSelectableAtMs")
                else ui { control(activity, "原图")?.let(::touchable) == true }
            report.put("liveCardsVisible", hasLiveCards)
            if (cloud && !earlyShutter) assertTrue("Cloud recommendation did not reach live cards", hasLiveCards)
            if (requireReady) {
                assertTrue("Tap did not lock the subject", report.getBoolean("selectionConfirmed"))
                assertTrue("Recommendation did not reach live cards", hasLiveCards)
                assertTrue("No enabled, selected card could be used to capture before the deadline", strictShot)
            }
            if (hasLiveCards && !earlyShutter && !requireReady) {
                screenshot("06-live-filters")
                val liveTray = ui { descendants(activity.window.decorView)
                    .filterIsInstance<com.example.ai_camera.ui.FilterRecommendationTray>().first { it.isShown } }
                val sampled = ui {
                    val cards = descendants(liveTray).filter { it.isShown && it.isClickable &&
                        !it.contentDescription.isNullOrBlank() }.toList()
                    val original = cards.first { it.contentDescription == "原图" }
                    val candidate = cards.firstOrNull { it !== original } ?: original
                    check(touchable(candidate) && candidate.performClick())
                    control(activity, "收起调色")?.let { handle -> check(handle.performClick()) }
                    check(touchable(original) && original.performClick())
                    candidate.contentDescription.toString()
                }
                report.put("liveCard", sampled)
            }
            if (!strictShot) report.put("zoomAtShutter", ui { screen.zoomLabel.text.toString() })
            if (earlyShutter) assertTrue("Never reached planning with an enabled shutter", pressedEarly)
            else if (!strictShot) assertTrue("Shutter unavailable", ui { screen.shutter.isEnabled && screen.shutter.performClick() })
            report.put("shutterPressed", true)
            var newPhotos = emptyMap<String, Long>()
            assertTrue("No published original after shutter", until(30_000) {
                newPhotos = photos(context).filterKeys { it !in baseline }
                newPhotos.any { (name, size) -> name.endsWith("_original.jpg") && size > 0 }
            })
            report.put("publishedAfterCapture", JSONObject(newPhotos))
            val shot = checkNotNull(reviewMonitor.waitForActivityWithTimeout(8_000) as? ShotReviewActivity) {
                "Rear AI single capture did not open the review"
            }
            review = shot
            val group = shot.intent.getStringExtra(ShotReviewActivity.B_COMPOSITION)?.let(::JSONObject)
            val looks = group?.optJSONArray("looks") ?: JSONArray()
            val sdkIds = (0 until looks.length()).mapNotNull { looks.optJSONObject(it) }
                .filter { it.optString("role") == "filter" }.map { it.optString("lookId") }
            report.put("reviewOpened", true).put("sdkReview", group != null)
            val model = ui { ViewModelProvider(shot)[ShotReviewModel::class.java] }
            assertTrue("Review preview did not render", until(20_000) { ui { model.ready } })
            screenshot("07-review")
            report.put("availableLooks", ui { JSONArray(model.candidates) })
            val cloudRanks = shot.intent.getStringArrayListExtra("cloud_ranks").orEmpty()
            if (cloud && !earlyShutter) {
                assertTrue("No VLM recommendations in review", cloudRanks.size in 1..2)
                assertEquals(cloudRanks.size, shot.intent.getFloatArrayExtra("cloud_strengths")?.size)
                val rendererVersion = shot.intent.getStringExtra("cloud_renderer_version")
                val planId = shot.intent.getStringExtra("cloud_plan_id")
                assertEquals(com.example.ai_camera.filter.render.CloudFilterTrials.RENDERER_VERSION, rendererVersion)
                assertFalse("Capture lost the cloud plan binding", planId.isNullOrBlank())
                report.put("cloudRendererVersion", rendererVersion).put("cloudPlanId", planId)
                    .put("cloudOriginalFallback", shot.intent.getBooleanExtra("cloud_original_fallback", false))
                report.put("cloudRanks", JSONArray(cloudRanks)).put("cloudStrengths", JSONArray(
                    shot.intent.getFloatArrayExtra("cloud_strengths")!!.map { it.toDouble() }))
            }
            if (!cloud || earlyShutter) assertTrue("Unexpected cloud ranks on device-only or early shot", cloudRanks.isEmpty())
            if (requireReady) {
                val selected = checkNotNull(livePreset).name
                val ranks = if (cloud) cloudRanks else shot.intent.getStringArrayListExtra("ranks").orEmpty()
                val strengths = checkNotNull(shot.intent.getFloatArrayExtra(if (cloud) "cloud_strengths" else "rank_strengths"))
                val index = ranks.indexOf(selected)
                assertEquals("Live choice missing in capture", selected, shot.intent.getStringExtra("capture_filter"))
                val captureStrength = shot.intent.getFloatExtra("capture_strength", -1f)
                val matrix = shot.intent.getBooleanExtra("capture_color_matrix", false)
                if (index in strengths.indices && selected != FilterPresetId.NATURAL.name) {
                    assertEquals("Live and capture strengths differ", strengths[index], captureStrength, 0f)
                    if (!cloud) assertEquals(checkNotNull(shot.intent.getBooleanArrayExtra("rank_color_matrices"))[index], matrix)
                }
                report.put("capturedLivePreset", selected).put("captureStrength", captureStrength)
                    .put("captureColorMatrix", matrix).put("captureRecipeVerified", true)
                assertEquals(ui { model.captureKey }, ui { model.selected })
                val frozen = checkNotNull(JSONObject(checkNotNull(shot.intent.getStringExtra("capture_recipe"))).canonicalRecipe())
                report.put("captureRecipe", JSONObject(shot.intent.getStringExtra("capture_recipe")!!))
                if (autoLookOnly) {
                    assertEquals(FilterPresetId.NATURAL.name, selected)
                    assertFalse("Automatic capture unexpectedly acquired a user lock", shot.intent.getBooleanExtra("capture_filter_locked", true))
                    assertFalse(report.has("firstUsableCardTapAtMs"))
                    assertTrue(frozen.isNoOp)
                }
                assertEquals(selected, frozen.presetId.name)
                assertEquals(captureStrength, frozen.intensity, 0f)
                if (selected != FilterPresetId.NATURAL.name) {
                    val styled = android.net.Uri.parse(checkNotNull(shot.intent.getStringExtra("captured")))
                    assertTrue("Styled capture reused the original URI", styled != shot.intent.data)
                    val record = checkNotNull(ShotRecords(context).read(styled))
                    assertEquals(shot.intent.data.toString(), record.getString("original_uri"))
                    assertEquals(frozen, record.getJSONObject("recipe").canonicalRecipe())
                    val size = context.contentResolver.openFileDescriptor(styled, "r")?.use { it.statSize } ?: -1L
                    assertTrue("Empty styled capture", size > 0)
                    report.put("styledCaptureBytes", size)
                    if (captureStrength > 0f) {
                        val delta = savedColourDifference(context, checkNotNull(shot.intent.data), styled)
                        report.put("savedMeanChannelDifference", delta)
                    }
                }
            } else if (earlyShutter) {
                assertTrue("Original missing after early shot", ui { FilterPresetId.NATURAL.name in model.candidates })
                assertTrue("Early review should offer manual filters", ui { model.catalogOnly && model.candidates.size > 1 })
                report.put("copyResult", "Captured before recommendation")
            } else if (cloud && cloudRanks == listOf(FilterPresetId.NATURAL.name)) {
                report.put("copyResult", "Original is the only selected look and is already published")
                assertTrue("Manual filters should be available alongside the original", ui {
                    model.catalogOnly && model.candidates.size > 1 && model.selected == FilterPresetId.NATURAL.name
                })
            } else {
                val candidate = checkNotNull(ui { model.candidates.firstOrNull {
                    it != model.captureKey && it != FilterPresetId.NATURAL.name
                } }) { "Review has no selectable non-original look" }
                assertTrue("Filter card was not clickable", ui { click(shot, model.title(candidate)) })
                assertTrue("Filter preview unavailable", until(20_000) { ui {
                    model.ready && model.selected == candidate && control(shot, "保存副本")?.isEnabled == true
                } })
                assertTrue(ui { click(shot, "保存副本") })
                assertTrue("Filtered copy not published", until(45_000) { ui { model.lastCopy != null } })
                val copy = ui { checkNotNull(model.lastCopy) }
                val bytes = context.contentResolver.openFileDescriptor(copy, "r")?.use { it.statSize } ?: -1L
                assertTrue("Saved copy is empty", bytes > 0)
                report.put("copySaved", true).put("copyBytes", bytes).put("selectedLook", candidate)
                    .put("selectedLookSource", if (candidate in sdkIds) "Camera B SDK" else "native")
                if (cloud && !earlyShutter) {
                    val applied = checkNotNull(ShotRecords(context).read(copy)?.getJSONObject("recipe")?.canonicalRecipe())
                    assertTrue(applied.presetId.name in cloudRanks)
                    report.put("selectedLookSource", "qwen3-vl-plus")
                }
            }
            assertTrue(ui { click(shot, "继续拍摄") })
            assertTrue("Camera did not resume", until(20_000) { ui {
                screen.preview.previewStreamState.value == PreviewView.StreamState.STREAMING && screen.shutter.isEnabled
            } })
            report.put("returnedToCamera", true)
            report.put("passed", true)
        } finally {
            if (evidence != null && diagnostics) {
                File(evidence, "pipeline.csv").writeText(PipelineDiagnostics.snapshotCsv())
            }
            val published = photos(context).filterKeys { it !in baseline }
            report.put("publishedAtEnd", JSONObject(published))
            val filename = when {
                earlyShutter -> "cloud-camera-early-shutter.json"
                cloud -> "cloud-camera-live.json"
                else -> "camera-b-live.json"
            }
            File(context.filesDir, filename).writeText(report.toString(2))
            instrumentation.removeMonitor(reviewMonitor)
            ui { review?.finish(); camera?.finish() }
        }
    }

    private fun savedColourDifference(context: Context, original: android.net.Uri, styled: android.net.Uri): Double {
        fun decode(uri: android.net.Uri) = checkNotNull(com.example.ai_camera.review.loadShotThumbnail(context, uri, 96, srgb = true))
        val before = decode(original)
        try {
            val after = decode(styled)
            try {
                assertEquals(before.width, after.width)
                assertEquals(before.height, after.height)
                // Exclude the border and watermark when comparing the two exports of this same exposure.
                val xs = before.width / 10 until before.width - before.width / 10
                val ys = before.height / 10 until before.height - before.height / 10
                var sum = 0L
                for (y in ys) for (x in xs) {
                    val a = before.getPixel(x, y)
                    val b = after.getPixel(x, y)
                    for (shift in 0..16 step 8) sum += kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255))
                }
                return sum / (3.0 * xs.count() * ys.count())
            } finally { after.recycle() }
        } finally { before.recycle() }
    }

    private fun touchable(view: View): Boolean = view.isAttachedToWindow && view.isShown && view.isClickable &&
        generateSequence(view) { it.parent as? View }.all { it.isEnabled && it.alpha > 0f } &&
        view.getGlobalVisibleRect(Rect())

    /** Dispatch through the window so clipping and parent touch interception apply as they do for a finger. */
    private fun tapControl(activity: Activity, target: View): Boolean {
        val bounds = Rect()
        val root = activity.window.decorView
        if (!touchable(target) || !target.getGlobalVisibleRect(bounds) || root.width <= 0 || root.height <= 0) return false
        return tap(root, bounds.exactCenterX() / root.width, bounds.exactCenterY() / root.height)
    }

    private fun tap(view: View, x: Float, y: Float): Boolean {
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int, time: Long): Boolean {
            val event = MotionEvent.obtain(down, time, action, view.width * x, view.height * y, 0)
            return try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        return dispatch(MotionEvent.ACTION_DOWN, down) && dispatch(MotionEvent.ACTION_UP, down + 30)
    }

    // PreviewView contains only the live camera surface. Find a patch with detail along both axes.
    private fun texturedPoint(view: PreviewView): Pair<Float, Float>? {
        val source = view.bitmap ?: return null
        val size = 112
        val small = Bitmap.createScaledBitmap(source, size, size, true)
        val pixels = IntArray(size * size)
        try {
            small.getPixels(pixels, 0, size, 0, 0, size, size)
        } finally {
            if (small !== source) small.recycle()
            source.recycle()
        }
        for (i in pixels.indices) {
            val c = pixels[i]
            pixels[i] = ((c ushr 16 and 255) + 2 * (c ushr 8 and 255) + (c and 255)) / 4
        }
        var best = -1.0
        var point = .5f to .5f
        for (y in 23..89 step 3) for (x in 23..89 step 3) {
            var xx = 0.0; var yy = 0.0; var xy = 0.0
            for (dy in -3..3) for (dx in -3..3) {
                val k = (y + dy) * size + x + dx
                val gx = pixels[k + 1] - pixels[k - 1]
                val gy = pixels[k + size] - pixels[k - size]
                xx += gx * gx; yy += gy * gy; xy += gx * gy
            }
            val texture = (xx + yy - kotlin.math.hypot(xx - yy, 2.0 * xy)) / 2
            if (texture > best) {
                best = texture
                point = (x + .5f) / size to (y + .5f) / size
            }
        }
        return point
    }

    private fun photos(context: Context): Map<String, Long> {
        if (Build.VERSION.SDK_INT < 29) return File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "AICamera")
            .listFiles().orEmpty().associate { it.name to it.length() }
        return rows(context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
    }

    private fun rows(resolver: ContentResolver, uri: android.net.Uri): Map<String, Long> {
        val files = mutableMapOf<String, Long>()
        val projection = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE)
        resolver.query(uri, projection, "relative_path = ? AND is_pending = 0", arrayOf("Pictures/AICamera/"), null)?.use {
            while (it.moveToNext()) files[it.getString(0)] = it.getLong(1)
        }
        return files
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }
    private fun control(activity: Activity, description: String) =
        descendants(activity.window.decorView).firstOrNull { it.isShown && it.contentDescription?.toString() == description }
    private fun click(activity: Activity, description: String): Boolean =
        control(activity, description)?.takeIf { it.isEnabled }?.performClick() == true
    private fun until(ms: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        do { if (condition()) return true; SystemClock.sleep(180) } while (SystemClock.uptimeMillis() < end)
        return false
    }
    private fun <T> ui(task: () -> T): T {
        val future = java.util.concurrent.FutureTask<T> { task() }
        instrumentation.runOnMainSync(future)
        return future.get()
    }
}
