package com.example.ai_camera.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager

data class LevelReading(val rollDegrees: Float?, val reliable: Boolean, val source: String)

/** Reports screen-relative device attitude, never a detected scene horizon. Main thread only. */
class LevelGuide(context: Context, private val onReading: (LevelReading) -> Unit) : AutoCloseable {
    private val app = context.applicationContext
    private val sensors = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val window = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var activeSensor: Sensor? = null
    private var started = false
    private var closed = false
    private var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
    private val filter = LevelFilter()
    private val expireReading = Runnable {
        filter.reset()
        onReading(LevelReading(null, false, "stale"))
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!started || event.sensor != activeSensor || event.values.size < 3) return
            val accelerometer = event.sensor.type == Sensor.TYPE_ACCELEROMETER
            val source = if (accelerometer) "accelerometer" else "gravity"
            val raw = event.values
            val ageNs = SystemClock.elapsedRealtimeNanos() - event.timestamp
            if (ageNs > LevelFilter.MAX_SAMPLE_AGE_NS || accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) return
            val rotation = @Suppress("DEPRECATION") window.defaultDisplay.rotation
            val measured = LevelMath.rollDegrees(raw[0], raw[1], raw[2], rotation, accelerometer)
            val roll = filter.update(measured, rotation, event.timestamp)
            handler.removeCallbacks(expireReading)
            if (roll != null) handler.postDelayed(expireReading,
                (LevelFilter.MAX_SAMPLE_AGE_NS - ageNs.coerceAtLeast(0L)) / 1_000_000)
            onReading(LevelReading(roll, roll != null, source))
        }

        override fun onAccuracyChanged(sensor: Sensor?, value: Int) {
            if (sensor != activeSensor || !started) return
            accuracy = value
            if (value == SensorManager.SENSOR_STATUS_UNRELIABLE) {
                handler.removeCallbacks(expireReading)
                filter.reset()
                onReading(LevelReading(null, false, "unreliable"))
            }
        }
    }

    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (started || closed) return
        filter.reset()
        accuracy = SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
        val candidates = listOfNotNull(sensors.getDefaultSensor(Sensor.TYPE_GRAVITY),
            sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
        for (sensor in candidates) {
            if (sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI, handler)) {
                activeSensor = sensor
                started = true
                return
            }
        }
        onReading(LevelReading(null, false, "unavailable"))
    }

    fun stop() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!started) return
        started = false
        sensors.unregisterListener(listener)
        activeSensor = null
        handler.removeCallbacks(expireReading)
        filter.reset()
        onReading(LevelReading(null, false, "stopped"))
    }

    override fun close() {
        stop()
        closed = true
    }
}
