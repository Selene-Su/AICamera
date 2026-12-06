package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** The selected camera mode stays on the shutter axis. Either tap its neighbors or swipe the strip. */
internal class CameraModeStrip(context: Context, private val choose: (String) -> Unit) : FrameLayout(context) {
    companion object { val modes = listOf("专业", "录像", "拍照", "人像", "文档") }
    private val controlColors = CameraControlColors(context)
    private val buttons = modes.map { name ->
        TextView(context).apply {
            text = name
            textSize = 14f
            includeFontPadding = false
            gravity = Gravity.CENTER
            contentDescription = name + "模式"
            isFocusable = true
            setOnClickListener { choose(name) }
            this@CameraModeStrip.addView(this, LayoutParams(1, -1))
        }
    }
    private var selected = modes.indexOf("拍照")
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density

    private val marker = Path()
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val label = buttons[selected]
        val x = label.x + (label.width + label.paint.measureText(label.text.toString())) / 2f + density * 3
        val y = label.y + label.height / 2f
        marker.reset()
        marker.moveTo(x, y - density)
        marker.lineTo(x + density * 7f, y - density)
        marker.lineTo(x + density * 3.5f, y + density * 3f)
        marker.close()
        markerPaint.color = label.currentTextColor
        canvas.drawPath(marker, markerPaint)
    }

    fun select(mode: String, assist: Boolean) {
        selected = modes.indexOf(mode)
        buttons.forEachIndexed { index, button ->
            val current = selected == index
            button.isSelected = current
            button.setTextColor(if (!current) controlColors.ink else if (assist) controlColors.assist else controlColors.amber)
            button.setTypeface(Typeface.DEFAULT, if (current) Typeface.BOLD else Typeface.NORMAL)
        }
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val slot = (width * .152f).coerceIn(51 * density, 68 * density).roundToInt()
        buttons.forEachIndexed { index, button ->
            val x = (width - slot) / 2 + (index - selected) * slot
            button.measure(MeasureSpec.makeMeasureSpec(slot, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            button.layout(x, 0, x + slot, height)
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; dragging = false }
            MotionEvent.ACTION_MOVE -> if (abs(event.x - downX) > slop && abs(event.x - downX) > abs(event.y - downY)) {
                dragging = true
                return true
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && dragging) {
            val delta = event.x - downX
            if (abs(delta) > slop * 2) {
                val next = (selected + if (delta < 0) 1 else -1).coerceIn(modes.indices)
                if (next != selected) choose(modes[next])
            }
            dragging = false
        }
        return true
    }
}
