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
            var dst = 0
            if (rotatedWidth == width) {
                val dx = if (mirror) -stepX else stepX
                val first = if (mirror) origin + (width - 1) * stepX else origin
                for (y in 0 until height) {
                    var at = first + y * stepY
                    for (x in 0 until width) {
                        pixels[dst++] = luma(buffer.getInt(at)).toByte()
                        at += dx
                    }
                }
            } else {
                // Single-pixel decimation aliases rock, foliage and other fine textures during
                // slow pans. Average four outer samples and the center of each source footprint.
                fun columns(phase: Int) = IntArray(width) { x ->
                    val u = if (mirror) width - 1 - x else x
                    samplePosition(u, rotatedWidth, width, phase) * stepX
                }
                val left = columns(1)
                val middle = columns(3)
                val right = columns(5)
                for (y in 0 until height) {
                    val top = origin + samplePosition(y, rotatedHeight, height, 1) * stepY
                    val center = origin + samplePosition(y, rotatedHeight, height, 3) * stepY
                    val bottom = origin + samplePosition(y, rotatedHeight, height, 5) * stepY
                    for (x in 0 until width) {
                        val sum = luma(buffer.getInt(top + left[x])) + luma(buffer.getInt(top + right[x])) +
                            luma(buffer.getInt(bottom + left[x])) + luma(buffer.getInt(bottom + right[x])) +
                            luma(buffer.getInt(center + middle[x]))
                        pixels[dst++] = ((sum + 2) / 5).toByte()
                    }
                }
            }
            return GrayFrame(pixels, width, height, image.imageInfo.timestamp, appUptimeMs, epoch, cameraSessionId, frameId, zoomRatio)
        }

        private fun samplePosition(index: Int, sourceSize: Int, outputSize: Int, phase: Int) =
            ((6L * index + phase) * sourceSize / (6L * outputSize)).toInt()

        private fun luma(rgba: Int): Int {
            val r = rgba and 255
            val g = (rgba ushr 8) and 255
            val b = (rgba ushr 16) and 255
            return (77 * r + 150 * g + 29 * b + 128) shr 8
        }
    }
}
