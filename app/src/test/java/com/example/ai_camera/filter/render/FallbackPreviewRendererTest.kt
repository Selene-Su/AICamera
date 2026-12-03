package com.example.ai_camera.filter.render

import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import org.junit.Assert.*
import org.junit.Test

class FallbackPreviewRendererTest {
    private class FakeRenderer(private val broken: Boolean = false,
                               private val clearError: Throwable? = null,
                               private val closeError: Throwable? = null) : PreviewFilterRenderer {
        var applied: FilterRecipe? = null
        var closes = 0
        var cleared = false
        override fun apply(recipe: FilterRecipe) {
            if (broken) throw IllegalStateException("Injected GL failure")
            applied = recipe
        }
        override fun clear() {
            clearError?.let { throw it }
            cleared = true; applied = null
        }
        override fun isAvailable() = closes == 0
        override fun close() { closes++; closeError?.let { throw it } }
    }

    @Test fun applyFailureReplaysCurrentRecipeAndNotifiesOnce() {
        val primary = FakeRenderer(true)
        val fallback = FakeRenderer()
        var notifications = 0
        val renderer = FallbackPreviewRenderer(primary, fallback) { notifications++ }
        val first = FilterCatalog.recipe(FilterPresetId.WARM_LIGHT, .65f)
        renderer.apply(first)
        assertSame(first, fallback.applied)
        assertEquals(1, notifications)
        assertEquals(1, primary.closes)
        val second = FilterCatalog.recipe(FilterPresetId.MONO, .4f)
        renderer.apply(second)
        renderer.fail(IllegalStateException("Late callback"))
        assertSame(second, fallback.applied)
        assertEquals(1, notifications)
        renderer.close(); renderer.close()
        assertEquals(1, primary.closes)
        assertEquals(1, fallback.closes)
        assertFalse(renderer.isAvailable())
    }

    @Test fun asyncFailureUsesFrozenLastRecipe() {
        val primary = FakeRenderer()
        val fallback = FakeRenderer()
        val renderer = FallbackPreviewRenderer(primary, fallback)
        val recipe = FilterCatalog.recipe(FilterPresetId.CLEAR)
        renderer.apply(recipe)
        assertSame(recipe, primary.applied)
        renderer.fail(IllegalStateException("Async surface failure"))
        assertSame(recipe, fallback.applied)
        renderer.clear()
        assertTrue(fallback.cleared)
    }

    @Test fun normalCloseReleasesBothRenderersExactlyOnce() {
        val primary = FakeRenderer(); val fallback = FakeRenderer()
        val renderer = FallbackPreviewRenderer(primary, fallback)
        renderer.close(); renderer.close()
        assertEquals(1, primary.closes)
        assertEquals(1, fallback.closes)
    }

    @Test fun binaryClearAndCloseFailuresStillClearAndReleaseFallback() {
        val primary = FakeRenderer(clearError = NoSuchMethodError("Injected adapter mismatch"),
            closeError = NoClassDefFoundError("Injected cleanup failure"))
        val fallback = FakeRenderer()
        var notifications = 0
        val renderer = FallbackPreviewRenderer(primary, fallback) { notifications++ }
        renderer.apply(FilterCatalog.recipe(FilterPresetId.CLEAR))
        renderer.clear()
        assertTrue(fallback.cleared)
        assertEquals(1, notifications)
        renderer.close(); renderer.close()
        assertEquals(1, primary.closes)
        assertEquals(1, fallback.closes)
    }

    @Test fun callbackAndCloseExceptionsDoNotPreventReplayingRecipe() {
        val primary = FakeRenderer(true, closeError = IllegalStateException("Injected GL close failure"))
        val fallback = FakeRenderer()
        val renderer = FallbackPreviewRenderer(primary, fallback) {
            throw IllegalStateException("Injected owner notification failure")
        }
        val recipe = FilterCatalog.recipe(FilterPresetId.WARM_LIGHT)
        renderer.apply(recipe)
        assertSame(recipe, fallback.applied)
        assertTrue(renderer.isAvailable())
    }
}
