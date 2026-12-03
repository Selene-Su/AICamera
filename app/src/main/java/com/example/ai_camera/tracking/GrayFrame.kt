package com.example.ai_camera.tracking

import android.graphics.PixelFormat
import androidx.camera.core.ImageProxy
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/** Owned grayscale buffer. Coordinates are the same upright, mirrored viewport as detection. */
data class GrayFrame(val pixels: ByteArray, val width: Int, val height: Int,
                     val sensorTimestampNs: Long, val appUptimeMs: Long, val epoch: Long, val cameraSessionId: Int,
                     val frameId: Long = 0L, val zoomRatio: Float = 1f) {
    init { require(width > 0 && height > 0 && pixels.size == width * height) }

    companion object {
        /** Reads but does not close image. Caller retains ownership of ImageProxy. */
        fun copyFrom(image: ImageProxy, mirror: Boolean, epoch: Long, cameraSessionId: Int,
                     appUptimeMs: Long = android.os.SystemClock.uptimeMillis(),
                     targetWidth: Int = 320, frameId: Long = 0L, zoomRatio: Float = 1f): GrayFrame {
            require(image.format == PixelFormat.RGBA_8888 && targetWidth > 0)
            val crop = image.cropRect
            require(crop.width() > 0 && crop.height() > 0)
            val rotation = image.imageInfo.rotationDegrees
            require(rotation in listOf(0, 90, 180, 270))
            val rotatedWidth = if (rotation == 90 || rotation == 270) crop.height() else crop.width()
            val rotatedHeight = if (rotation == 90 || rotation == 270) crop.width() else crop.height()
            val width = minOf(targetWidth, rotatedWidth)
            val height = max(1, (rotatedHeight.toDouble() * width / rotatedWidth).roundToInt())
            val pixels = ByteArray(width * height)
            val plane = image.planes[0]
            val buffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val originX = if (rotation == 180 || rotation == 270) crop.right - 1 else crop.left
            val originY = if (rotation == 90 || rotation == 180) crop.bottom - 1 else crop.top
            val origin = buffer.position() + originY * rowStride + originX * pixelStride
            // Walk the sensor plane along the upright axes. Compute viewport mapping once per
            // row/column so populating the tap-time history doesn't compete with inference.
            val (stepX, stepY) = when (rotation) {
                90 -> -rowStride to pixelStride
                180 -> -pixelStride to -rowStride
                270 -> rowStride to -pixelStride
                else -> pixelStride to rowStride
            }
            val columns = IntArray(width) { x ->
                val u = if (mirror) width - 1 - x else x
                ((u.toLong() * rotatedWidth / width).toInt()) * stepX
            }
            var dst = 0
            for (y in 0 until height) {
                val row = origin + (y.toLong() * rotatedHeight / height).toInt() * stepY
                for (x in columns.indices) {
                    val rgba = buffer.getInt(row + columns[x])
                    val r = rgba and 255
                    val g = (rgba ushr 8) and 255
                    val b = (rgba ushr 16) and 255
                    pixels[dst++] = ((77 * r + 150 * g + 29 * b + 128) shr 8).toByte()
                }
            }
            return GrayFrame(pixels, width, height, image.imageInfo.timestamp, appUptimeMs, epoch, cameraSessionId, frameId, zoomRatio)
        }
    }
}
