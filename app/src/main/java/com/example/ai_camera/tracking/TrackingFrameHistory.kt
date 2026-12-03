package com.example.ai_camera.tracking

import java.util.ArrayDeque

/** Immutable source frames retained at ingress, independent of native initialization or LK latency. */
internal class TrackingFrameHistory {
    private val recent = ArrayDeque<GrayFrame>()
    private val checkpoints = ArrayDeque<GrayFrame>()

    fun record(frame: GrayFrame) {
        val last = recent.peekLast()
        if (last != null && (last.epoch != frame.epoch || last.cameraSessionId != frame.cameraSessionId ||
                last.sensorTimestampNs >= frame.sensorTimestampNs)) clear()
        recent.addLast(frame)
        while (recent.size > 32 || frame.appUptimeMs - recent.first.appUptimeMs > 1200L) recent.removeFirst()
        // Sparse intermediate images bridge a cold native startup. They cannot seed a new selection.
        if (checkpoints.isEmpty() || frame.appUptimeMs - checkpoints.last.appUptimeMs >= 120L) {
            checkpoints.addLast(frame)
        }
        while (checkpoints.size > 32 || (checkpoints.isNotEmpty() &&
                frame.appUptimeMs - checkpoints.first.appUptimeMs > 4000L)) checkpoints.removeFirst()
    }

    fun source(timestamp: Long, epoch: Long, session: Int): GrayFrame? = recent.lastOrNull {
        it.sensorTimestampNs == timestamp && it.epoch == epoch && (session < 0 || it.cameraSessionId == session)
    }

    fun latest(epoch: Long, session: Int): GrayFrame? = recent.peekLast()?.takeIf {
        it.epoch == epoch && (session < 0 || it.cameraSessionId == session)
    }

    fun recentFrameForTap(epoch: Long, atMs: Long): GrayFrame? = recent.lastOrNull {
        it.epoch == epoch && atMs - it.appUptimeMs in 0L..150L
    } ?: recent.firstOrNull {
        // The nearest camera analysis sample can follow a displayed preview frame.
        // It must still represent the tap instant within the same bounded tolerance.
        it.epoch == epoch && it.appUptimeMs - atMs in 1L..150L
    }

    /** End at the actual pending frame, retaining real samples along the path for forward/backward LK. */
    fun replay(source: GrayFrame, end: GrayFrame): List<GrayFrame> {
        if (end.epoch != source.epoch || end.cameraSessionId != source.cameraSessionId ||
            end.sensorTimestampNs <= source.sensorTimestampNs) return emptyList()
        val path = (checkpoints + recent + end).asSequence().filter {
            it.epoch == source.epoch && it.cameraSessionId == source.cameraSessionId &&
                it.sensorTimestampNs > source.sensorTimestampNs && it.sensorTimestampNs <= end.sensorTimestampNs
        }.distinctBy { it.sensorTimestampNs }.sortedBy { it.sensorTimestampNs }.toList()
        val kept = mutableListOf<GrayFrame>()
        var previous = source
        for (i in path.indices) {
            val current = path[i]
            val next = path.getOrNull(i + 1)
            if (next == null || next.sensorTimestampNs - previous.sensorTimestampNs > 80_000_000L ||
                current.width != next.width || current.height != next.height) {
                kept += current
                previous = current
            }
        }
        return kept
    }

    fun clear() {
        recent.clear()
        checkpoints.clear()
    }
}
