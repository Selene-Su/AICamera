package com.example.ai_camera.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/** Independent finishing adjustment shared by the live image and the saved styled copy. */
data class PhotoLook(val classic: Boolean = false, val beauty: Int = 0) {
    init { require(beauty in 0..100) }
    val isOriginal get() = !classic && beauty == 0

    fun colorFilter(): ColorMatrixColorFilter {
        val saturation = (if (classic) .82f else 1f) * (1f - beauty * .001f)
        val contrast = if (classic) 1.07f else 1f
        val brightness = 1f + beauty * .0003f
        val gain = contrast * brightness
        val lift = 127.5f * (1f - contrast)
        val matrix = ColorMatrix().apply {
            setSaturation(saturation)
            postConcat(ColorMatrix(floatArrayOf(
                gain, 0f, 0f, 0f, lift,
                0f, gain, 0f, 0f, lift,
                0f, 0f, gain, 0f, lift,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
        return ColorMatrixColorFilter(matrix)
    }

    fun apply(input: Bitmap): Bitmap {
        if (isOriginal) return input
        return Bitmap.createBitmap(input.width, input.height, Bitmap.Config.ARGB_8888).also {
            val paint = Paint().apply { colorFilter = this@PhotoLook.colorFilter() }
            Canvas(it).drawBitmap(input, 0f, 0f, paint)
        }
    }
}
