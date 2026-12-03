package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import kotlin.math.max

/** Constant velocity Kalman estimate used only to gate association, never to confirm identity. */
class BoxMotionEstimator {
    private class Axis(initial: Float) {
        var position = initial.toDouble()
        var velocity = 0.0
        var p00 = .0025
        var p01 = 0.0
        var p11 = .04
        fun predict(dt: Double) {
            position += velocity * dt
            p00 += 2 * dt * p01 + dt * dt * p11 + .003 * dt * dt
            p01 += dt * p11
            p11 += .012 * dt
        }
        fun observe(value: Float, variance: Double) {
            val innovation = value - position
            val denominator = p00 + variance
            val k0 = p00 / denominator
            val k1 = p01 / denominator
            val old00 = p00
            val old01 = p01
            position += k0 * innovation
            velocity = (velocity + k1 * innovation).coerceIn(-1.5, 1.5)
            p00 = max(1e-7, (1 - k0) * old00)
            p01 = (1 - k0) * old01
            p11 = max(1e-7, p11 - k1 * old01)
        }
    }
    private var axes: List<Axis>? = null
    private var timestampMs = Long.MIN_VALUE

    fun reset() { axes = null; timestampMs = Long.MIN_VALUE }
    fun observe(box: NormalizedBox, timeMs: Long, quality: Float = 1f) {
        val values = listOf(box.centerX, box.centerY, box.width, box.height)
        if (axes == null || timestampMs == Long.MIN_VALUE || timeMs - timestampMs > 1500L) {
            axes = values.map(::Axis)
        } else {
            if (timeMs < timestampMs) return
            val dt = ((timeMs - timestampMs) / 1000.0).coerceIn(0.0, .5)
            axes!!.forEachIndexed { index, axis ->
                axis.predict(dt)
                axis.observe(values[index], .0004 / quality.coerceIn(.1f, 1f))
            }
        }
        timestampMs = timeMs
    }
    fun predict(timeMs: Long): NormalizedBox? {
        val state = axes ?: return null
        val dt = ((timeMs - timestampMs).coerceIn(0L, 400L)) / 1000.0
        val values = state.map { (it.position + it.velocity * dt).toFloat() }
        val width = values[2].coerceIn(.005f, 1f)
        val height = values[3].coerceIn(.005f, 1f)
        val cx = values[0].coerceIn(width / 2f, 1f - width / 2f)
        val cy = values[1].coerceIn(height / 2f, 1f - height / 2f)
        return NormalizedBox(cx - width / 2, cy - height / 2, cx + width / 2, cy + height / 2)
    }
    fun uncertainty(timeMs: Long): Float {
        val state = axes ?: return 1f
        val age = ((timeMs - timestampMs).coerceAtLeast(0L) / 1500f).coerceAtMost(1f)
        return (state.take(2).sumOf { it.p00 }.toFloat() * 10f + age).coerceIn(0f, 1f)
    }
}
