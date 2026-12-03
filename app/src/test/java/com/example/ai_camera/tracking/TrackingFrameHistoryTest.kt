package com.example.ai_camera.tracking

import org.junit.Assert.*
import org.junit.Test

class TrackingFrameHistoryTest {
    private fun frame(ms: Long, epoch: Long = 1) = GrayFrame(byteArrayOf(0), 1, 1, ms * 1_000_000, ms, epoch, 5)

    @Test fun nativeWarmupRetainsRealIntermediateFramesWithoutExtendingSeedEligibility() {
        val history = TrackingFrameHistory()
        val source = frame(100)
        history.record(source)
        assertSame(source, history.source(source.sensorTimestampNs, 1, 5))
        // The seed has pinned its true source. The LK worker blocks here for 2.4 s,
        // but ingress continues replacing its single pending frame at 25 fps.
        val feed = (140L..2500L step 40L).map { frame(it) }
        feed.forEach(history::record)
        assertNull(history.source(source.sensorTimestampNs, 1, 5))
        val replay = history.replay(source, feed.last())
        assertSame(feed.last(), replay.last())
        assertTrue(replay.all { retained -> feed.any { it === retained } })
        assertTrue((listOf(source) + replay).zipWithNext().all { (a, b) -> b.appUptimeMs - a.appUptimeMs in 1..500 })
    }

    @Test fun realGapOrNewCameraDoesNotInventAnIntermediateObservation() {
        val history = TrackingFrameHistory()
        val source = frame(100)
        val end = frame(2500)
        history.record(source)
        history.record(end)
        assertEquals(listOf(end), history.replay(source, end))
        val other = frame(2540, epoch = 2)
        history.record(other)
        assertNull(history.source(end.sensorTimestampNs, 1, 5))
        assertTrue(history.replay(source, other).isEmpty())
    }

    @Test fun delayedTapResolutionUsesOnlyCameraSamplesNearTheOriginalTouch() {
        val history = TrackingFrameHistory()
        history.record(frame(10))
        assertNull(history.recentFrameForTap(1, 300))
        val after = frame(345)
        history.record(after)
        history.record(frame(580))
        assertSame(after, history.recentFrameForTap(1, 300))
        assertSame(after, history.recentFrameForTap(1, 350))
        assertNull(history.recentFrameForTap(1, 785))
        assertNull(history.recentFrameForTap(2, 300))
    }
}
