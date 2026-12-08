package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/** Frosted camera material. A floating sheet samples only the preview underneath it. */
internal class PaletteGlassDrawable(context: Context, private val floatingSheet: Boolean = false) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val dark = Appearance.isDark(context)
    private val samplePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = if (dark) 0x55ffffff else 0x44000000
    }
    private val outline = Path()
    private val textureMatrix = Matrix()
    private val source = Rect()
    private val sampleBounds = Rect()
    private var sample: Bitmap? = null
    private var pixels = IntArray(0)
    private var scratch = IntArray(0)
    private var viewWidth = 0
    private var viewHeight = 0
    private val viewport = Rect()
    private var opacity = 255

    /** Copies pixels synchronously. CameraX and the thumbnail dispatcher retain ownership of [frame]. */
    fun updateFrame(frame: Bitmap, viewportWidth: Int, viewportHeight: Int, left: Int = 0, top: Int = 0) {
        if (viewportWidth <= 0 || viewportHeight <= 0 || frame.isRecycled) return
        val scale = 48f / maxOf(viewportWidth, viewportHeight)
        val w = (viewportWidth * scale).roundToInt().coerceAtLeast(1)
        val h = (viewportHeight * scale).roundToInt().coerceAtLeast(1)
        val grid = sample?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            sample = it
            sampleBounds.set(0, 0, w, h)
            pixels = IntArray(w * h)
            scratch = IntArray(w * h)
            samplePaint.shader = BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val fill = minOf(frame.width.toFloat() / viewportWidth, frame.height.toFloat() / viewportHeight)
        val cropW = (viewportWidth * fill).roundToInt().coerceIn(1, frame.width)
        val cropH = (viewportHeight * fill).roundToInt().coerceIn(1, frame.height)
        val x = (frame.width - cropW) / 2
        val y = (frame.height - cropH) / 2
        source.set(x, y, x + cropW, y + cropH)
        Canvas(grid).drawBitmap(frame, source, sampleBounds, downsamplePaint)
        grid.getPixels(pixels, 0, w, 0, 0, w, h)
        // A separable blur on at most 48 x 48 pixels keeps edges soft on API 24+.
        for (row in 0 until h) for (col in 0 until w) {
            val i = row * w + col
            scratch[i] = blend(pixels[row * w + (col - 1).coerceAtLeast(0)], pixels[i], pixels[row * w + (col + 1).coerceAtMost(w - 1)])
        }
        for (row in 0 until h) for (col in 0 until w) {
            val i = row * w + col
            pixels[i] = blend(scratch[(row - 1).coerceAtLeast(0) * w + col], scratch[i], scratch[(row + 1).coerceAtMost(h - 1) * w + col])
        }
        grid.setPixels(pixels, 0, w, 0, 0, w, h)
        viewWidth = viewportWidth
        viewHeight = viewportHeight
        viewport.set(left, top, left + viewportWidth, top + viewportHeight)
        alignSample()
        invalidateSelf()
    }

    fun clearFrame() {
        if (sample == null) return
        samplePaint.shader = null
        sample = null
        pixels = IntArray(0)
        scratch = IntArray(0)
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        val area = RectF(bounds)
        val radius = minOf(32f * density, area.width() / 2f, area.height() / 2f)
        outline.reset()
        if (floatingSheet) outline.addRoundRect(area, radius, radius, Path.Direction.CW)
        else outline.addRoundRect(area, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
        val stops = when {
            floatingSheet && dark -> intArrayOf(0xa4212528.toInt(), 0xb31c1f22.toInt())
            floatingSheet -> intArrayOf(0xb8ffffff.toInt(), 0xaef2f3f3.toInt())
            dark -> intArrayOf(0xb3262626.toInt(), 0xbd191919.toInt(), 0xc61a1a1a.toInt())
            else -> intArrayOf(0xc4ffffff.toInt(), 0xd0fbfbfb.toInt(), 0xd6f4f4f4.toInt())
        }
        tintPaint.shader = LinearGradient(area.left, area.top, area.right, area.bottom, stops, null, Shader.TileMode.CLAMP)
        alignSample()
    }

    private fun alignSample() {
        val grid = sample ?: return
        if (bounds.isEmpty) return
        // Extend the preview's lower colours into the controls, including any letterboxed margin.
        textureMatrix.setScale(viewWidth.toFloat() / grid.width, viewHeight.toFloat() / grid.height)
        if (floatingSheet) textureMatrix.postTranslate(viewport.left.toFloat(), viewport.top.toFloat())
        else textureMatrix.postTranslate(bounds.exactCenterX() - viewWidth / 2f, bounds.bottom - viewHeight.toFloat())
        samplePaint.shader?.setLocalMatrix(textureMatrix)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        samplePaint.color = if (sample != null) Color.WHITE else if (dark) 0xff353438.toInt() else 0xffefefef.toInt()
        samplePaint.alpha = opacity
        if (floatingSheet) {
            if (sample != null) {
                val save = canvas.save()
                canvas.clipRect(viewport)
                canvas.drawPath(outline, samplePaint)
                canvas.restoreToCount(save)
            }
        } else canvas.drawPath(outline, samplePaint)
        canvas.drawPath(outline, tintPaint)
        canvas.drawPath(outline, edgePaint)
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha.coerceIn(0, 255)
        tintPaint.alpha = opacity
        edgePaint.alpha = opacity / 3
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        samplePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun getOutline(outline: Outline) {
        if (floatingSheet) outline.setRoundRect(bounds, 32f * density) else super.getOutline(outline)
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        val downsamplePaint = Paint(Paint.FILTER_BITMAP_FLAG)

        fun blend(left: Int, center: Int, right: Int): Int = Color.rgb(
            (Color.red(left) + 2 * Color.red(center) + Color.red(right)) / 4,
            (Color.green(left) + 2 * Color.green(center) + Color.green(right)) / 4,
            (Color.blue(left) + 2 * Color.blue(center) + Color.blue(right)) / 4,
        )
    }
}
