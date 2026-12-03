package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Build
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterRecipe

/** Uses the same Android color filter for PreviewView, trial bitmaps and full-resolution photos. */
internal object SrgbMatrixFilter {
    fun colorFilter(recipe: FilterRecipe) = ColorMatrixColorFilter(FilterCatalog.matrix(recipe))

    fun render(input: Bitmap, recipe: FilterRecipe, inPlace: Boolean): Bitmap {
        // CameraX frames and full-resolution SDR decode normally take the zero-copy path.
        // Convert tagged wide-gamut/HDR frames into an SDR destination before applying a matrix.
        val normalized = normalize(input)
        if (recipe.isNoOp) return normalized
        return try {
            draw(normalized, recipe, inPlace || normalized !== input)
        } catch (error: Throwable) {
            if (normalized !== input) normalized.recycle()
            throw error
        }
    }

    fun normalize(input: Bitmap): Bitmap {
        val hardware = Build.VERSION.SDK_INT >= 26 && input.config == Bitmap.Config.HARDWARE
        val wide = Build.VERSION.SDK_INT >= 26 && input.colorSpace?.isSrgb == false
        val gainmap = Build.VERSION.SDK_INT >= 34 && input.hasGainmap()
        if (input.config == Bitmap.Config.ARGB_8888 && !wide && !gainmap) return input
        val readable = if (hardware) checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false)) else input
        return try {
            val srgb = outputBitmap(input)
            try {
                val bounds = Rect(0, 0, input.width, input.height)
                Canvas(srgb).drawBitmap(readable, bounds, bounds, null)
                srgb
            } catch (error: Throwable) {
                srgb.recycle()
                throw error
            }
        } finally { if (readable !== input) readable.recycle() }
    }

    // A decoded JPEG is marked opaque and may have DENSITY_NONE. New bitmaps otherwise default
    // to translucent and the display density; owned and borrowed renders must describe the same image.
    private fun outputBitmap(input: Bitmap, height: Int = input.height): Bitmap =
        Bitmap.createBitmap(input.width, height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(input.hasAlpha())
            density = input.density
        }

    private fun draw(input: Bitmap, recipe: FilterRecipe, inPlace: Boolean): Bitmap {
        // SRC preserves alpha when copying into a reused stripe or replacing translucent pixels.
        val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        val paint = Paint(replace).apply { colorFilter = colorFilter(recipe) }
        val src = Rect(0, 0, input.width, input.height)
        if (!inPlace || !input.isMutable) {
            val result = outputBitmap(input)
            try { Canvas(result).drawBitmap(input, src, src, paint) }
            catch (error: Throwable) { result.recycle(); throw error }
            return result
        }
        // At capture resolution a full second bitmap can exceed the device's memory limit.
        val stripe = outputBitmap(input, minOf(64, input.height))
        try {
            val temp = Canvas(stripe)
            val result = Canvas(input)
            val dst = Rect(0, 0, stripe.width, stripe.height)
            for (y in 0 until input.height step stripe.height) {
                src.top = y
                src.bottom = minOf(input.height, y + stripe.height)
                dst.bottom = src.height()
                temp.drawBitmap(input, src, dst, paint)
                result.drawBitmap(stripe, dst, src, replace)
            }
        } finally { stripe.recycle() }
        return input
    }
}
