package com.example.ai_camera.filter.render

import android.test.InstrumentationTestCase
import android.view.View
import androidx.camera.view.PreviewView
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId

/** Exercises real View layer lifecycle; camera stream/rebinding and visual results need device QA. */
@Suppress("DEPRECATION")
class FilterRenderInstrumentedTest : InstrumentationTestCase() {
    fun testSevenRecipesCanBeAppliedAndNaturalClearsTheRealViewLayer() = onMain {
        val view = PreviewView(instrumentation.targetContext).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        val renderer = ColorMatrixPreviewRenderer(view)
        try {
            assertTrue(renderer.isAvailable())
            FilterPresetId.entries.filterNot { it.isFilmStock }.forEach { preset ->
                renderer.apply(FilterCatalog.recipe(preset, .65f))
                assertEquals(if (preset == FilterPresetId.NATURAL) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE,
                    view.layerType)
            }
            renderer.apply(FilterCatalog.recipe(FilterPresetId.NATURAL))
            assertEquals(View.LAYER_TYPE_NONE, view.layerType)
        } finally { renderer.close() }
    }

    fun testZeroIntensityAndClearReleaseTheViewLayer() = onMain {
        val view = PreviewView(instrumentation.targetContext)
        val renderer = ColorMatrixPreviewRenderer(view)
        try {
            renderer.apply(FilterCatalog.recipe(FilterPresetId.WARM_LIGHT))
            assertEquals(View.LAYER_TYPE_HARDWARE, view.layerType)
            renderer.apply(FilterCatalog.recipe(FilterPresetId.WARM_LIGHT, 0f))
            assertEquals(View.LAYER_TYPE_NONE, view.layerType)
            renderer.apply(FilterCatalog.recipe(FilterPresetId.MONO))
            renderer.clear()
            assertEquals(View.LAYER_TYPE_NONE, view.layerType)
        } finally { renderer.close() }
    }

    fun testClosedRendererRejectsUseAndNewRendererAcceptsTheFrozenRecipe() = onMain {
        val view = PreviewView(instrumentation.targetContext)
        val recipe = FilterCatalog.recipe(FilterPresetId.SOFT_PORTRAIT, .42f)
        val old = ColorMatrixPreviewRenderer(view)
        old.apply(recipe)
        old.close()
        old.close()
        assertFalse(old.isAvailable())
        assertEquals(View.LAYER_TYPE_NONE, view.layerType)
        try {
            old.apply(recipe)
            fail("Closed renderer must reject apply")
        } catch (_: IllegalStateException) { }
        // Renderer recreation is covered here. This does not bind a CameraX use-case group.
        val replacement = ColorMatrixPreviewRenderer(view)
        try {
            replacement.apply(recipe)
            assertTrue(replacement.isAvailable())
            assertEquals(View.LAYER_TYPE_HARDWARE, view.layerType)
            assertEquals(.42f, recipe.intensity, 0f)
        } finally { replacement.close() }
    }

    fun testRepeatedSwitchingDoesNotInvalidateRendererOrLeaveLayerAfterClose() = onMain {
        val view = PreviewView(instrumentation.targetContext)
        val renderer = ColorMatrixPreviewRenderer(view)
        try {
            repeat(100) { index ->
                renderer.apply(FilterCatalog.recipe(FilterPresetId.entries.filterNot { it.isFilmStock }[index % FilterPresetId.entries.filterNot { it.isFilmStock }.size],
                    (index % 11) / 10f))
            }
            assertTrue(renderer.isAvailable())
        } finally { renderer.close() }
        assertEquals(View.LAYER_TYPE_NONE, view.layerType)
    }

    private fun onMain(block: () -> Unit) {
        instrumentation.runOnMainSync { block() }
    }
}
