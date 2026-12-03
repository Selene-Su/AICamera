package com.example.ai_camera.review

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.exifinterface.media.ExifInterface

internal fun loadVideoThumbnail(context: Context, uri: Uri, maxEdge: Int = 128): Bitmap? {
    if (Build.VERSION.SDK_INT >= 29) {
        return context.contentResolver.loadThumbnail(uri, Size(maxEdge, maxEdge), null)
    }
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(context, uri)
        val frame = reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        val scale = minOf(1f, maxEdge.toFloat() / maxOf(frame.width, frame.height))
        return Bitmap.createScaledBitmap(frame, maxOf(1, (frame.width * scale).toInt()),
            maxOf(1, (frame.height * scale).toInt()), true).also { if (it !== frame) frame.recycle() }
    } finally {
        reader.release()
    }
}

/** Read only a thumbnail of the published JPEG, including its EXIF rotation on legacy devices. */
internal fun loadShotThumbnail(context: Context, uri: Uri, maxEdge: Int = 128, srgb: Boolean = false): Bitmap? {
    val resolver = context.contentResolver
    if (android.os.Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (srgb) decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val scale = maxOf(info.size.width, info.size.height) / maxEdge.toFloat()
            if (scale > 1f) decoder.setTargetSize((info.size.width / scale).toInt().coerceAtLeast(1),
                (info.size.height / scale).toInt().coerceAtLeast(1))
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: Unit
    if (options.outWidth < 1 || options.outHeight < 1) return null
    options.inJustDecodeBounds = false
    var sample = 1
    while (maxOf(options.outWidth, options.outHeight) / sample > maxEdge * 2) sample *= 2
    options.inSampleSize = sample
    if (srgb && android.os.Build.VERSION.SDK_INT >= 26) options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    val matrix = resolver.openInputStream(uri)?.use { stream ->
        val exif = ExifInterface(stream)
        Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
        }
    } ?: return bitmap
    if (matrix.isIdentity) return bitmap
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
        if (it !== bitmap) bitmap.recycle()
    }
}
