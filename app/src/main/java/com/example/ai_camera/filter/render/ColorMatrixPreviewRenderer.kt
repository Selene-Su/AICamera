package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import android.graphics.Paint
import android.view.View
import androidx.camera.view.PreviewView
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics

/** Applies the recipe's sRGB color matrix to the compatible preview. */
class ColorMatrixPreviewRenderer(preview: PreviewView) : PreviewFilterRenderer {
    private var view: PreviewView? = preview
    private val paint = Paint()
    private var applied: FilterRecipe? = null

    override fun apply(recipe: FilterRecipe) {
        val target = checkNotNull(view) { "Preview renderer is closed" }
        if (applied == recipe) return
        val started = System.nanoTime()
        FilterDiagnostics.event("filter_preview_apply_start", recipe, renderer = "color_matrix")
        if (recipe.isNoOp) {
            clear()
        } else {
            paint.colorFilter = SrgbMatrixFilter.colorFilter(recipe)
            target.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
            target.setLayerPaint(paint)
        }
        applied = recipe
        FilterDiagnostics.event("filter_preview_apply_end", recipe, renderer = "color_matrix",
            durationNs = System.nanoTime() - started)
    }

    override fun clear() {
        paint.colorFilter = null
        view?.setLayerType(View.LAYER_TYPE_NONE, null)
        view?.setLayerPaint(null)
        applied = null
    }

    override fun isAvailable(): Boolean = view != null

    override fun close() {
        clear()
        view = null
    }

    companion object {
        /** Same filter as the live PreviewView layer, applied to a fixed sRGB frame for preview cards. */
        fun renderOffscreen(input: Bitmap, recipe: FilterRecipe): Bitmap =
            SrgbMatrixFilter.render(input, recipe, inPlace = false)
    }
}
