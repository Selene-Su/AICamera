package com.example.ai_camera.diagnostics

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/** Bounded, process-local timeline. Times use the app monotonic clock, not camera time. */
object PipelineDiagnostics {
    private const val CAPACITY = 4096
    private const val MAX_COUNTERS = 64
    private const val MAX_GAUGES = 64
    private val nextFrame = AtomicLong()
    private val events = ArrayDeque<Event>(CAPACITY)
    private val counters = linkedMapOf<String, Long>()
    private val gauges = linkedMapOf<String, Gauge>()
    private var evicted = 0L
    private var latestFrame: FrameMetadata? = null

    data class FrameMetadata(
        val requestEpoch: Long,
        val format: Int,
        val width: Int,
        val height: Int,
        val cropLeft: Int,
        val cropTop: Int,
        val cropRight: Int,
        val cropBottom: Int,
        val rotationDegrees: Int,
        val cameraSessionId: Int = -1,
    )

    private data class Event(val frameId: Long, val stage: String, val timeNs: Long, val detail: String)
    private data class Gauge(val current: Int, val peak: Int)

    /** sensorTimestampNs is retained for same-source intervals only; it is not an app-clock time. */
    fun beginFrame(sensorTimestampNs: Long): Long {
        val id = nextFrame.incrementAndGet()
        mark(id, "analysis_arrival", "sensor_timestamp_ns=$sensorTimestampNs")
        return id
    }

    fun mark(frameId: Long, stage: String, detail: String = "") {
        if (frameId <= 0L) return
        record(frameId, stage, detail)
    }

    /** Non-frame work such as filter controls and photo saving shares the bounded timeline. */
    fun event(stage: String, detail: String = "") = record(0L, stage, detail)

    /** frameId=0 denotes a state transition caused outside a camera frame. */
    fun stateChange(frameId: Long, from: String, to: String, reason: String) {
        if (frameId < 0L) return
        record(frameId, "state_change", "from=$from;to=$to;reason=$reason")
    }

    private fun record(frameId: Long, stage: String, detail: String) {
        val event = Event(frameId, stage.take(80), System.nanoTime(), detail.take(256))
        synchronized(this) {
            if (events.size == CAPACITY) {
                events.removeFirst()
                evicted++
            }
            events.addLast(event)
        }
    }

    fun count(name: String, delta: Long = 1L) {
        synchronized(this) {
            if (name !in counters && counters.size >= MAX_COUNTERS) return
            counters[name] = (counters[name] ?: 0L) + delta
        }
    }

    /** Bounded named gauges retain the latest and highest value since reset. */
    fun gauge(name: String, value: Int) {
        require(value >= 0)
        val key = name.take(80)
        synchronized(this) {
            if (key !in gauges && gauges.size >= MAX_GAUGES) return
            gauges[key] = Gauge(value, maxOf(gauges[key]?.peak ?: 0, value))
        }
    }

    fun updateFrameMetadata(metadata: FrameMetadata) = synchronized(this) {
        latestFrame = metadata
    }

    /** Immutable snapshot of the most recently observed analysis configuration, if any. */
    fun latestFrameMetadata(): FrameMetadata? = synchronized(this) { latestFrame }

    /** Snapshot copy is made under the lock; CSV formatting is kept off the analysis lock. */
    fun snapshotCsv(): String = snapshotCsvFormatter()()

    /** Capture now; CSV formatting can then run on a background thread. */
    fun snapshotCsvFormatter(): () -> String {
        val snapshot: List<Event>
        val counterSnapshot: Map<String, Long>
        val gaugeSnapshot: Map<String, Gauge>
        val evictedSnapshot: Long
        synchronized(this) {
            snapshot = events.toList()
            counterSnapshot = counters.toMap()
            gaugeSnapshot = gauges.toMap()
            evictedSnapshot = evicted
        }
        return {
            fun csv(value: String) = "\"" + value.replace("\"", "\"\"") + "\""
            buildString {
                append("frame_id,stage,app_monotonic_ns,detail\n")
                for (event in snapshot) {
                    append(event.frameId).append(',').append(csv(event.stage)).append(',')
                        .append(event.timeNs).append(',').append(csv(event.detail)).append('\n')
                }
                append("0,\"counter\",0,").append(csv("ring_evicted=$evictedSnapshot")).append('\n')
                for ((name, value) in counterSnapshot) {
                    append("0,\"counter\",0,").append(csv("$name=$value")).append('\n')
                }
            for ((name, value) in gaugeSnapshot) {
                append("0,\"gauge\",0,").append(csv("$name.current=${value.current}")).append('\n')
                append("0,\"gauge\",0,").append(csv("$name.peak=${value.peak}")).append('\n')
            }
            }
        }
    }

    fun reset() = synchronized(this) {
        events.clear()
        counters.clear()
        gauges.clear()
        evicted = 0L
        latestFrame = null
    }
}
