package com.example.ai_camera.camera

import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/** Device attitude only: a level device does not imply a level visual horizon. */
object LevelMath {
    /** Rotation is Android display rotation as quarter turns clockwise: 0, 1, 2, 3. */
    fun rollDegrees(x: Float, y: Float, z: Float, rotation: Int, accelerometer: Boolean = false): Float? {
        require(rotation in 0..3)
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
        val magnitude = sqrt(x * x + y * y + z * z)
        if (magnitude !in 7f..12.5f || (accelerometer && magnitude !in 8.3f..11.3f)) return null
        // Sensor coordinates use the device's natural orientation; remap into screen axes.
        val (screenX, screenY) = when (rotation) {
            0 -> x to y
            1 -> -y to x
            2 -> -x to -y
            else -> y to -x
        }
        // When the device is nearly flat, gravity gives no reliable in-plane roll.
        if (hypot(screenX, screenY) < magnitude * .35f) return null
        return Math.toDegrees(atan2(screenX.toDouble(), screenY.toDouble())).toFloat()
    }
}

/** Smooth screen roll on the sensor clock, independently of the vendor's reporting frequency. */
internal class LevelFilter {
    private var angle: Float? = null
    private var lastValidNs = 0L
    private var lastSampleNs = -1L
    private var lastRotation = -1

    fun reset() {
        angle = null
        lastSampleNs = -1L
        lastRotation = -1
    }

    fun update(raw: Float?, rotation: Int, timestampNs: Long): Float? {
        if (timestampNs <= lastSampleNs) return angle
        val ageNs = timestampNs - lastValidNs
        if (rotation != lastRotation || ageNs > MAX_SAMPLE_AGE_NS || (raw == null && ageNs > HOLD_NS)) angle = null
        lastRotation = rotation
        lastSampleNs = timestampNs
        if (raw == null) return angle

        val previous = angle
        val alpha = 1.0 - exp(-(timestampNs - lastValidNs) / SMOOTH_NS)
        angle = if (previous == null) raw else {
            // Take the short arc across ±180° when holding the device upside down.
            val delta = (raw - previous + 540f) % 360f - 180f
            (previous + delta * alpha.toFloat() + 540f) % 360f - 180f
        }
        lastValidNs = timestampNs
        return angle
    }

    companion object {
        private const val SMOOTH_NS = 230_000_000.0
        private const val HOLD_NS = 220_000_000L
        const val MAX_SAMPLE_AGE_NS = 650_000_000L
    }
}
