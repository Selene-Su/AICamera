package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import kotlin.math.abs
import kotlin.math.hypot

internal object TrackingGeometry {
    fun validBox(box: NormalizedBox) = box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite() &&
        box.left >= 0 && box.top >= 0 && box.right <= 1 && box.bottom <= 1 && box.width >= .02f && box.height >= .02f
}

/** The source rectangle's four corners are center ± axisX ± axisY, in tracking pixels.
 * Keep these axes through each accepted affine; only the visible output is axis-aligned and clipped. */
internal class TrackingFootprint private constructor(
    private val width: Int, private val height: Int,
    private val cx: Double, private val cy: Double,
    private val ux: Double, private val uy: Double, private val vx: Double, private val vy: Double,
    val box: NormalizedBox,
) {
    private val determinant = ux * vy - uy * vx

    fun contains(x: Double, y: Double): Boolean {
        val dx = x - cx
        val dy = y - cy
        return abs(dx * vy - dy * vx) <= abs(determinant) &&
            abs(ux * dy - uy * dx) <= abs(determinant)
    }

    fun transform(a: Double, b: Double, tx: Double, c: Double, d: Double, ty: Double,
                  expectedScale: Double = 1.0, allowClipping: Boolean = false): TrackingFootprint? {
        if (hypot(a, c) / expectedScale !in .8..1.25) return null
        val x = a * cx + b * cy + tx
        val y = c * cx + d * cy + ty
        val ax = a * ux + b * uy
        val ay = c * ux + d * uy
        val bx = a * vx + b * vy
        val by = c * vx + d * vy
        val halfWidth = abs(ax) + abs(bx)
        val halfHeight = abs(ay) + abs(by)
        val left = (x - halfWidth) / width
        val right = (x + halfWidth) / width
        val top = (y - halfHeight) / height
        val bottom = (y + halfHeight) / height
        if (!allowClipping && (left < 0 || right > 1 || top < 0 || bottom > 1)) return null
        val visible = NormalizedBox(left.toFloat().coerceAtLeast(0f), top.toFloat().coerceAtLeast(0f),
            right.toFloat().coerceAtMost(1f), bottom.toFloat().coerceAtMost(1f))
        if (!TrackingGeometry.validBox(visible)) return null
        return TrackingFootprint(width, height, x, y, ax, ay, bx, by, visible)
    }

    companion object {
        fun from(box: NormalizedBox, width: Int, height: Int): TrackingFootprint? {
            if (width <= 0 || height <= 0 || !TrackingGeometry.validBox(box)) return null
            val left = box.left.toDouble() * width
            val right = box.right.toDouble() * width
            val top = box.top.toDouble() * height
            val bottom = box.bottom.toDouble() * height
            return TrackingFootprint(width, height, (left + right) / 2, (top + bottom) / 2,
                (right - left) / 2, 0.0, 0.0, (bottom - top) / 2, box)
        }
    }
}
