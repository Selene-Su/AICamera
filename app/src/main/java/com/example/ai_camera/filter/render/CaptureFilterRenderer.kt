package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import com.example.ai_camera.filter.FilterRecipe

/** Executes on the serial photo executor. The caller owns input and returned Bitmap. */
interface CaptureFilterRenderer {
    /** A no-op may return input itself; callers must avoid recycling it twice. */
    fun render(input: Bitmap, recipe: FilterRecipe): Bitmap
    /** Saving owns its decoded copy and permits in-place work at the selected photo resolution. */
    fun renderOwned(input: Bitmap, recipe: FilterRecipe): Bitmap = render(input, recipe)
}
