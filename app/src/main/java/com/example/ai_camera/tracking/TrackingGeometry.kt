package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import kotlin.math.sqrt

/** Shared checks for the transform that becomes a displayed observation. */
internal object TrackingGeometry {
    fun validBox(box: NormalizedBox) = box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite() &&
        box.left >= 0 && box.top >= 0 && box.right <= 1 && box.bottom <= 1 && box.width >= .02f && box.height >= .02f

    fun transform(box: NormalizedBox, width: Int, height: Int, a: Double, b: Double, tx: Double,
                  c: Double, d: Double, ty: Double, expectedScale: Double = 1.0,
                  allowClipping: Boolean = false): NormalizedBox? {
        if (width <= 0 || height <= 0 || !validBox(box)) return null
        val scale = sqrt(a * a + c * c)
        if (!scale.isFinite() || scale / expectedScale !in 0.8..1.25) return null
        val corners = listOf(box.left to box.top, box.right to box.top, box.left to box.bottom, box.right to box.bottom)
            .map { (x, y) -> (a * x * width + b * y * height + tx) / width to
                    (c * x * width + d * y * height + ty) / height }
        val l = corners.minOf { it.first }; val r = corners.maxOf { it.first }
        val t = corners.minOf { it.second }; val bottom = corners.maxOf { it.second }
        if (!allowClipping && (l < 0 || t < 0 || r > 1 || bottom > 1)) return null
        return NormalizedBox(l.toFloat().coerceAtLeast(0f), t.toFloat().coerceAtLeast(0f),
            r.toFloat().coerceAtMost(1f), bottom.toFloat().coerceAtMost(1f)).takeIf(::validBox)
    }
}
