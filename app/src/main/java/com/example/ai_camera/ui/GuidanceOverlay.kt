package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidePoint
import com.example.ai_camera.guidance.GuideVisualPhase
import com.example.ai_camera.guidance.GuidancePhase
import com.example.ai_camera.guidance.GuidancePresentation
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.PoseCue
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TrackingStatus
import com.example.ai_camera.guidance.legalWindow
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Camera-coordinate visuals only. Target identity and the suggested action are owned by the controller. */
class GuidanceOverlay(context: Context) : View(context) {
    private val ringMotion = GuideRingMotion()
    var presentation: GuidancePresentation? = null
        set(value) {
            if (value?.phase != GuideVisualPhase.ALIGN || value.uncertain || field?.source != value.source) ringMotion.clear()
            field = value
            postInvalidateOnAnimation()
        }

    /** A deliberate user preview: dim outside the proposed crop, retaining live camera pixels inside. */
    var showFramingPreview = false
        set(value) { field = value; postInvalidateOnAnimation() }

    var guideVisible = true
        set(value) {
            if (field == value) return
            if (!value) ringMotion.clear()
            field = value
            postInvalidateOnAnimation()
        }

    var levelDegrees: Float? = null
        set(value) { field = value; postInvalidateOnAnimation() }

    var diagnosticFrameId = 0L
    var state: GuidanceState? = null
        set(value) {
            if (field?.trackId != value?.trackId || value?.trackingStatus != TrackingStatus.TRACKING ||
                value.identityUncertainty != null) ringMotion.clear()
            field = value
            postInvalidateOnAnimation()
        }

    /** An explicitly chosen crop remains compatible with the existing framing chooser. */
    var framingWindow: NormalizedBox? = null
        set(value) { field = value; postInvalidateOnAnimation() }
    var selectionRegion: NormalizedBox? = null
        set(value) { field = value; postInvalidateOnAnimation() }
    var detectionBoxes: List<DetectedObject> = emptyList()
        set(value) { field = value.toList(); postInvalidateOnAnimation() }
    var showDetectionBoxes = false
        set(value) { field = value; postInvalidateOnAnimation() }
    var showDiagnosticGeometry = false
        set(value) { field = value; postInvalidateOnAnimation() }
    var demo = false
        set(value) { field = value; postInvalidateOnAnimation() }
    var showGrid = false
        set(value) { field = value; postInvalidateOnAnimation() }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mask = Path()
    private val rect = RectF()

