package com.example.ai_camera.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.example.ai_camera.guidance.GuideVisualPhase
import kotlin.math.roundToInt

/** Session controls occupy the bottom of the screen, including the shutter area. */
internal class GuidanceSessionSheet(
    context: Context,
    private val dismiss: () -> Unit,
    private val pause: () -> Unit,
    private val pose: () -> Unit,
    private val analyze: () -> Unit,
    private val basic: () -> Unit,
    private val end: () -> Unit,
) : FrameLayout(context) {
    private val controlColors = CameraControlColors(context)
    private val surface = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(8), 0, dp(14))
        background = GradientDrawable().apply {
            setColor(controlColors.surface)
            val radius = dp(20).toFloat()
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
    }
    private val title = text("本次辅助", 17, bold = true).apply { gravity = Gravity.CENTER_VERTICAL }
    private val back = action("‹", "返回上一级") { popHelp() }
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), 0, dp(24), dp(6))
    }
    private data class State(val phase: GuideVisualPhase?, val target: String, val paused: Boolean,
                             val poseEnabled: Boolean, val poseAvailable: Boolean, val filterReason: String)
    private var state = State(null, "待点选", false, false, false, "")
    private var help = false

    init {
        visibility = GONE
        setBackgroundColor(0x77000000)
        setOnClickListener { dismiss() }
        addView(surface, LayoutParams(-1, -2, Gravity.BOTTOM))
        surface.addView(View(context).apply { background = shape(controlColors.secondary, 2) }, LinearLayout.LayoutParams(dp(30), dp(3)))
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(12), 0)
        }
        header.addView(back, LinearLayout.LayoutParams(dp(44), -1))
        header.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(action("×", "关闭面板") { dismiss() }.apply { textSize = 26f }, LinearLayout.LayoutParams(dp(44), -1))
        surface.addView(header, LinearLayout.LayoutParams(-1, dp(57)))
        surface.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(body)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val max = MeasureSpec.getSize(heightMeasureSpec)
        surface.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((max * .88f).toInt(), MeasureSpec.AT_MOST))
        surface.layoutParams.height = surface.measuredHeight
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun show() {
        help = false
        visibility = VISIBLE
        render()
        announceForAccessibility(title.text)
    }

    fun popHelp(): Boolean {
        if (!help) return false
        help = false
        render()
        return true
    }

    fun update(phase: GuideVisualPhase?, target: String, paused: Boolean, poseEnabled: Boolean, poseAvailable: Boolean, filterReason: String) {
        val next = State(phase, target, paused, poseEnabled, poseAvailable, filterReason)
        if (next == state) return
        state = next
        if (visibility == VISIBLE && !help) render()
    }

    private fun render() {
        body.removeAllViews()
        back.visibility = if (help) VISIBLE else GONE
        title.text = if (help) "读懂构图指引" else "本次辅助"
        if (help) {
            row("点选拍摄主体", "开启 AI 后，点画面中的人物或物体。再点其他主体即可更换。")
            row("白点与彩环", "移动手机，让彩环靠近中央白点。虚线越短，离建议位置越近。")
            row("彩色取景框", "到达建议位置后，圆环展开成取景框。点建议倍率可以调整实际取景。")
            row("AI 滤镜推荐", "对齐后在倍率栏轻点滤镜卡预览效果，也可以选原图。")
            row("由你决定何时拍摄", "辅助会检查水平、位置与倍率，取景过程中随时可以按快门。")
            bodyButton("知道了", true) { popHelp() }
        } else {
            val status = when {
                state.paused -> "辅助已暂停"
                state.phase == GuideVisualPhase.ALIGNED -> "构图已到位"
                else -> "构图指导"
            }
            val pauseControl = action(if (state.paused) "继续" else "暂停") {
                if (state.paused) dismiss()
                pause()
            }.apply { background = shape(Color.TRANSPARENT, 18, controlColors.line); setPadding(dp(16), 0, dp(16), 0) }
            row(status, "始终由你决定何时拍摄", pauseControl)
            row("拍摄主体", "在取景画面中轻点即可选择或更换", text(state.target, 12, muted = true))
            if (state.phase == GuideVisualPhase.ALIGNED && state.filterReason.isNotBlank()) row("滤镜建议", state.filterReason)
            val toggle = Switch(context).apply {
                contentDescription = "姿势提示"
                isChecked = state.poseEnabled
                isEnabled = state.poseAvailable
                thumbTintList = ColorStateList.valueOf(controlColors.ink)
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(controlColors.assist, controlColors.line))
                setOnCheckedChangeListener { _, _ -> pose() }
            }
            row("姿势提示", if (state.poseAvailable) "与构图一起使用，一次只提示一个动作" else "当前主体不适用人体姿势提示", toggle)
            bodyButton("重新分析", true) { dismiss(); analyze() }
            if (state.phase == GuideVisualPhase.LOST || state.phase == GuideVisualPhase.RECOVERING) {
                bodyButton("使用基础构图", true) { dismiss(); basic() }
            }
            bodyButton("读懂构图指引", false) { help = true; render(); scroll.scrollTo(0, 0) }
            bodyButton("结束本次辅助", false) { dismiss(); end() }
        }
    }

    private fun row(label: String, detail: String, control: View? = null) {
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(66)
            setPadding(0, dp(10), 0, dp(10))
        }
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(label, 14))
            addView(text(detail, 11, muted = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        if (control != null) line.addView(control, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        body.addView(line)
        body.addView(View(context).apply { setBackgroundColor(controlColors.line) }, LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun bodyButton(label: String, outline: Boolean, block: () -> Unit) {
        val control = action(label, click = block)
        if (outline) control.background = shape(Color.TRANSPARENT, 7, controlColors.line)
        body.addView(control, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(if (outline) 12 else 4) })
    }

    private fun text(value: String, sp: Int, muted: Boolean = false, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(if (muted) controlColors.secondary else controlColors.ink)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    }
    private fun action(label: String, description: String = label, click: () -> Unit) = text(label, 13).apply {
        contentDescription = description
        minimumHeight = dp(42)
        gravity = Gravity.CENTER
        isFocusable = true
        setOnClickListener { click() }
    }
    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
