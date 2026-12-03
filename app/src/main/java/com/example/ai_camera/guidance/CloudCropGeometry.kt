package com.example.ai_camera.guidance

import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackedAnchor
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** All values are measured in the visible, display-oriented (front camera mirrored) viewport. */
class CloudCropGeometry private constructor(
    val rect: NormalizedBox,
    private val reference: TrackedAnchor,
    val referenceZoom: Float,
) {
    val targetZoom: Float = referenceZoom / rect.width
    private val background = BackgroundCheck(reference)

    /** The rectangle may extend beyond the finder while panning. Clipping it would move its center. */
    fun project(current: TrackedAnchor, actualZoom: Float = current.zoomRatio): NormalizedBox? {
        if (reference.seedId != current.seedId || reference.frame.epoch != current.frame.epoch ||
            reference.frame.cameraSessionId != current.frame.cameraSessionId ||
            current.frame.sensorTimestampNs < reference.frame.sensorTimestampNs || !current.point.visible() ||
            !actualZoom.isFinite() || actualZoom <= 0f) return null
        val ratio = actualZoom / referenceZoom
        val scaleError = current.scale / reference.scale / ratio
        if (scaleError !in .82f..1.22f || !background.matches(current, ratio)) return null
        val cx = current.point.x + ratio * (rect.centerX - reference.point.x)
        val cy = current.point.y + ratio * (rect.centerY - reference.point.y)
        if (cx !in 0f..1f || cy !in 0f..1f) return null
        val half = rect.width * ratio * .5f
        return NormalizedBox(cx - half, cy - half, cx + half, cy + half)
    }

    companion object {
        fun create(rect: NormalizedBox, reference: TrackedAnchor, referenceZoom: Float,
                   minZoom: Float, maxZoom: Float): CloudCropGeometry? {
            if (rect.left !in 0f..1f || rect.right !in 0f..1f || rect.top !in 0f..1f || rect.bottom !in 0f..1f ||
                rect.width <= 0f || rect.height <= 0f || abs(rect.width - rect.height) > .001f ||
                !reference.point.visible() || reference.point.x !in rect.left..rect.right ||
                reference.point.y !in rect.top..rect.bottom || !reference.scale.isFinite() || reference.scale <= 0f ||
                !minZoom.isFinite() || !maxZoom.isFinite() || minZoom <= 0f ||
                referenceZoom !in minZoom..maxZoom || referenceZoom / rect.width !in minZoom..maxZoom) return null
            return CloudCropGeometry(rect, reference, referenceZoom)
        }
    }
}

private fun NormalizedPoint.visible() = x in 0f..1f && y in 0f..1f

/** Check independent background texture against the subject-predicted camera transform. Only the
 * reference frame is retained by the plan. Uniform sky cannot provide parallax evidence. */
private class BackgroundCheck(private val reference: TrackedAnchor) {
    private data class Patch(val x: Float, val y: Float, val values: FloatArray, val norm: Float)
    private val patches: List<Patch> = buildList {
        val frame = reference.frame
        for (row in 1..4) for (col in 1..4) {
            val x = col / 5f
            val y = row / 5f
            val box = reference.box
            if (x in box.left - .06f..box.right + .06f && y in box.top - .06f..box.bottom + .06f) continue
            val values = FloatArray(25)
            var sum = 0f
            for (i in values.indices) {
                val luma = sample(frame, x + dx(i), y + dy(i))
                values[i] = luma
                sum += luma
            }
            val mean = sum / values.size
            var energy = 0f
            for (i in values.indices) {
                values[i] -= mean
                energy += values[i] * values[i]
            }
            if (energy >= values.size * 12f * 12f) add(Patch(x, y, values, sqrt(energy)))
        }
    }

    fun matches(current: TrackedAnchor, ratio: Float): Boolean {
        val frame = current.frame
        if (frame === reference.frame) return true
        var visible = 0
        var matched = 0
        val marginX = .03f * ratio + .008f
        val marginY = .03f * ratio + .008f
        for (patch in patches) {
            val x = current.point.x + ratio * (patch.x - reference.point.x)
            val y = current.point.y + ratio * (patch.y - reference.point.y)
            if (x !in marginX..1f-marginX || y !in marginY..1f-marginY) continue
            visible++
            var found = false
            // Tolerate tracker quantization and a few pixels of residual camera rotation.
            for (iy in -1..1) {
                for (ix in -1..1) {
                    if (correlation(patch, frame, x + .006f * ix, y + .006f * iy, ratio) > .46f) {
                        found = true
                        break
                    }
                }
                if (found) break
            }
            if (found) matched++
        }
        return visible < 3 || matched * 2 >= visible
    }

    private fun correlation(patch: Patch, frame: GrayFrame, x: Float, y: Float, ratio: Float): Float {
        var xy = 0f
        var sum = 0f
        var squared = 0f
        for (i in patch.values.indices) {
            val value = sample(frame, x + dx(i) * ratio, y + dy(i) * ratio)
            xy += patch.values[i] * value
            sum += value
            squared += value * value
        }
        val variance = squared - sum * sum / patch.values.size
        return if (variance < 1f) 0f else xy / (patch.norm * sqrt(variance))
    }

    private fun dx(i: Int) = (i % 5 - 2) * .014f
    private fun dy(i: Int) = (i / 5 - 2) * .014f
    private fun sample(frame: GrayFrame, x: Float, y: Float): Float {
        val px = (x * (frame.width - 1)).roundToInt().coerceIn(0, frame.width - 1)
        val py = (y * (frame.height - 1)).roundToInt().coerceIn(0, frame.height - 1)
        return (frame.pixels[py * frame.width + px].toInt() and 255).toFloat()
    }
}
