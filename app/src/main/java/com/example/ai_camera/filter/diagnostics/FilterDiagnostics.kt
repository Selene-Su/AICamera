package com.example.ai_camera.filter.diagnostics

import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.FilterSelectionSource

/** Fixed event names and numeric metadata only. Never store pixels, GPS, or detected labels. */
object FilterDiagnostics {
    fun event(name: String, recipe: FilterRecipe? = null, source: FilterSelectionSource? = null,
              renderer: String? = null, durationNs: Long? = null, fallback: Boolean = false, error: String? = null) {
        val detail = buildString {
            recipe?.let { append("presetId=${it.presetId};intensity=${it.intensity};recipeVersion=${it.version};") }
            source?.let { append("selectionSource=$it;") }
            renderer?.let { append("renderer=${it.take(40)};") }
            durationNs?.let { append("durationNs=${it.coerceAtLeast(0)};") }
            append("fallback=$fallback;")
            error?.let { append("error=${it.take(80)};") }
        }
        PipelineDiagnostics.event(name, detail)
        PipelineDiagnostics.count(name)
    }
}
