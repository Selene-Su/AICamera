package com.example.ai_camera.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import androidx.core.graphics.PathParser
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class CameraIcon {
    AI, EXPOSURE, FILTER, MORE, RESET, SWITCH_CAMERA, GALLERY, CLOSE, CHEVRON_DOWN, LOW_LIGHT, FLASH, FLASH_OFF, FLASH_AUTO, FLASH_TORCH, MOTION, MOTION_OFF, TIMER, PORTRAIT,
    BURST, WATERMARK, MACRO, SETTINGS, MIRROR, PHONE, CLOUD, SCAN, CHECK, RESET_PALETTE,
}

/** Resolution-independent, optically aligned camera controls drawn on a 24-unit grid. */
class CameraIconDrawable(
    private val icon: CameraIcon,
    private val tint: Int = Color.WHITE,
    private val sizePx: Int = 24,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.75f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private var drawableAlpha = 255

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val checkpoint = canvas.save()
        val size = min(bounds.width(), bounds.height()).toFloat()
        canvas.translate(bounds.exactCenterX() - size / 2f, bounds.exactCenterY() - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        paint.color = tint
        paint.alpha = Color.alpha(tint) * drawableAlpha / 255
        paint.style = Paint.Style.STROKE
        when (icon) {
            CameraIcon.PHONE -> {
                canvas.drawRoundRect(6f, 2.2f, 18f, 21.8f, 2.3f, 2.3f, paint)
                canvas.drawLine(10f, 18.6f, 14f, 18.6f, paint)
            }
            CameraIcon.CLOUD -> canvas.drawPath(cloudPath, paint)
            CameraIcon.SCAN -> canvas.drawPath(scanPath, paint)
            CameraIcon.CHECK -> canvas.drawPath(checkPath, paint)
            CameraIcon.AI -> {
                sparkle(canvas, 10f, 13.5f, 7f)
                sparkle(canvas, 18.3f, 5.7f, 3.3f)
            }
            CameraIcon.EXPOSURE -> {
                canvas.drawCircle(12f, 12f, 8.7f, paint)
                canvas.drawLine(9.8f, 9.4f, 14.2f, 9.4f, paint)
                canvas.drawLine(12f, 7.2f, 12f, 11.6f, paint)
                canvas.drawLine(9.8f, 15.8f, 14.2f, 15.8f, paint)
            }
            CameraIcon.FLASH, CameraIcon.FLASH_AUTO, CameraIcon.FLASH_OFF, CameraIcon.FLASH_TORCH -> {
                val bolt = canvas.save()
                if (icon == CameraIcon.FLASH_AUTO || icon == CameraIcon.FLASH_TORCH) {
                    canvas.translate(-2.5f, .5f)
                    canvas.scale(.94f, .94f)
                }
                paint.style = Paint.Style.FILL
                canvas.drawPath(boltPath, paint)
                canvas.restoreToCount(bolt)
                paint.style = Paint.Style.STROKE
                when (icon) {
                    CameraIcon.FLASH_OFF -> slash(canvas)
                    CameraIcon.FLASH_AUTO -> canvas.drawPath(autoPath, paint)
                    CameraIcon.FLASH_TORCH -> {
                        paint.style = Paint.Style.FILL
                        canvas.drawCircle(18.9f, 17.5f, 1.7f, paint)
                        for (i in 0 until 8) {
                            val angle = i * Math.PI / 4.0
                            canvas.drawCircle(18.9f + 3.65f * cos(angle).toFloat(), 17.5f + 3.65f * sin(angle).toFloat(), .65f, paint)
                        }
                    }
                    else -> Unit
                }
            }
            CameraIcon.MOTION, CameraIcon.MOTION_OFF -> {
                canvas.drawPath(motionPath, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(18.5f, 4.8f, 2.25f, paint)
                if (icon == CameraIcon.MOTION_OFF) slash(canvas)
            }
            CameraIcon.BURST -> canvas.drawPath(burstPath, paint)
            CameraIcon.WATERMARK -> {
                canvas.drawRoundRect(5f, 3f, 19f, 21f, 1.6f, 1.6f, paint)
                canvas.drawLine(8f, 17f, 15f, 17f, paint)
            }
            CameraIcon.MACRO -> canvas.drawPath(macroPath, paint)
            CameraIcon.SETTINGS -> {
                canvas.drawPath(settingsPath, paint)
                canvas.drawCircle(12f, 12f, 3f, paint)
            }
            CameraIcon.MIRROR -> canvas.drawPath(mirrorPath, paint)
            CameraIcon.TIMER -> {
                canvas.drawCircle(12f, 13.4f, 7.8f, paint)
                canvas.drawLine(9.5f, 2.3f, 14.5f, 2.3f, paint)
                canvas.drawLine(12f, 5.4f, 12f, 2.3f, paint)
                canvas.drawLine(12f, 13.4f, 15.1f, 9.5f, paint)
            }
            CameraIcon.PORTRAIT -> {
                path.reset()
                path.moveTo(4f, 20f)
                path.lineTo(4f, 11f)
                path.cubicTo(4f, .3f, 20f, .3f, 20f, 11f)
                path.lineTo(20f, 20f)
                path.moveTo(7f, 12.4f)
                path.lineTo(17f, 12.4f)
                path.lineTo(17f, 14.4f)
                path.cubicTo(17f, 21.1f, 7f, 21.1f, 7f, 14.4f)
                path.close()
                canvas.drawPath(path, paint)
            }
            CameraIcon.FILTER -> {
                canvas.drawCircle(12f, 7.8f, 4.7f, paint)
                canvas.drawCircle(7.8f, 15.1f, 4.7f, paint)
                canvas.drawCircle(16.2f, 15.1f, 4.7f, paint)
            }
            CameraIcon.MORE -> {
                paint.style = Paint.Style.FILL
                listOf(5f, 12f, 19f).forEach { x -> canvas.drawCircle(x, 12f, 1.5f, paint) }
            }
            CameraIcon.RESET_PALETTE -> drawArcArrow(canvas, 12f, 12f, 7.5f, 255f, 296f)
            CameraIcon.RESET -> {
                path.reset()
                path.moveTo(8f, 3.8f); path.lineTo(4f, 3.8f); path.lineTo(4f, 8f)
                path.moveTo(16f, 3.8f); path.lineTo(20f, 3.8f); path.lineTo(20f, 8f)
                path.moveTo(4f, 16f); path.lineTo(4f, 20.2f); path.lineTo(8f, 20.2f)
                path.moveTo(20f, 16f); path.lineTo(20f, 20.2f); path.lineTo(16f, 20.2f)
                canvas.drawPath(path, paint)
                canvas.drawCircle(12f, 12f, 3.2f, paint)
            }
            CameraIcon.SWITCH_CAMERA -> {
                drawArcArrow(canvas, 12f, 12f, 8f, 65f, 176f)
                drawArcArrow(canvas, 12f, 12f, 8f, 245f, 176f)
            }
            CameraIcon.GALLERY -> {
                canvas.drawRoundRect(3.5f, 4.5f, 20.5f, 19.5f, 3f, 3f, paint)
                canvas.drawCircle(8.2f, 9.1f, 1.2f, paint)
                path.reset()
                path.moveTo(4f, 16.5f)
                path.lineTo(9.2f, 11.6f)
                path.lineTo(12.7f, 15f)
                path.lineTo(15.2f, 12.7f)
                path.lineTo(20f, 17.3f)
                canvas.drawPath(path, paint)
            }
            CameraIcon.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, paint)
                canvas.drawLine(18f, 6f, 6f, 18f, paint)
            }
            CameraIcon.CHEVRON_DOWN -> {
                path.reset()
                path.moveTo(5f, 9f); path.lineTo(12f, 15f); path.lineTo(19f, 9f)
                canvas.drawPath(path, paint)
            }
            CameraIcon.LOW_LIGHT -> {
                path.reset()
                path.moveTo(14.5f, 3.5f)
                path.cubicTo(8f, 2f, 3f, 6.4f, 3.7f, 12.6f)
                path.cubicTo(4.3f, 18.6f, 10.6f, 22f, 16f, 19.4f)
                path.cubicTo(18.6f, 18.1f, 20.1f, 15.9f, 20.5f, 13.5f)
                path.cubicTo(16.5f, 15.4f, 12.5f, 12.9f, 12.1f, 9.2f)
                path.cubicTo(11.9f, 6.9f, 12.8f, 5f, 14.5f, 3.5f)
                path.close()
                canvas.drawPath(path, paint)
            }
        }
        canvas.restoreToCount(checkpoint)
    }

    private fun slash(canvas: Canvas) {
        paint.style = Paint.Style.STROKE
        paint.color = if (Color.luminance(tint) > .35f) Color.BLACK else Color.WHITE
        paint.alpha = drawableAlpha
        paint.strokeWidth = 4.4f
        canvas.drawLine(3f, 3f, 21f, 21f, paint)
        paint.color = tint
        paint.alpha = drawableAlpha
        paint.strokeWidth = 1.75f
        canvas.drawLine(3f, 3f, 21f, 21f, paint)
    }

    private companion object {
        val cloudPath = PathParser.createPathFromPathData("M6.8,18.3 A4.6,4.6 0 0 1 5.9,9.2 A6.3,6.3 0 0 1 18,9.4 A4.5,4.5 0 0 1 17.6,18.3 Z")
        val scanPath = PathParser.createPathFromPathData("M4,8 V4 H8 M16,4 H20 V8 M20,16 V20 H16 M8,20 H4 V16 M5,12 H19")
        val checkPath = PathParser.createPathFromPathData("M4.5,12.4 9.6,17.1 19.5,6.8")
        val boltPath = PathParser.createPathFromPathData("m15.4,.9 -11,13.3 h7.3 l-2.3,8.8 11,-13.2 h-7.2 z")
        val autoPath = PathParser.createPathFromPathData("m15.6,21.3 3.1,-8 3.1,8 m-5.2,-2.6 h4.2")
        val motionPath = PathParser.createPathFromPathData("m4,9 4,-4 5,.5 3,5 4.5,.4 M13.5,6 9,12 l4.2,3.7 -3,5 M9,12 l-3.3,4.1 -4,3.4")
        val burstPath = PathParser.createPathFromPathData("M3.5,4 H15 V15 H3.5 Z M7,18 H18 V7 M10,21 H21 V10")
        val macroPath = PathParser.createPathFromPathData("M12,21 C6.8,21 3.4,16.4 4,9.4 C7.2,9.6 10.4,11.3 12,14.1 C13.6,11.3 16.8,9.6 20,9.4 C20.6,16.4 17.2,21 12,21 Z M8,8.5 Q9.6,5.3 12,3.8 Q14.4,5.3 16,8.5 M12,14.1 V21")
        val settingsPath = PathParser.createPathFromPathData("M12,2.7 20,7.2 V16.8 L12,21.3 4,16.8 V7.2 Z")
        val mirrorPath = PathParser.createPathFromPathData("M3,8 H20 M6,5 L3,8 6,11 M21,16 H4 M18,13 L21,16 18,19")
    }

    private fun sparkle(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val neck = radius * .27f
        path.reset()
        path.moveTo(cx, cy - radius)
        path.cubicTo(cx + neck, cy - neck, cx + neck, cy - neck, cx + radius, cy)
        path.cubicTo(cx + neck, cy + neck, cx + neck, cy + neck, cx, cy + radius)
        path.cubicTo(cx - neck, cy + neck, cx - neck, cy + neck, cx - radius, cy)
        path.cubicTo(cx - neck, cy - neck, cx - neck, cy - neck, cx, cy - radius)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun drawArcArrow(canvas: Canvas, cx: Float, cy: Float, radius: Float, start: Float, sweep: Float) {
        canvas.drawArc(RectF(cx - radius, cy - radius, cx + radius, cy + radius), start, sweep, false, paint)
        val end = Math.toRadians((start + sweep).toDouble())
        val endX = cx + cos(end).toFloat() * radius
        val endY = cy + sin(end).toFloat() * radius
        val tangentX = -sin(end).toFloat()
        val tangentY = cos(end).toFloat()
        val radialX = cos(end).toFloat()
        val radialY = sin(end).toFloat()
        path.reset()
        path.moveTo(endX - tangentX * 2.2f + radialX * 1.4f, endY - tangentY * 2.2f + radialY * 1.4f)
        path.lineTo(endX, endY)
        path.lineTo(endX - tangentX * 2.2f - radialX * 1.4f, endY - tangentY * 2.2f - radialY * 1.4f)
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx
}

/** A camera shutter with a clean separation between the outer ring and white disc. */
internal object CameraSpectrum {
    val ice = Color.rgb(194, 242, 244)
    val blue = Color.rgb(173, 204, 250)
    val pink = Color.rgb(236, 200, 229)
    val coral = Color.rgb(250, 194, 178)
    val ring = intArrayOf(ice, blue, pink, coral, Color.rgb(255, 248, 241), ice)
    val edge = Color.argb(133, 213, 232, 243)
    val glass = Color.argb(183, 14, 19, 26)
}

class ShutterDrawable(private val dark: Boolean = true) : Drawable() {
    var assisted = false
        set(value) { if (field != value) { field = value; invalidateSelf() } }
    var video = false
        set(value) { if (field != value) { field = value; invalidateSelf() } }
    var stoppable = false
        set(value) {
            if (field != value) { field = value; invalidateSelf() }
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var drawableAlpha = 255
    private val ring = if (dark) CameraSpectrum.ring else intArrayOf(0xff286976.toInt(),
        0xff395b94.toInt(), 0xff8a477a.toInt(), 0xff955144.toInt(), 0xff555557.toInt(), 0xff286976.toInt())

    override fun draw(canvas: Canvas) {
        val radius = min(bounds.width(), bounds.height()) / 2f
        if (radius <= 0f) return
        paint.color = Color.WHITE
        paint.alpha = drawableAlpha
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = radius * .094f
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val spectral = assisted && !stoppable && !video
        // A fine counter-coloured rim keeps the button readable where it overlaps the live frame.
        val ringWidth = paint.strokeWidth
        val ringRadius = radius - ringWidth / 2f
        paint.color = if (dark) Color.BLACK else Color.WHITE
        paint.alpha = drawableAlpha * 3 / 4
        canvas.drawCircle(cx, cy, ringRadius, paint)
        paint.strokeWidth = ringWidth * .68f
        paint.color = if (dark) Color.WHITE else Color.rgb(35, 35, 35)
        paint.alpha = drawableAlpha
        if (spectral) paint.shader = SweepGradient(cx, cy, ring, null)
        canvas.drawCircle(cx, cy, ringRadius, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = if (dark) Color.WHITE else Color.rgb(45, 45, 45)
        paint.alpha = drawableAlpha
        if (stoppable) {
            val half = radius * .40f
            canvas.drawRoundRect(bounds.exactCenterX() - half, bounds.exactCenterY() - half,
                bounds.exactCenterX() + half, bounds.exactCenterY() + half, radius * .12f, radius * .12f, paint)
        } else {
            if (video) { paint.color = Color.rgb(242, 74, 71); paint.alpha = drawableAlpha }
            if (spectral) paint.shader = LinearGradient(cx - radius, cy - radius, cx + radius, cy + radius,
                intArrayOf(0xfff1ffff.toInt(), 0xfff9f9fb.toInt(), 0xfffbefec.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, radius * .85f, paint)
            paint.shader = null
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = 84
    override fun getIntrinsicHeight(): Int = 84
}
