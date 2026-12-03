package com.example.ai_camera.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import androidx.camera.core.ImageProxy
import kotlin.math.roundToInt

/** Small unfiltered view of the CameraX viewport, independent of the display effect in use. */
object RawFilmThumbnail {
    private const val MAX_EDGE = 256

    /** The caller owns the returned bitmap and retains ownership of the camera image. */
    fun copyFrom(image: ImageProxy, mirror: Boolean, maxEdge: Int = MAX_EDGE): Bitmap {
        require(image.format == PixelFormat.RGBA_8888)
        val crop = image.cropRect
        require(crop.width() > 0 && crop.height() > 0)
        val scale = minOf(1f, maxEdge.toFloat() / maxOf(crop.width(), crop.height()))
        val width = (crop.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (crop.height() * scale).roundToInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        val plane = image.planes.first()
        val source = plane.buffer.duplicate()
        val base = source.position() + crop.top * plane.rowStride + crop.left * plane.pixelStride
        val pixelStride = plane.pixelStride
        for (y in 0 until height) {
            val row = base + (y * crop.height() / height) * plane.rowStride
            for (x in 0 until width) {
                val offset = row + (x * crop.width() / width) * pixelStride
                pixels[y * width + x] = Color.rgb(
                    source.get(offset).toInt() and 255,
                    source.get(offset + 1).toInt() and 255,
                    source.get(offset + 2).toInt() and 255,
                )
            }
        }
        val sourceBitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val rotation = image.imageInfo.rotationDegrees
        if (rotation == 0 && !mirror) return sourceBitmap
        val transform = Matrix().apply {
            setRotate(rotation.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        return try {
            Bitmap.createBitmap(sourceBitmap, 0, 0, width, height, transform, false)
        } finally {
            sourceBitmap.recycle()
        }
    }
}
