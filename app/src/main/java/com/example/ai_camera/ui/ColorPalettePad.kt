package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import com.example.ai_camera.filter.FilterPresetId
import kotlin.math.roundToInt

/** Normalized palette coordinates: right adds chroma, up lifts the tone. */
internal class ColorPalettePad(context: Context, private val onChange: (Float, Float) -> Unit) : View(context) {
    private val density = resources.displayMetrics.density
    private val inset = 9f * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var chroma = .5f
    private var tone = .5f
    private var colorWash: Shader? = null
    private var swatch = 0xffdba97d.toInt()
    private var shade: Shader? = null
    private var dots = FloatArray(0)

    init {
        isFocusable = true
        isClickable = true
        contentDescription = "调色盘，向右增加彩度，向上提亮"
        ViewCompat.addAccessibilityAction(this, "增加彩度") { _, _ -> adjust(.05f, 0f) }
        ViewCompat.addAccessibilityAction(this, "降低彩度") { _, _ -> adjust(-.05f, 0f) }
        ViewCompat.addAccessibilityAction(this, "提亮") { _, _ -> adjust(0f, -.05f) }
        ViewCompat.addAccessibilityAction(this, "压暗") { _, _ -> adjust(0f, .05f) }
        updateDescription()
    }

    fun showPosition(x: Float, y: Float) {
        if (x == chroma && y == tone) return
        chroma = x
        tone = y
        updateDescription()
        invalidate()
    }

    private fun updateDescription() {
        ViewCompat.setStateDescription(this, "彩度 ${((chroma - .5f) * 200).roundToInt()}，明暗 ${((.5f - tone) * 200).roundToInt()}")
    }

    fun showLook(preset: FilterPresetId) {
        val next = when (preset) {
            FilterPresetId.CLEAR, FilterPresetId.VIVID_LANDSCAPE -> 0xffb5c8ba.toInt()
            FilterPresetId.SOFT_FILM -> 0xffccb198.toInt()
            FilterPresetId.SOFT_PORTRAIT -> 0xffd8b3a9.toInt()
            FilterPresetId.MONO, FilterPresetId.NATURAL -> 0xffc0c0bf.toInt()
            else -> 0xffdba97d.toInt()
        }
        if (swatch == next) return
        swatch = next
        updateWash(width)
        invalidate()
    }

    private fun updateWash(w: Int) {
        if (w > 2f * inset) colorWash = LinearGradient(inset, 0f, w - inset, 0f,
            0xffa99e90.toInt(), swatch, Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 2f * inset || h <= 2f * inset) return
        updateWash(w)
        shade = LinearGradient(0f, inset, 0f, h - inset, Color.TRANSPARENT, 0xdb0e1012.toInt(), Shader.TileMode.CLAMP)
        val spacing = 10f * density
        val columns = ((w - 2f * inset) / spacing).toInt()
        val rows = ((h - 2f * inset) / spacing).toInt()
        val left = (w - (columns - 1) * spacing) / 2f
        val top = (h - (rows - 1) * spacing) / 2f
        dots = FloatArray(columns * rows * 2)
        var i = 0
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                dots[i++] = left + column * spacing
                dots[i++] = top + row * spacing
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val right = width - inset
        val bottom = height - inset
        if (right <= inset || bottom <= inset) return
        val radius = 16f * density
        paint.color = Color.WHITE
        paint.shader = colorWash
        canvas.drawRoundRect(inset, inset, right, bottom, radius, radius, paint)
        paint.shader = shade
        canvas.drawRoundRect(inset, inset, right, bottom, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.color = 0x70fff4e1
        canvas.drawRoundRect(inset, inset, right, bottom, radius, radius, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xb5f9eeda.toInt()
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 2f * density
        canvas.drawPoints(dots, paint)
        val x = inset + chroma * (right - inset)
        val y = inset + tone * (bottom - inset)
        paint.color = 0x77302e27
        canvas.drawCircle(x, y + density, 9f * density, paint)
        paint.color = 0xfffffbf5.toInt()
        canvas.drawCircle(x, y, 8f * density, paint)
    }

    private fun select(x: Float, y: Float): Boolean {
        val nextX = x.coerceIn(0f, 1f)
        val nextY = y.coerceIn(0f, 1f)
        if (nextX == chroma && nextY == tone) return false
        showPosition(nextX, nextY)
        onChange(nextX, nextY)
        return true
    }

    private fun adjust(dx: Float, dy: Float) = select(chroma + dx, tone + dy)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> adjust(-.05f, 0f)
        KeyEvent.KEYCODE_DPAD_RIGHT -> adjust(.05f, 0f)
        KeyEvent.KEYCODE_DPAD_UP -> adjust(0f, -.05f)
        KeyEvent.KEYCODE_DPAD_DOWN -> adjust(0f, .05f)
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isPressed = true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (!isPressed) return false
            MotionEvent.ACTION_CANCEL -> { finishTouch(); return true }
            else -> return true
        }
        select((event.x - inset) / (width - 2f * inset).coerceAtLeast(1f),
            (event.y - inset) / (height - 2f * inset).coerceAtLeast(1f))
        if (event.actionMasked == MotionEvent.ACTION_UP) { finishTouch(); performClick() }
        return true
    }

    private fun finishTouch() {
        isPressed = false
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
