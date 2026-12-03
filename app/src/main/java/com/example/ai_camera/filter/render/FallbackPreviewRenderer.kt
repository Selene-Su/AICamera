package com.example.ai_camera.filter.render

import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics

/** One-way fallback. Owner callback removes an enhanced CameraEffect before its close. */
class FallbackPreviewRenderer(
    private val primary: PreviewFilterRenderer,
    private val fallback: PreviewFilterRenderer,
    private val onFallback: (Throwable) -> Unit = {},
) : PreviewFilterRenderer {
    private var usingFallback = false
    private var closed = false
    private var latest: FilterRecipe? = null

    override fun apply(recipe: FilterRecipe) {
        check(!closed)
        latest = recipe
        if (usingFallback) { fallback.apply(recipe); return }
        try {
            check(primary.isAvailable()) { "Enhanced preview unavailable" }
            primary.apply(recipe)
        } catch (error: Exception) { fail(error) }
        catch (error: LinkageError) { fail(error) }
    }

    /** Can also be called by an asynchronous Media3 error callback; never retries the primary. */
    fun fail(error: Throwable) {
        if (closed || usingFallback) return
        usingFallback = true
        try { onFallback(error) }
        catch (notificationError: Exception) { recordCleanupError(notificationError) }
        catch (notificationError: LinkageError) { recordCleanupError(notificationError) }
        closePrimary()
        latest?.let { fallback.apply(it) }
    }

    override fun clear() {
        if (closed) return
        latest = null
        if (usingFallback) fallback.clear() else try { primary.clear() }
            catch (error: Exception) { fail(error); fallback.clear() }
            catch (error: LinkageError) { fail(error); fallback.clear() }
    }
    override fun isAvailable(): Boolean = !closed && (if (usingFallback) fallback else primary).isAvailable()
    override fun close() {
        if (closed) return
        closed = true
        try { if (!usingFallback) closePrimary() } finally { fallback.close() }
    }

    private fun closePrimary() {
        try { primary.close() }
        catch (error: Exception) { recordCleanupError(error) }
        catch (error: LinkageError) { recordCleanupError(error) }
    }

    private fun recordCleanupError(error: Throwable) = FilterDiagnostics.event(
        "filter_media3_error", renderer = "enhanced_preview", error = error.javaClass.simpleName)
}
