package com.example.ai_camera.filter.render

import android.content.Context
import androidx.annotation.MainThread
import androidx.camera.view.PreviewView
import androidx.camera.core.CameraEffect
import androidx.camera.media3.effect.Media3Effect
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.media3.common.util.UnstableApi
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics

/** GPU LUT adapter with explicit linear BT.709 <-> encoded-sRGB conversion. */
@androidx.annotation.OptIn(UnstableApi::class)
@MainThread
class Media3PreviewRenderer(context: Context, preview: PreviewView, private val onFailure: (Throwable) -> Unit) : PreviewFilterRenderer {
    private var closed = false
    private var failed = false
    private val resolver = FilterLutResolver(LutRepository(context.applicationContext.assets))
    private val lutEffect = GpuLutRenderer()
    private val matrixPreview = ColorMatrixPreviewRenderer(preview)
    private val identity = LutCube.identity(16)
    private var effectAttached = false
    private var applied: FilterRecipe? = null
    private val effect = Media3Effect(context.applicationContext, CameraEffect.PREVIEW,
        ContextCompat.getMainExecutor(context), Consumer { error -> fail(error) })

    val cameraEffect: CameraEffect get() = effect

    override fun apply(recipe: FilterRecipe) {
        check(isAvailable()) { "Media3 preview renderer is unavailable" }
        if (applied == recipe) return
        try {
            if (recipe.useColorMatrix) {
                lutEffect.setLut(identity)
                matrixPreview.apply(recipe)
            } else {
                if (applied?.useColorMatrix == true) matrixPreview.clear()
                lutEffect.setLut(resolver.resolve(recipe))
            }
            // Keep one GL processor alive across recipe/strength changes; only its tiny LUT changes.
            if (!effectAttached) {
                effect.setEffects(listOf(lutEffect))
                effectAttached = true
            }
            applied = recipe.copy()
        } catch (error: Exception) { fail(error); throw error }
        catch (error: LinkageError) { fail(error); throw error }
    }

    override fun clear() {
        if (!isAvailable()) return
        try {
            matrixPreview.clear()
            lutEffect.setLut(identity)
            applied = null
        }
        catch (error: Exception) { fail(error); throw error }
        catch (error: LinkageError) { fail(error); throw error }
    }
    override fun isAvailable(): Boolean = !closed && !failed

    private fun fail(error: Throwable) {
        if (closed || failed) return
        failed = true
        // The owner unbinds this CameraEffect before closing and rebinding the basic renderer.
        onFailure(error)
    }

    override fun close() {
        if (closed) return
        closed = true
        // A broken/partially initialized adapter must not interrupt the owner's basic rebind.
        // Never call onFailure from close: the owner is already detaching this effect.
        try { effect.close() }
        catch (error: Exception) { recordCloseError(error) }
        catch (error: LinkageError) { recordCloseError(error) }
        finally { matrixPreview.close(); resolver.close() }
    }

    private fun recordCloseError(error: Throwable) = FilterDiagnostics.event(
        "filter_media3_error", renderer = "gpu_lut_srgb", error = error.javaClass.simpleName)
}
