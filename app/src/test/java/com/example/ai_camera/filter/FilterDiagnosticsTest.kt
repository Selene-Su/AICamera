package com.example.ai_camera.filter

import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics
import org.junit.Assert.*
import org.junit.Test

class FilterDiagnosticsTest {
    @Test fun recipeTimingAndRendererAreExportedWithoutFrameOrPixels() {
        PipelineDiagnostics.reset()
        FilterDiagnostics.event("filter_preview_apply_end", FilterCatalog.recipe(FilterPresetId.CLEAR, .65f),
            FilterSelectionSource.USER, "COLOR_MATRIX", 1000L)
        val csv = PipelineDiagnostics.snapshotCsv()
        assertTrue(csv.contains("0,\"filter_preview_apply_end\","))
        assertTrue(csv.contains("presetId=CLEAR;intensity=0.65"))
        assertTrue(csv.contains("selectionSource=USER;renderer=COLOR_MATRIX;durationNs=1000;fallback=false"))
    }
}
