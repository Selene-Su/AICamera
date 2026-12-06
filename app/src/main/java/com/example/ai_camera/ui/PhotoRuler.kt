package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.SeekBar
import com.example.ai_camera.camera.formatZoom
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/** A camera tape moves under a fixed index. The native range remains accessible to TalkBack and keyboards. */
@android.annotation.SuppressLint("AppCompatCustomView")
class PhotoRuler(context: Context, private val curved: Boolean = false) : SeekBar(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
    }
    private val controlColors = CameraControlColors(context)
    private val arcFill = Path()
    private var listener: OnSeekBarChangeListener? = null
    private var firstX = 0f
    private var firstY = 0f
    private var initial = 0
    private var moved = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    var stepsPerMark = 5f
    var zeroProgress = 0
    var exposureStep = 0f
    var minZoom = 1f
    var maxZoom = 1f
    var onDismiss: (() -> Unit)? = null

    init {
        setPadding(0, 0, 0, 0)
        background = null
        splitTrack = false
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    override fun setOnSeekBarChangeListener(value: OnSeekBarChangeListener?) {
        listener = value
        super.setOnSeekBarChangeListener(value)
    }

    fun choose(value: Int) {
        val next = value.coerceIn(0, max)
        if (next == progress) return
        progress = next
        listener?.onProgressChanged(this, next, true)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstX = event.x
                firstY = event.y
                initial = progress
                moved = false
                isPressed = true
                parent.requestDisallowInterceptTouchEvent(true)
                listener?.onStartTrackingTouch(this)
            }
            MotionEvent.ACTION_MOVE -> {
                if (curved && event.y - firstY > 22 * density && event.y - firstY > abs(event.x - firstX) * 1.15f) {
                    endGesture()
                    onDismiss?.invoke()
                } else if (abs(event.x - firstX) > slop / 2 || moved) {
                    moved = true
                    choose(if (curved) zoomValue(event.x) else (initial + (firstX - event.x) * 33f * stepsPerMark / width).roundToInt())
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    if (!curved) choose((initial + (event.x - width / 2f) * 33f * stepsPerMark / width).roundToInt())
                    performClick()
                }
                endGesture()
            }
            MotionEvent.ACTION_CANCEL -> endGesture()
        }
        return true
    }

    private fun endGesture() {
        if (!isPressed) return
        isPressed = false
        listener?.onStopTrackingTouch(this)
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private fun radius(): Float {
        val rise = (height - 4f * density).coerceAtLeast(1f)
        return (width * width / 4f + rise * rise) / (2 * rise)
    }

    private fun ratioAt(value: Int) = minZoom + (maxZoom - minZoom) * value / max.coerceAtLeast(1)
    private fun zoomValue(x: Float): Int {
        if (maxZoom <= minZoom) return initial
        fun angle(position: Float) = asin(((position - width / 2) / radius()).coerceIn(-.96f, .96f))
        val ratio = ratioAt(initial) * exp((angle(firstX) - angle(x)) / .473f)
        return ((ratio.coerceIn(minZoom, maxZoom) - minZoom) * max / (maxZoom - minZoom)).roundToInt()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (curved) drawWheel(canvas) else drawTape(canvas)
    }

    private fun drawTape(canvas: Canvas) {
        val center = width / 2f
        val pitch = width / 33f
        val edge = height - 5 * density
        val first = kotlin.math.ceil(-zeroProgress / stepsPerMark).toInt()
        val last = kotlin.math.floor((max - zeroProgress) / stepsPerMark).toInt()
        for (mark in first..last) {
            val value = zeroProgress + mark * stepsPerMark
            val x = center + (value - progress) / stepsPerMark * pitch
            if (x !in 0f..width.toFloat()) continue
            val major = mark % (if (exposureStep > 0f) 6 else 4) == 0
            paint.color = if (major) controlColors.ink else controlColors.secondary
            paint.strokeWidth = 1.4f * density
            canvas.drawLine(x, edge - 10 * density, x, edge, paint)
            if (major && exposureStep > 0f && abs(x - center) > 26 * density) {
                val ev = ((value - zeroProgress) * exposureStep).roundToInt()
                paint.textSize = 10 * density
                canvas.drawText(if (ev > 0) "+$ev" else ev.toString(), x, 13 * density, paint)
            }
        }
        paint.color = controlColors.amber
        paint.strokeWidth = 2 * density
        canvas.drawLine(center, edge - 20 * density, center, edge, paint)
    }

    private fun drawWheel(canvas: Canvas) {
        val r = radius()
        val cx = width / 2f
        val cy = r + 2 * density
        arcFill.reset()
        arcFill.addCircle(cx, cy, r, Path.Direction.CW)
        paint.color = if (controlColors.dark) Color.argb(215, 30, 30, 30) else Color.argb(230, 250, 250, 250)
        canvas.drawPath(arcFill, paint)
        val majorStops = listOf(minZoom, 1f, 2f, 5f, 10f, 30f, 50f, maxZoom).distinct()
        fun drawMark(value: Float, major: Boolean) {
            if (value !in minZoom..maxZoom || value <= 0f) return
            val angle = .473f * ln(value / ratioAt(progress))
            if (abs(angle) > 1.5f) return
            val sx = sin(angle)
            val sy = cos(angle)
            val tickRadius = r - 5 * density
            val inner = tickRadius - (if (major) 15 else 8) * density
            val x = cx + tickRadius * sx
            if (x !in 0f..width.toFloat()) return
            paint.color = if (major) controlColors.ink else controlColors.secondary
            paint.strokeWidth = if (major) 1.5f * density else density
            canvas.drawLine(x, cy - tickRadius * sy, cx + inner * sx, cy - inner * sy, paint)
            if (major && abs(x - cx) > 22 * density) {
                val labelR = inner - 12 * density
                val label = formatZoom(value).removeSuffix("×")
                paint.textSize = 12 * density
                canvas.drawText(label, cx + labelR * sx, cy - labelR * sy, paint)
            }
        }
        var tick = minZoom.coerceAtLeast(.1f)
        while (tick <= maxZoom) {
            drawMark(tick, false)
            tick += when { tick < 2f -> .05f; tick < 5f -> .1f; tick < 10f -> .25f; tick < 30f -> .5f; else -> 2f }
        }
        majorStops.forEach { drawMark(it, true) }
        paint.color = controlColors.amber
        paint.strokeWidth = 2 * density
        canvas.drawLine(cx, 5 * density, cx, 25 * density, paint)
    }
}
