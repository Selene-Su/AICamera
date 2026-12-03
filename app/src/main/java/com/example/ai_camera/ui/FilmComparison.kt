package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.widget.SeekBar
import com.example.ai_camera.camera.PhotoLook
import kotlin.math.max

/** The divider compares the same timestamp and crop; capture still uses the full-resolution camera. */
@android.annotation.SuppressLint("AppCompatCustomView")
class FilmComparison(context: Context) : SeekBar(context) {
    private var original: Bitmap? = null
    private var film: Bitmap? = null
    private val originalPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val filmPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val annotation = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12 * resources.displayMetrics.scaledDensity
        setShadowLayer(3f, 0f, 1f, Color.BLACK)
    }
    private val dest = RectF()
    var showOriginal: Boolean = false
        set(value) { field = value; invalidate() }

    init {
        max = 100
        progress = 56
        setPadding(0, 0, 0, 0)
        contentDescription = "拖动比较原图与胶卷"
        layoutDirection = LAYOUT_DIRECTION_LTR
        visibility = GONE
    }

    fun setFrames(original: Bitmap?, film: Bitmap?) {
        this.original = original
        this.film = film
        visibility = if (original != null && film != null) VISIBLE else GONE
        invalidate()
    }

    fun setLook(look: PhotoLook) {
        filmPaint.colorFilter = if (look.isOriginal) null else look.colorFilter()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val before = original ?: return
        val after = film ?: return
        val scale = max(width.toFloat() / before.width, height.toFloat() / before.height)
        val w = before.width * scale
        val h = before.height * scale
        dest.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        canvas.drawBitmap(before, null, dest, originalPaint)
        if (showOriginal) return
        val divider = width * progress / 100f
        val checkpoint = canvas.save()
        canvas.clipRect(divider, 0f, width.toFloat(), height.toFloat())
        canvas.drawBitmap(after, null, dest, filmPaint)
        canvas.restoreToCount(checkpoint)
        annotation.strokeWidth = resources.displayMetrics.density * 2
        canvas.drawLine(divider, 0f, divider, height.toFloat(), annotation)
        val margin = resources.displayMetrics.density * 9
        if (divider > margin + annotation.measureText("原图")) canvas.drawText("原图", margin, 2.5f * margin, annotation)
        val labelWidth = annotation.measureText("胶卷")
        if (divider < width - labelWidth - margin) canvas.drawText("胶卷", width - labelWidth - margin, 2.5f * margin, annotation)
    }
}
