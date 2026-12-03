package com.example.ai_camera.camera

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.test.AndroidTestCase
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import com.example.ai_camera.ai.CameraFrameAnalyzer
import com.example.ai_camera.tracking.GrayFrame
import java.nio.ByteBuffer

@Suppress("DEPRECATION")
class ViewportCropInstrumentedTest : AndroidTestCase() {
    fun testDetectionAndTrackingShareTheRotatedCroppedFinder() {
        val detector = CameraFrameAnalyzer(context, {}, {})
        try {
            // Neither crop starts at the buffer origin. The plane also includes row padding.
            for (crop in listOf(Rect(1, 1, 4, 4), Rect(1, 1, 5, 3))) {
                for (rotation in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
                    val image = croppedFrame(crop, rotation)
                    val detached = DetachedRgbaImage.copyFrom(image, 1L)
                    val gray = GrayFrame.copyFrom(detached, mirror, 0L, 1, 1L)
                    val bitmap = detector.uprightBitmap(detached, mirror)
                    try {
                        val swap = rotation == 90 || rotation == 270
                        assertEquals(if (swap) crop.height() else crop.width(), bitmap.width)
                        assertEquals(if (swap) crop.width() else crop.height(), bitmap.height)
                        assertEquals(bitmap.width, gray.width)
                        assertEquals(bitmap.height, gray.height)
                        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                            val u = if (mirror) bitmap.width - 1 - x else x
                            val (sx, sy) = when (rotation) {
                                90 -> y to (crop.height() - 1 - u)
                                180 -> (crop.width() - 1 - u) to (crop.height() - 1 - y)
                                270 -> (crop.width() - 1 - y) to u
                                else -> u to y
                            }
                            val expected = (crop.top + sy) * 16 + crop.left + sx
                            assertEquals(expected, Color.green(bitmap.getPixel(x, y)))
                            assertEquals(expected, gray.pixels[y * gray.width + x].toInt() and 255)
                        }
                    } finally { bitmap.recycle() }
                }
            }
        } finally { detector.close() }
    }

    fun testRawFilmThumbnailMatchesAnalysisCropAndRotation() {
        val crop = Rect(1, 1, 5, 3)
        for (degrees in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val raw = croppedFrame(crop, degrees, pixelStride = 5, start = 3)
            val thumb = RawFilmThumbnail.copyFrom(raw, mirror)
            try {
                val upright = degrees == 0 || degrees == 180
                assertEquals(if (upright) crop.width() else crop.height(), thumb.width)
                assertEquals(if (upright) crop.height() else crop.width(), thumb.height)
                for (y in 0 until thumb.height) for (x in 0 until thumb.width) {
                    val u = if (mirror) thumb.width - 1 - x else x
                    val (sx, sy) = when (degrees) {
                        90 -> y to (crop.height() - 1 - u)
                        180 -> (crop.width() - 1 - u) to (crop.height() - 1 - y)
                        270 -> (crop.width() - 1 - y) to u
                        else -> u to y
                    }
                    val expected = (crop.top + sy) * 16 + crop.left + sx
                    assertEquals(expected, Color.green(thumb.getPixel(x, y)))
                }
            } finally { thumb.recycle(); raw.close() }
        }
    }

    fun testDownsampleAveragesTheUprightCropWithPaddingAndMirror() {
        val crop = Rect(1, 0, 5, 4)
        for (degrees in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val raw = croppedFrame(crop, degrees, pixelStride = 5, start = 3)
            try {
                val gray = GrayFrame.copyFrom(raw, mirror, 0L, 1, 1L, targetWidth = 2)
                assertEquals(2, gray.width)
                assertEquals(2, gray.height)
                fun sourceValue(u: Int, v: Int): Int {
                    val (sx, sy) = when (degrees) {
                        90 -> v to (3 - u)
                        180 -> (3 - u) to (3 - v)
                        270 -> (3 - v) to u
                        else -> u to v
                    }
                    return (crop.top + sy) * 16 + crop.left + sx
                }
                for (y in 0..1) for (x in 0..1) {
                    val left = 2 * if (mirror) 1 - x else x
                    val top = 2 * y
                    // A 2×2 footprint contributes its four corners; its center floors to (1,1).
                    val sum = sourceValue(left, top) + sourceValue(left + 1, top) +
                        sourceValue(left, top + 1) + 2 * sourceValue(left + 1, top + 1)
                    assertEquals((sum + 2) / 5, gray.pixels[y * 2 + x].toInt() and 255)
                }
            } finally { raw.close() }
        }
    }

    @android.annotation.SuppressLint("RestrictedApi")
    private fun croppedFrame(crop: Rect, rotation: Int = 90, pixelStride: Int = 4, start: Int = 0): ImageProxy {
        val info = object : ImageInfo {
            override fun getTimestamp() = 12345L
            override fun getRotationDegrees() = rotation
            override fun getSensorToBufferTransformMatrix() = Matrix()
            override fun getTagBundle() = androidx.camera.core.impl.TagBundle.emptyBundle()
            override fun populateExifData(builder: androidx.camera.core.impl.utils.ExifData.Builder) = Unit
        }
        val stride = 32
        val data = ByteBuffer.allocate(start + 4 * stride)
        for (y in 0 until 4) for (x in 0 until 6) {
            val offset = start + stride * y + x * pixelStride
            val value = (y * 16 + x).toByte()
            repeat(3) { data.put(offset + it, value) }
            data.put(offset + 3, -1)
        }
        data.position(start)
        val plane = object : ImageProxy.PlaneProxy {
            override fun getBuffer() = data.duplicate()
            override fun getRowStride() = stride
            override fun getPixelStride() = pixelStride
        }
        return object : ImageProxy {
            override fun getWidth() = 6
            override fun getHeight() = 4
            override fun getImageInfo() = info
            override fun getFormat() = PixelFormat.RGBA_8888
            override fun getCropRect() = Rect(crop)
            override fun setCropRect(rect: Rect?) = Unit
            override fun getPlanes() = arrayOf<ImageProxy.PlaneProxy>(plane)
            @androidx.camera.core.ExperimentalGetImage
            override fun getImage(): android.media.Image? = null
            override fun close() = Unit
        }
    }
}
