package com.example.ai_camera.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.PhotoHdr
import java.util.Locale
import kotlin.math.roundToInt

/** The prototype's quick grid sits over the bottom of the whole camera, including the shutter deck. */
internal class PhotoQuickPanel(
    context: Context,
    private val actions: CameraScreen.Actions,
    private val close: () -> Unit,
    private val openHdr: () -> Unit,
    private val toggleGrid: () -> Unit,
    private val setMotion: (Boolean) -> Unit,
) : FrameLayout(context) {
    private enum class Page(val title: String) {
        QUICK("快捷设置"), SIZE("照片像素"), RATIO("照片画幅"), TIMER("倒计时"), BURST("定时连拍"),
        SETTINGS("设置"), FORMAT("照片格式"), DEFAULT_RATIO("默认照片画幅"), TOOLS("当前模式工具"),
    }

    private val path = mutableListOf(Page.QUICK)
    private val controlColors = CameraControlColors(context)
    private val gold = controlColors.amber
    private val gray = controlColors.secondary
    private val prefs = context.getSharedPreferences("camera-viewfinder", Context.MODE_PRIVATE)
    private val scrim = View(context).apply {
        contentDescription = "收起快捷设置"
        isFocusable = true
        setOnClickListener { close() }
    }
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
    private val glass = PaletteGlassDrawable(context, floatingSheet = true)
    private val framePosition = IntArray(2)
    private val sheetPosition = IntArray(2)
    @Volatile var wantsFrame = false
        private set
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
    private var state = CameraState()
    private var ratio = "3:4"
    private var timer = 0
    private var burst = 0
    private var front = false
    private var motion = false
    private var grid = false
    private var toolsTab = 0
    private val inSettings get() = Page.SETTINGS in path

    init {
        visibility = GONE
        addView(scrim, LayoutParams(-1, -1))
        scroll.addView(content)
        addView(scroll, LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    val settingsOpen: Boolean get() = visibility == VISIBLE && path.last() == Page.SETTINGS

    fun open(settings: Boolean = false) {
        path.clear()
        path.add(Page.QUICK)
        if (settings) path.add(Page.SETTINGS)
        visibility = VISIBLE
        scroll.scrollTo(0, 0)
    }

    fun dismiss() {
        visibility = GONE
        wantsFrame = false
        glass.clearFrame()
        content.removeAllViews()
    }

    fun updateBackdrop(bitmap: Bitmap, frame: View) {
        if (!wantsFrame || scroll.width == 0 || frame.width == 0 || frame.height == 0) return
        frame.getLocationInWindow(framePosition)
        scroll.getLocationInWindow(sheetPosition)
        glass.updateFrame(bitmap, frame.width, frame.height,
            framePosition[0] - sheetPosition[0], framePosition[1] - sheetPosition[1])
    }

    fun clearBackdrop() = glass.clearFrame()
    fun setBackdropFilter(filter: ColorFilter?) { glass.colorFilter = filter }

    fun back(): Boolean {
        if (visibility != VISIBLE) return false
        if (path.size == 1) close() else {
            path.removeAt(path.lastIndex)
            render()
        }
        return true
    }

    fun update(hardware: CameraState, photoRatio: String, seconds: Int, shots: Int, isFront: Boolean,
               motionEnabled: Boolean, showGrid: Boolean) {
        state = hardware
        ratio = photoRatio
        timer = seconds
        burst = shots
        front = isFront
        motion = motionEnabled
        grid = showGrid
        render()
    }

    private fun show(page: Page) {
        path += page
        toolsTab = 0
        render()
        scroll.scrollTo(0, 0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (visibility == VISIBLE && (w != oldw || h != oldh)) post { if (visibility == VISIBLE) render() }
    }

    private fun render() {
        val page = path.last()
        val fullPage = page == Page.SETTINGS
        setBackgroundColor(if (inSettings) controlColors.surface else Color.TRANSPARENT)
        scrim.visibility = if (inSettings) GONE else VISIBLE
        val margin = if (inSettings) 0 else (width * .024f).toInt().coerceAtLeast(dp(6))
        val bottom = if (inSettings) 0 else (height * .0175f).toInt().coerceAtLeast(dp(6))
        val panelWidth = (width - margin * 2).coerceAtMost(dp(540))
        scroll.layoutParams = LayoutParams(if (inSettings || width == 0) -1 else panelWidth,
            if (fullPage) -1 else -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(margin, dp(if (fullPage) 0 else 24), margin, bottom)
        }
        content.removeAllViews()
        wantsFrame = !inSettings
        if (inSettings) glass.clearFrame()
        scroll.background = if (inSettings) null else glass
        scroll.clipToOutline = !inSettings
        val horizontal = if (page == Page.QUICK) (width * .032f).roundToInt() else dp(20)
        val topPad = if (page == Page.QUICK) minOf(width * .067f, height * .032f).roundToInt() else dp(8)
        val bottomPad = if (page == Page.QUICK) minOf(width * .06f, height * .032f).roundToInt() else dp(16)
        content.setPadding(horizontal, topPad, horizontal, bottomPad)
        scroll.contentDescription = page.title
        if (page != Page.QUICK) header(page)
        when (page) {
            Page.QUICK -> quickGrid()
            Page.SIZE -> options(state.photoSizes, state.photoSize, ::megapixels, actions.setPhotoSize)
            Page.RATIO -> {
                options(photoRatios, ratio, ::ratioLabel, actions.setPhotoRatio)
                note("改变画幅后，会重新确认当前构图。")
            }
            Page.DEFAULT_RATIO -> options(photoRatios, prefs.getString("defaultRatio", "3:4"), ::ratioLabel) {
                prefs.edit().putString("defaultRatio", it).apply()
            }
            Page.TIMER -> options(listOf(0, 3, 5, 10), timer, { if (it == 0) "关" else "${it}秒" }, actions.setTimerSeconds)
            Page.BURST -> {
                options(listOf(0, 3, 5), burst, { if (it == 0) "关" else "${it}张" }, actions.setBurstCount)
                note("每隔 2 秒拍摄一张，再次轻点快门可提前结束。")
            }
            Page.FORMAT -> options(PhotoFormat.entries, state.photoFormat, { it.name }, actions.setPhotoFormat)
            Page.SETTINGS -> settings()
            Page.TOOLS -> tools()
        }
    }

    private fun header(page: Page) {
        val row = row()
        val back = label("‹", 27).apply { contentDescription = "返回上一级"; interactive { back() } }
        row.addView(back, cell(42, 48))
        row.addView(label(page.title, 17).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }, weight(48))
        if (page != Page.SETTINGS) {
            row.addView(label("×", 25).apply { contentDescription = "收起面板"; interactive { close() } }, cell(44, 48))
        }
        content.addView(row)
    }

    private fun quickGrid() {
        val rows = List(3) { row().also { content.addView(it) } }
        var i = 0
        fun tile(name: String, value: String, icon: CameraIcon? = null, selected: Boolean = false,
                 available: Boolean = true, crossed: Boolean = false, mark: CharSequence = value, click: () -> Unit) {
            val tint = if (selected) gold else controlColors.ink
            val faceSize = minOf((width * .167f).roundToInt(), (height * .081f).roundToInt()).coerceIn(dp(42), dp(76))
            val face = FrameLayout(context).apply {
                background = shape(if (controlColors.dark) 0x652d3034 else 0x88ffffff.toInt(), 60)
                if (icon == null) addView(label(mark, if (name == "照片像素") 14 else 16, tint))
                else {
                    addView(ImageView(context).apply {
                        setImageDrawable(CameraIconDrawable(icon, tint, (faceSize * .43f).roundToInt()))
                        scaleType = ImageView.ScaleType.CENTER
                    })
                    if (crossed) addView(View(context).apply {
                        setBackgroundColor(tint)
                        rotation = 45f
                    }, LayoutParams((faceSize * .46f).toInt(), dp(2), Gravity.CENTER))
                }
            }
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                addView(face, LinearLayout.LayoutParams(faceSize, faceSize))
                addView(label(name, 13, tint), cell(-1, 25))
                contentDescription = "$name，" + if (available) value else "当前镜头不可用"
                interactive(click)
                isEnabled = available
                isSelected = selected
                if (!available) alpha = .46f
            }
            rows[i / 3].addView(tile, LinearLayout.LayoutParams(0, faceSize + dp(29), 1f))
            i++
        }
        val hdrText = when (state.hdrMode) {
            PhotoHdr.ON -> "HDR"
            PhotoHdr.AUTO -> SpannableString("HDRA").apply { setSpan(RelativeSizeSpan(.56f), 3, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            PhotoHdr.OFF -> SpannableString("HDR").apply { setSpan(StrikethroughSpan(), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        val hdrName = when (state.hdrMode) { PhotoHdr.ON -> "开启"; PhotoHdr.OFF -> "关闭"; PhotoHdr.AUTO -> "自动" }
        tile("HDR", hdrName, selected = state.hdrMode != PhotoHdr.OFF, available = state.hdrSupported, mark = hdrText, click = openHdr)
        tile("照片像素", state.photoSize?.let(::megapixels) ?: "自动", available = state.photoSizes.isNotEmpty()) { show(Page.SIZE) }
        tile("画幅", ratioLabel(ratio)) { show(Page.RATIO) }
        tile("倒计时", if (timer == 0) "关" else "${timer}s", if (timer == 0) CameraIcon.TIMER else null,
            selected = timer != 0, crossed = timer == 0) { show(Page.TIMER) }
        tile("定时连拍", if (burst == 0) "关" else "${burst}张", if (burst == 0) CameraIcon.BURST else null,
            selected = burst != 0, crossed = burst == 0) { show(Page.BURST) }
        tile("水印", onOff(state.watermarkEnabled), CameraIcon.WATERMARK, state.watermarkEnabled, crossed = !state.watermarkEnabled) {
            actions.setWatermark(!state.watermarkEnabled)
        }
        if (front) tile("前置镜像", onOff(state.mirrorSelfie), CameraIcon.MIRROR, state.mirrorSelfie) { actions.setMirrorSelfie(!state.mirrorSelfie) }
        else tile("超级微距", onOff(state.macroEnabled), CameraIcon.MACRO, state.macroEnabled,
            available = state.macroSupported, crossed = !state.macroEnabled) { actions.setMacro(!state.macroEnabled) }
        tile("设置", "打开", CameraIcon.SETTINGS) { show(Page.SETTINGS) }
        rows.last().addView(View(context), weight(1))
        val gap = minOf(width * .077f, height * .041f).roundToInt().coerceIn(dp(12), dp(38))
        for (j in 1..2) (rows[j].layoutParams as LinearLayout.LayoutParams).topMargin = gap
    }

    private fun tools() {
        val tabs = row()
        listOf("常用", "画面", "保存").forEachIndexed { i, tab ->
            tabs.addView(label(tab, 14, if (toolsTab == i) gold else gray).apply {
                interactive { toolsTab = i; render() }
            }, weight(44))
        }
        content.addView(tabs)
        when (toolsTab) {
            0 -> {
                item("画幅", ratioLabel(ratio)) { show(Page.RATIO) }
                item("倒计时", if (timer == 0) "关" else "${timer} 秒") { show(Page.TIMER) }
                item("定时连拍", if (burst == 0) "关" else "${burst} 张") { show(Page.BURST) }
                if (state.hdrSupported) item("HDR", when (state.hdrMode) { PhotoHdr.AUTO -> "自动"; PhotoHdr.OFF -> "关"; PhotoHdr.ON -> "开" }, openHdr)
                if (state.analysisAvailable) item("动态照片", onOff(motion)) { setMotion(!motion) }
                else note("当前镜头不支持同时采集动态画面。")
            }
            1 -> item("九宫格", onOff(grid), toggleGrid)
            2 -> {
                if (state.photoSizes.isNotEmpty()) item("分辨率", state.photoSize?.let(::megapixels) ?: "自动") { show(Page.SIZE) }
                item("照片格式", state.photoFormat.name) { show(Page.FORMAT) }
                item("水印", onOff(state.watermarkEnabled)) { actions.setWatermark(!state.watermarkEnabled) }
            }
        }
    }

    private fun settings() {
        item("外观", Appearance.mode(context).label + " ›") { actions.openAppearance() }
        item("当前模式工具", "拍照 ›") { show(Page.TOOLS) }
        item("默认照片画幅", ratioLabel(prefs.getString("defaultRatio", "3:4") ?: "3:4")) { show(Page.DEFAULT_RATIO) }
        item("九宫格", onOff(grid), toggleGrid)
        item("前置照片镜像", onOff(state.mirrorSelfie)) { actions.setMirrorSelfie(!state.mirrorSelfie) }
        item("照片水印", onOff(state.watermarkEnabled)) { actions.setWatermark(!state.watermarkEnabled) }
    }

    private fun <T> options(values: List<T>, active: T?, title: (T) -> String, choose: (T) -> Unit) {
        val returnToFinder = path.last() == Page.RATIO
        values.forEach { value ->
            val selected = value == active
            val entry = label(title(value), 15, if (selected) gold else controlColors.ink).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                interactive { choose(value); if (returnToFinder) close() else back() }
                isSelected = selected
            }
            val line = FrameLayout(context)
            line.addView(entry)
            if (selected) line.addView(label("✓", 18, gold), LayoutParams(dp(32), -1, Gravity.END))
            content.addView(line, cell(-1, 54))
            divider()
        }
    }

    private fun item(title: String, value: String, click: () -> Unit) {
        val line = row().apply { interactive(click); contentDescription = "$title，$value" }
        line.addView(label(title, 15).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }, weight(57))
        line.addView(label(value, 14, gray), cell(-2, 57))
        content.addView(line)
        divider()
    }

    private fun note(copy: String) {
        content.addView(label(copy, 12, gray).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, cell(-1, 42))
    }

    private fun divider() = content.addView(View(context).apply { setBackgroundColor(controlColors.line) }, cell(-1, 1))

    private fun View.interactive(click: () -> Unit) {
        foreground = RippleDrawable(ColorStateList.valueOf(controlColors.ripple), null, shape(Color.WHITE, 10))
        isFocusable = true
        setOnClickListener { click() }
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun onOff(on: Boolean) = if (on) "开启" else "关闭"
    private fun megapixels(size: Size) = String.format(Locale.US, "%.1fM", size.width.toLong() * size.height / 1e6)
    private fun label(copy: CharSequence, sp: Int, tint: Int = controlColors.ink) = TextView(context).apply {
        text = copy
        textSize = sp.toFloat()
        setTextColor(tint)
        gravity = Gravity.CENTER
        includeFontPadding = false
    }
    private fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun dp(n: Int) = if (n < 0) n else (n * resources.displayMetrics.density).roundToInt()
    private fun cell(w: Int, h: Int) = LinearLayout.LayoutParams(dp(w), dp(h))
    private fun weight(h: Int) = LinearLayout.LayoutParams(0, dp(h), 1f)
    private fun ratioLabel(value: String) = photoRatioLabel(value,
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
}
