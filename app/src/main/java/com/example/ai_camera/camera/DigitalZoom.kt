package com.example.ai_camera.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.roundToInt

internal object DigitalZoom {
    fun crop(bounds: Rect, ratio: Float): Rect {
        val w = (bounds.width() / ratio).roundToInt().coerceIn(1, bounds.width())
        val h = (bounds.height() / ratio).roundToInt().coerceIn(1, bounds.height())
        val x = bounds.left + (bounds.width() - w) / 2
        val y = bounds.top + (bounds.height() - h) / 2
        return Rect(x, y, x + w, y + h)
    }

    @Suppress("DEPRECATION")
    fun cropJpeg(source: File, dest: File, ratio: Float) {
        val decoder = checkNotNull(BitmapRegionDecoder.newInstance(source.path, false))
        val pixels = try {
            val rect = crop(Rect(0, 0, decoder.width, decoder.height), ratio)
            checkNotNull(decoder.decodeRegion(rect, BitmapFactory.Options()))
        } finally { decoder.recycle() }
        try {
            dest.outputStream().use { check(pixels.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            val original = ExifInterface(source)
            val output = ExifInterface(dest)
            for (tag in ExifMetadataCopier.safeTags + ExifInterface.TAG_ORIENTATION) {
                original.getAttribute(tag)?.let { output.setAttribute(tag, it) }
            }
            output.saveAttributes()
        } finally { pixels.recycle() }
    }
}