    private val guideColors = intArrayOf(Color.rgb(244, 255, 255), CameraSpectrum.ice, CameraSpectrum.blue,
        CameraSpectrum.pink, CameraSpectrum.coral)
    private val guideStops = floatArrayOf(0f, .20f, .47f, .73f, 1f)
    private companion object { val FULL_FRAME = NormalizedBox(0f, 0f, 1f, 1f) }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ringMotion.clear()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (diagnosticFrameId != 0L) {
            PipelineDiagnostics.mark(diagnosticFrameId, "overlay_on_draw")
            diagnosticFrameId = 0L
        }
        if (demo) canvas.drawColor(Color.rgb(20, 25, 29))
        resetPaint()
        if (showGrid || (guideVisible && presentation?.phase == GuideVisualPhase.BASIC)) {
            paint.color = Color.argb(92, 255, 255, 255)
            paint.strokeWidth = dp(.65f)
            for (third in 1..2) {
                canvas.drawLine(w * third / 3f, 0f, w * third / 3f, h, paint)
                canvas.drawLine(0f, h * third / 3f, w, h * third / 3f, paint)
            }
        }
        if (showDetectionBoxes) {
            paint.color = Color.argb(110, 255, 255, 255)
            paint.strokeWidth = dp(.8f)
            detectionBoxes.forEach { d ->
                pixelRect(d.box, w, h)?.let { canvas.drawRect(it, paint) }
            }
        }
        if (guideVisible) drawGuidance(canvas, w, h)
        val selectedRegion = selectionRegion
        if (guideVisible && presentation == null && selectedRegion != null) {
            drawSubjectCorners(canvas, selectedRegion, w, h)
        }
        resetPaint()
    }

    internal fun framingPreview(p: GuidancePresentation): NormalizedBox? {
        if (p.uncertain || (!showFramingPreview && framingWindow == null)) return null
        return when (p.phase) {
            GuideVisualPhase.ALIGN, GuideVisualPhase.ZOOM, GuideVisualPhase.ALIGNED -> framingWindow ?: p.cropFrame
            else -> null
        }
    }

    private fun drawGuidance(canvas: Canvas, w: Float, h: Float) {
        val p = presentation ?: fallbackPresentation() ?: return
        val preview = framingPreview(p)
        if (preview != null) {
            ringMotion.clear()
            drawCrop(canvas, preview, w, h)
            return
        }
        when (p.phase) {
            GuideVisualPhase.ANALYZING -> p.subjectBox?.let { drawSubjectCorners(canvas, it, w, h) }
            GuideVisualPhase.LEVEL -> drawLevelAuxiliary(canvas, w, h)
            GuideVisualPhase.POSE -> p.pose?.let { pose ->
                paint.color = Color.rgb(184, 242, 235)
                paint.strokeWidth = dp(2f)
                when (pose.cue) {
                    PoseCue.SHOULDERS -> canvas.drawLine(pose.leftShoulder.x * w, pose.leftShoulder.y * h,
                        pose.rightShoulder.x * w, pose.rightShoulder.y * h, paint)
                    PoseCue.HEAD -> canvas.drawCircle(pose.nose.x * w, pose.nose.y * h, dp(7f), paint)
                    null -> Unit
                }
            }
            GuideVisualPhase.ALIGN -> {
                if (p.uncertain) return
                val from = safePoint(p.reticle, w, h)
                val requested = p.destination ?: return
                val target = safePoint(ringMotion.sample(requested, android.os.SystemClock.uptimeMillis()), w, h)
                drawSegmentedPath(canvas, from.first, from.second, target.first, target.second)
                drawDestinationRing(canvas, target.first, target.second, w)
                drawReticle(canvas, from.first, from.second, w)
                if (ringMotion.moving && isShown) postInvalidateOnAnimation()
            }
            GuideVisualPhase.SETTLING -> p.cropFrame?.let { drawCrop(canvas, it, w, h) }
            GuideVisualPhase.ZOOM -> if (!p.uncertain) p.cropFrame?.let { drawCrop(canvas, it, w, h) }
            GuideVisualPhase.HOLD_STILL, GuideVisualPhase.ALIGNED -> if (!p.uncertain) {
                drawCrop(canvas, FULL_FRAME, w, h, confirmed = p.phase == GuideVisualPhase.ALIGNED)
            }
            else -> Unit
        }
        if (showDiagnosticGeometry) p.subjectBox?.let { box -> pixelRect(box, w, h)?.let {
            paint.strokeWidth = dp(.8f); paint.color = Color.argb(90, 255, 255, 255)
            canvas.drawRect(it, paint)
        } }
    }

    private fun drawSubjectCorners(canvas: Canvas, box: NormalizedBox, w: Float, h: Float) {
        val frame = pixelRect(box, w, h) ?: return
        val length = min(dp(15f), min(frame.width(), frame.height()) * .24f)
        paint.strokeWidth = dp(1.3f)
        for (x in listOf(frame.left, frame.right)) {
            for (y in listOf(frame.top, frame.bottom)) {
                paint.color = if (y == frame.top) {
                    if (x == frame.left) CameraSpectrum.ice else CameraSpectrum.blue
                } else if (x == frame.left) CameraSpectrum.pink else CameraSpectrum.coral
                canvas.drawLine(x, y, x + if (x == frame.left) length else -length, y, paint)
                canvas.drawLine(x, y, x, y + if (y == frame.top) length else -length, paint)
            }
        }
    }

    private fun drawCrop(canvas: Canvas, crop: NormalizedBox, w: Float, h: Float, confirmed: Boolean = false) {
        val frame = pixelRect(crop, w, h) ?: return
        if (frame.width() <= 0f || frame.height() <= 0f) return
        val rx = frame.width() * .16f
        val ry = frame.height() * .12f
        mask.reset()
        mask.fillType = Path.FillType.EVEN_ODD
        mask.addRect(0f, 0f, w, h, Path.Direction.CW)
        mask.addRoundRect(frame, rx, ry, Path.Direction.CW)
        paint.style = Paint.Style.FILL
        paint.color = if (confirmed || crop == FULL_FRAME) Color.TRANSPARENT else Color.argb(68, 8, 14, 23)
        canvas.drawPath(mask, paint)
        paint.style = Paint.Style.STROKE
        val stroke = (w * .0085f).coerceIn(dp(2f), dp(4f))
        paint.strokeWidth = stroke + dp(1.5f); paint.color = Color.argb(100, 19, 25, 35)
        canvas.drawRoundRect(frame, rx, ry, paint)
        paint.color = Color.WHITE
        paint.shader = LinearGradient(frame.left, frame.top, frame.right, frame.bottom,
            guideColors, guideStops, Shader.TileMode.CLAMP)
        paint.strokeWidth = stroke
        paint.alpha = if (confirmed) 200 else 255
        canvas.drawRoundRect(frame, rx, ry, paint)
        paint.alpha = 255
        paint.shader = null
    }

    private fun drawSegmentedPath(canvas: Canvas, startX: Float, startY: Float, endX: Float, endY: Float) {
        val dx = endX - startX; val dy = endY - startY
        val distance = hypot(dx, dy)
        val startInset = width * .019f; val endInset = width * .041f
        if (distance <= startInset + endInset + dp(6f)) return
        val ux = dx / distance; val uy = dy / distance
        val length = distance - startInset - endInset
        val dashLength = dp(8f); val step = dp(14f)
        // Match the flowing dashes from the current white point towards the destination ring.
        val phase = (android.os.SystemClock.uptimeMillis() % 850L) / 850f
        var offset = (phase - 1f) * step
        paint.strokeCap = Paint.Cap.ROUND
        while (offset < length) {
            val finish = min(offset + dashLength, length)
            paint.color = Color.WHITE
            paint.strokeWidth = dp(2f)
            if (finish > 0f) {
                val begin = startInset + max(0f, offset)
                canvas.drawLine(startX + ux * begin, startY + uy * begin,
                    startX + ux * (startInset + finish), startY + uy * (startInset + finish), paint)
            }
            offset += step
        }
        paint.strokeCap = Paint.Cap.BUTT
        if (isShown) postInvalidateDelayed(48L)
    }

    private fun drawDestinationRing(canvas: Canvas, x: Float, y: Float, viewportWidth: Float) {
        val radius = (viewportWidth * .041f).coerceIn(dp(9f), dp(25f))
        val stroke = (viewportWidth * .0085f).coerceIn(dp(2f), dp(4f))
        paint.strokeWidth = stroke + dp(1.7f)
        paint.color = Color.argb(110, 19, 25, 35)
        canvas.drawCircle(x, y, radius, paint)
        paint.strokeWidth = stroke
        paint.shader = LinearGradient(x - radius, y - radius, x + radius, y + radius,
            guideColors, guideStops, Shader.TileMode.CLAMP)
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, radius, paint)
        paint.shader = null
    }

    private fun drawReticle(canvas: Canvas, x: Float, y: Float, viewportWidth: Float) {
        val radius = (viewportWidth * .019f).coerceIn(dp(4f), dp(11f))
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(90, 3, 9, 14)
        canvas.drawCircle(x, y + dp(1f), radius + dp(.8f), paint)
        paint.color = Color.rgb(250, 255, 255)
        canvas.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.STROKE
    }

    /** Screen-relative device attitude, shown as the one current action. */
    private fun drawLevelAuxiliary(canvas: Canvas, w: Float, h: Float) {
        val angle = levelDegrees?.takeIf { it.isFinite() } ?: return
        if (w < dp(110f) || h < dp(160f)) return
        val save = canvas.save()
        canvas.translate(w * .5f, h * .5f)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1.2f)
        // The controller confirms completion. Keep the reference neutral throughout the leveling step.
        paint.color = Color.argb(165, 255, 255, 255)
        canvas.drawLine(-dp(38f), 0f, dp(38f), 0f, paint)
        canvas.rotate(angle.coerceIn(-70f, 70f))
        paint.color = Color.rgb(179, 234, 249)
        canvas.drawLine(-dp(26f), 0f, dp(26f), 0f, paint)
        canvas.drawCircle(0f, 0f, dp(2.2f), paint)
        canvas.restoreToCount(save)
    }

    private fun safePoint(p: GuidePoint, w: Float, h: Float): Pair<Float, Float> {
        val x = (p.x.takeIf { it.isFinite() } ?: .5f).coerceIn(0f, 1f) * w
        val y = (p.y.takeIf { it.isFinite() } ?: .5f).coerceIn(0f, 1f) * h
        val marginX = w * .1f
        val top = h * .12f
        val bottom = h - top
        return x.coerceIn(marginX, max(marginX, w - marginX)) to y.coerceIn(top, bottom)
    }

    private fun pixelRect(box: NormalizedBox, w: Float, h: Float): RectF? {
        if (!listOf(box.left, box.top, box.right, box.bottom).all { it.isFinite() }) return null
        val left = (box.left * w).coerceIn(0f, w); val top = (box.top * h).coerceIn(0f, h)
        val right = (box.right * w).coerceIn(left, w); val bottom = (box.bottom * h).coerceIn(top, h)
        if (right - left <= dp(3f) || bottom - top <= dp(3f)) return null
        rect.set(left, top, right, bottom)
        return RectF(rect)
    }

    /** Keeps deterministic demo/legacy callers visible while the composition root adopts presentation. */
    private fun fallbackPresentation(): GuidancePresentation? {
        val current = state ?: return null
        val uncertain = current.trackingStatus != TrackingStatus.TRACKING || current.identityUncertainty != null
        val phase = when {
            current.trackingStatus == TrackingStatus.LOST -> GuideVisualPhase.LOST
            uncertain -> GuideVisualPhase.RECOVERING
            current.phase == GuidancePhase.CENTERING -> GuideVisualPhase.ALIGN
            current.phase == GuidancePhase.ZOOMING -> GuideVisualPhase.ZOOM
            else -> GuideVisualPhase.ALIGNED
        }
        val destination = when (phase) {
            GuideVisualPhase.ALIGN -> {
                // Raw geometry carries a centered reference frame. Only a learned crop sets a separate destination.
                val learned = current.targetFrame?.takeIf { current.compositionAnalysis == null && legalWindow(it) }
                (learned ?: current.target?.box?.takeIf(::legalWindow))?.let { GuidePoint(it.centerX, it.centerY) }
            }
            GuideVisualPhase.ALIGNED -> GuidePoint(.5f, .5f)
            else -> null
        }
        return GuidancePresentation(phase = phase, destination = destination, subjectBox = current.target?.box,
            message = "", uncertain = uncertain)
    }

    private fun resetPaint() {
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f)
        paint.shader = null; paint.pathEffect = null; paint.strokeCap = Paint.Cap.BUTT
    }
    private fun dp(value: Float) = value * density
}
