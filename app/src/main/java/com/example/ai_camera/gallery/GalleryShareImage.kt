package com.example.ai_camera.gallery

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.ai_camera.review.loadShotThumbnail
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.roundToInt

/** Export just the oriented, sRGB still pixels. Motion trailers and original metadata stay in the album. */
internal object GalleryShareImage {
    private const val MAX_EDGE = 1600
    private const val MAX_BYTES = 2 * 1024 * 1024

    fun prepare(context: Context, sourceUri: Uri, destinationFile: File) {
        val decoded = loadShotThumbnail(context, sourceUri, MAX_EDGE, srgb = true)
            ?: throw FileNotFoundException("所选成片已不可读，请返回回看重新选择")
        val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(decoded.width, decoded.height))
        val still = if (scale == 1f) decoded else try {
            Bitmap.createScaledBitmap(decoded, (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1), true)
        } finally { decoded.recycle() }
        try {
            val parent = checkNotNull(destinationFile.absoluteFile.parentFile)
            check(parent.isDirectory || parent.mkdirs() || parent.isDirectory)
            val temporary = File.createTempFile("share-", ".jpg", parent)
            try {
                for (quality in intArrayOf(90, 80, 65, 50)) {
                    val encoded = temporary.outputStream().use { still.compress(Bitmap.CompressFormat.JPEG, quality, it) }
                    if (!encoded) throw IOException("分享图编码失败")
                    if (temporary.length() in 1L..MAX_BYTES.toLong()) {
                        if (!temporary.renameTo(destinationFile)) throw IOException("无法保存分享图")
                        return
                    }
                }
                throw IOException("分享图超过 2 MiB")
            } finally { temporary.delete() }
        } finally { still.recycle() }
    }
}
