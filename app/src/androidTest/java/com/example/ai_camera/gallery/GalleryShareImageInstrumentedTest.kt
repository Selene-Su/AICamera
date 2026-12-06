package com.example.ai_camera.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.test.InstrumentationTestCase
import androidx.exifinterface.media.ExifInterface
import java.io.File

@Suppress("DEPRECATION")
class GalleryShareImageInstrumentedTest : InstrumentationTestCase() {
    fun testShareContainsUprightStillWithoutSourceMetadataOrMotionTrailer() {
        val context = instrumentation.targetContext
        val folder = File.createTempFile("upload-test", ".tmp", context.cacheDir)
        check(folder.delete() && folder.mkdir())
        val source = File(folder, "private.jpeg")
        val output = File(folder, "preview.jpg")
        val bitmap = Bitmap.createBitmap(1800, 900, Bitmap.Config.ARGB_8888)
        val trailer = "private-motion-trailer-abcdef".toByteArray()
        try {
            bitmap.eraseColor(Color.BLUE)
            android.graphics.Canvas(bitmap).drawRect(0f, 0f, 900f, 900f, android.graphics.Paint().apply { color = Color.RED })
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 93, it)) }
            ExifInterface(source).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_MODEL, "Private camera")
                setLatLong(31.23, 121.47)
                saveAttributes()
            }
            source.appendBytes(trailer)
            val before = source.readBytes()
            GalleryShareImage.prepare(context, Uri.fromFile(source), output)
            assertTrue(before.contentEquals(source.readBytes()))
            val result = checkNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(800, result.width)
                assertEquals(1600, result.height)
                assertTrue(Color.red(result.getPixel(400, 400)) > 230)
                assertTrue(Color.blue(result.getPixel(400, 1200)) > 230)
            } finally { result.recycle() }
            val exif = ExifInterface(output)
            assertNull(exif.latLong)
            assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
            assertTrue(output.length() in 1L..2L * 1024 * 1024)
            val bytes = output.readBytes()
            assertEquals(0xff.toByte(), bytes[bytes.lastIndex - 1])
            assertEquals(0xd9.toByte(), bytes.last())
            assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(trailer.toString(Charsets.US_ASCII)))
            source.delete()
            assertTrue(runCatching { GalleryShareImage.prepare(context, Uri.fromFile(source), File(folder, "missing.jpg")) }.isFailure)
            assertEquals(listOf(output.name), folder.listFiles()!!.map { it.name })
        } finally {
            bitmap.recycle()
            folder.deleteRecursively()
        }
    }
}
