package com.example.ai_camera.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PipelineDiagnosticsTest {
    @Before fun clear() = PipelineDiagnostics.reset()

    @Test fun recordsFrameAndIndependentSensorTimestamp() {
        val id = PipelineDiagnostics.beginFrame(1234L)
        PipelineDiagnostics.mark(id, "inference_end", "quote=\"yes\"")
        val csv = PipelineDiagnostics.snapshotCsv()
        assertTrue(csv.contains("$id,\"analysis_arrival\","))
        assertTrue(csv.contains("sensor_timestamp_ns=1234"))
        assertTrue(csv.contains("quote=\"\"yes\"\""))
    }

    @Test fun eventStorageEvictsOldestAndReportsLoss() {
        val first = PipelineDiagnostics.beginFrame(1L)
        repeat(4096) { PipelineDiagnostics.mark(first, "later") }
        val csv = PipelineDiagnostics.snapshotCsv()
        assertFalse(csv.contains("analysis_arrival"))
        assertTrue(csv.contains("ring_evicted=1"))
    }

    @Test fun exportSnapshotSurvivesResetAndLaterFrames() {
        val before = PipelineDiagnostics.beginFrame(123L)
        val export = PipelineDiagnostics.snapshotCsvFormatter()
        PipelineDiagnostics.reset()
        val after = PipelineDiagnostics.beginFrame(456L)
        val csv = export()
        assertTrue(csv.contains("$before,\"analysis_arrival\","))
        assertFalse(csv.contains("$after,\"analysis_arrival\","))
    }

    @Test fun gaugesRetainPeakAndResetWithTheCaptureWindow() {
        PipelineDiagnostics.gauge("ui_pending", 1)
        PipelineDiagnostics.gauge("ui_pending", 0)
        val csv = PipelineDiagnostics.snapshotCsv()
        assertTrue(csv.contains("ui_pending.current=0"))
        assertTrue(csv.contains("ui_pending.peak=1"))
        PipelineDiagnostics.reset()
        assertFalse(PipelineDiagnostics.snapshotCsv().contains("ui_pending"))
    }

    @Test fun stateChangesWithoutAnInputFrameRemainInTheSnapshot() {
        PipelineDiagnostics.stateChange(0, "TRACKING", "SEARCHING", "reset")
        val csv = PipelineDiagnostics.snapshotCsv()
        assertTrue(csv.contains("0,\"state_change\","))
        assertTrue(csv.contains("reason=reset"))
    }
}
