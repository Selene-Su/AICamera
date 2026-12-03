package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterRecipe

/** Uses the same Android color filter for PreviewView, trial bitmaps and full-resolution photos. */
internal object SrgbMatrixFilter {
    fun colorFilter(recipe: FilterRecipe) = ColorMatrixColorFilter(FilterCatalog.matrix(recipe))

    fun render(input: Bitmap, recipe: FilterRecipe, inPlace: Boolean): Bitmap {
        if (recipe.isNoOp) return input
        val paint = Paint().apply { colorFilter = colorFilter(recipe) }
        val src = Rect(0, 0, input.width, input.height)
        if (!inPlace || !input.isMutable) {
            val result = Bitmap.createBitmap(input.width, input.height, Bitmap.Config.ARGB_8888)
            try { Canvas(result).drawBitmap(input, src, src, paint) }
            catch (error: Throwable) { result.recycle(); throw error }
            return result
        }
        // At capture resolution a full second bitmap can exceed the device's memory limit.
        val stripe = Bitmap.createBitmap(input.width, minOf(64, input.height), Bitmap.Config.ARGB_8888)
        try {
            val temp = Canvas(stripe)
            val result = Canvas(input)
            val dst = Rect(0, 0, stripe.width, stripe.height)
            for (y in 0 until input.height step stripe.height) {
                src.top = y
                src.bottom = minOf(input.height, y + stripe.height)
                dst.bottom = src.height()
                temp.drawBitmap(input, src, dst, paint)
                result.drawBitmap(stripe, dst, src, null)
            }
        } finally { stripe.recycle() }
        return input
    }
}
