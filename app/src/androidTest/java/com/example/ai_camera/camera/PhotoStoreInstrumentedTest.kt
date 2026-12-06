package com.example.ai_camera.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.test.AndroidTestCase
import androidx.exifinterface.media.ExifInterface
import com.example.ai_camera.review.loadShotThumbnail
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.CaptureFilterRenderer
import java.io.File
import java.io.IOException

/** Uses platform instrumentation; these tests are compiled offline and run only on a device/emulator. */
@Suppress("DEPRECATION")
class PhotoStoreInstrumentedTest : AndroidTestCase() {
    private val outputs = mutableListOf<Uri>()
    private val inputs = mutableListOf<File>()

    override fun tearDown() {
        outputs.forEach { uri ->
            ShotRecords(context).remove(uri)
            if (uri.scheme == "file") File(checkNotNull(uri.path)).delete()
            else context.contentResolver.delete(uri, null, null)
        }
        inputs.forEach { it.delete() }
        super.tearDown()
    }

    fun testNaturalCopiesExactOriginalBytesWithoutRendering() {
        val input = jpeg(ExifInterface.ORIENTATION_ROTATE_90)
        val store = PhotoStore(context, object : CaptureFilterRenderer {
            override fun render(input: Bitmap, recipe: FilterRecipe): Bitmap = error("Natural must not decode/render")
        })
        val result = store.save(input, FilterCatalog.recipe(FilterPresetId.NATURAL))
        track(result)
        assertTrue(result.originalSaved)
        assertFalse(result.filteredSaved)
        assertTrue(input.readBytes().contentEquals(bytes(checkNotNull(result.originalUri))))
    }

    fun testManualPaletteOnNaturalIsPublishedAndCanBeRestored() {
        val input = jpeg(ExifInterface.ORIENTATION_NORMAL)
        val source = checkNotNull(BitmapFactory.decodeFile(input.path))
        val neutral = LookCatalog.recipe(FilterPresetId.NATURAL)
        val manual = neutral.copy(paletteX = 0f, paletteY = .35f, intensity = 1f)
        val store = PhotoStore(context)
        val result = store.save(input, manual, format = PhotoFormat.JPEG)
        track(result)
        val original = checkNotNull(result.originalUri)
        val styled = checkNotNull(result.filteredUri)
        val records = ShotRecords(context)
        val actual = checkNotNull(context.contentResolver.openInputStream(styled).use { BitmapFactory.decodeStream(it) })
        try {
            assertTrue(input.readBytes().contentEquals(bytes(original)))
            val gray = actual.getPixel(3, 4)
            assertTrue(kotlin.math.abs(Color.red(gray) - Color.blue(gray)) <= 2)
            assertTrue(Color.red(gray) > Color.red(source.getPixel(3, 4)) + 10)
            val record = checkNotNull(records.read(styled))
            assertEquals(original.toString(), record.getString("original_uri"))
            assertEquals(manual, record.getJSONObject("recipe").nativeRecipe())
            assertEquals(manual, checkNotNull(records.read(original)).getJSONObject("shutter_recipe").nativeRecipe())
            assertEquals(neutral, neutral.toShotRecipe().nativeRecipe())
        } finally {
            actual.recycle()
            source.recycle()
        }
    }

    fun testReviewPngIsOneNewFullSizeCopyAndOriginalIsUntouched() {
        val input = jpeg(ExifInterface.ORIENTATION_ROTATE_90)
        val store = PhotoStore(context)
        val original = checkNotNull(store.save(input, FilterCatalog.recipe(FilterPresetId.NATURAL)).originalUri)
        outputs.add(original)
        val before = if (Build.VERSION.SDK_INT >= 29) galleryIds() else emptySet()
        val recipe = FilterCatalog.recipe(FilterPresetId.MONO, 1f)
        val copy = store.saveReviewCopy(original, recipe, false, PhotoLook(), PhotoFormat.PNG)
        outputs.add(copy)
        assertTrue(input.readBytes().contentEquals(bytes(original)))
        assertTrue(bytes(copy).take(4) == listOf(0x89.toByte(), 0x50.toByte(), 0x4e.toByte(), 0x47.toByte()))
        if (Build.VERSION.SDK_INT >= 29) assertEquals(1, (galleryIds() - before).size)
        val pixels = checkNotNull(context.contentResolver.openInputStream(copy).use { BitmapFactory.decodeStream(it) })
        val preview = store.renderReview(checkNotNull(loadShotThumbnail(context, original, 128)),
            recipe, PhotoLook(), false)
        try {
            assertEquals(8, pixels.width)
            assertEquals(12, pixels.height)
            val color = pixels.getPixel(4, 6)
            assertEquals(android.graphics.Color.red(color), android.graphics.Color.blue(color))
            assertEquals(color, preview.getPixel(4, 6))
        } finally { pixels.recycle(); preview.recycle() }
    }

    fun testTwoEntriesPreserveOriginalAndResetFilteredExif() {
        val input = jpeg(ExifInterface.ORIENTATION_ROTATE_90)
        val result = PhotoStore(context).save(input, FilterCatalog.recipe(FilterPresetId.WARM_LIGHT))
        track(result)
        assertTrue(result.originalSaved)
        assertTrue(result.filteredSaved)
        assertTrue(input.readBytes().contentEquals(bytes(checkNotNull(result.originalUri))))
        val derivative = checkNotNull(result.filteredUri)
        val pixels = context.contentResolver.openInputStream(derivative).use { BitmapFactory.decodeStream(it) }
        try {
            assertEquals(8, checkNotNull(pixels).width)
            assertEquals(12, pixels.height)
        } finally { pixels?.recycle() }
        context.contentResolver.openInputStream(derivative).use { stream ->
            val exif = ExifInterface(checkNotNull(stream))
            assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            assertEquals("Test camera", exif.getAttribute(ExifInterface.TAG_MODEL))
            assertEquals(8, exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0))
            assertEquals(12, exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0))
            assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        }
        if (Build.VERSION.SDK_INT >= 29) {
            outputs.forEach { uri ->
            ShotRecords(context).remove(uri)
                context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.IS_PENDING), null, null, null).use { cursor ->
                    assertTrue(checkNotNull(cursor).moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }
            }
        }
    }

    fun testPngAndWatermarkKeepOriginalJpegAndRecordUprightPngDimensions() {
        val input = jpeg(ExifInterface.ORIENTATION_ROTATE_90)
        val result = PhotoStore(context).save(input, FilterCatalog.recipe(FilterPresetId.NATURAL),
            watermark = true, format = PhotoFormat.PNG)
        track(result)
        assertTrue(result.filteredSaved)
        assertTrue(bytes(checkNotNull(result.originalUri)).contentEquals(input.readBytes()))
        val png = bytes(checkNotNull(result.preferredUri))
        assertTrue(png.copyOf(8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
        val exif = ExifInterface(png.inputStream())
        assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals("Test camera", exif.getAttribute(ExifInterface.TAG_MODEL))
        val pixels = BitmapFactory.decodeByteArray(png, 0, png.size)
        try {
            assertEquals(8, pixels.width)
            assertEquals(12, pixels.height)
        } finally { pixels.recycle() }
    }

    fun testStyledPhotosKeepTheSelectedResolutionPastTheOldThumbnailLimit() {
        val input = File.createTempFile("large-capture-", ".jpg", context.cacheDir).also { inputs.add(it) }
        val bitmap = Bitmap.createBitmap(2688, 96, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.GRAY)
            input.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally { bitmap.recycle() }
        val result = PhotoStore(context).save(input, FilterCatalog.recipe(FilterPresetId.POSITIVE_FILM))
        track(result)
        assertTrue(result.filteredSaved)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(checkNotNull(result.filteredUri)).use { BitmapFactory.decodeStream(it, null, bounds) }
        assertEquals(2688, bounds.outWidth)
        assertEquals(96, bounds.outHeight)
    }

    fun testFilterExceptionRetainsOriginalAndRemovesTemporaryDerivative() {
        val input = jpeg(ExifInterface.ORIENTATION_NORMAL)
        val before = temporaryFilters()
        val result = PhotoStore(context, object : CaptureFilterRenderer {
            override fun render(input: Bitmap, recipe: FilterRecipe): Bitmap = throw IOException("Injected renderer failure")
        }).save(input, FilterCatalog.recipe(FilterPresetId.MONO))
        track(result)
        assertTrue(result.originalSaved)
        assertFalse(result.filteredSaved)
        assertEquals(PhotoSaveWarning.FILTER_FAILED, result.warning)
        assertTrue(input.readBytes().contentEquals(bytes(checkNotNull(result.originalUri))))
        assertEquals(before, temporaryFilters())
    }

    fun testAllExifOrientationsRotateOrMirrorPixelsExactlyOnce() {
        val expectedCorners = arrayOf(
            intArrayOf(0, 1, 2, 3), intArrayOf(1, 0, 3, 2),
            intArrayOf(3, 2, 1, 0), intArrayOf(2, 3, 0, 1),
            intArrayOf(0, 2, 1, 3), intArrayOf(2, 0, 3, 1),
            intArrayOf(3, 1, 2, 0), intArrayOf(1, 3, 0, 2),
        )
        val colors = intArrayOf(android.graphics.Color.RED, android.graphics.Color.GREEN,
            android.graphics.Color.BLUE, android.graphics.Color.YELLOW)
        for (orientation in 1..8) {
            val input = File.createTempFile("test-orientation-", ".jpg", context.cacheDir).also { inputs.add(it) }
            val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(bitmap)
                val paint = android.graphics.Paint()
                for (quadrant in 0..3) {
                    paint.color = colors[quadrant]
                    val left = if (quadrant % 2 == 0) 0f else 40f
                    val top = if (quadrant < 2) 0f else 20f
                    canvas.drawRect(left, top, left + 40f, top + 20f, paint)
                }
                input.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            } finally { bitmap.recycle() }
            ExifInterface(input).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            val result = PhotoStore(context).save(input, FilterCatalog.recipe(FilterPresetId.MONO, 0f))
            track(result)
            assertTrue(result.filteredSaved)
            val derivative = checkNotNull(result.filteredUri)
            val output = checkNotNull(context.contentResolver.openInputStream(derivative).use { BitmapFactory.decodeStream(it) })
            try {
                assertEquals(if (orientation >= 5) 40 else 80, output.width)
                assertEquals(if (orientation >= 5) 80 else 40, output.height)
                val x = intArrayOf(output.width / 4, output.width * 3 / 4)
                val y = intArrayOf(output.height / 4, output.height * 3 / 4)
                for (quadrant in 0..3) {
                    val actual = output.getPixel(x[quadrant % 2], y[quadrant / 2])
                    val expected = colors[expectedCorners[orientation - 1][quadrant]]
                    assertTrue("Orientation $orientation quadrant $quadrant red channel", kotlin.math.abs(android.graphics.Color.red(actual) - android.graphics.Color.red(expected)) <= 15)
                    assertTrue("Orientation $orientation quadrant $quadrant green channel", kotlin.math.abs(android.graphics.Color.green(actual) - android.graphics.Color.green(expected)) <= 15)
                    assertTrue("Orientation $orientation quadrant $quadrant blue channel", kotlin.math.abs(android.graphics.Color.blue(actual) - android.graphics.Color.blue(expected)) <= 15)
                }
            } finally { output.recycle() }
            context.contentResolver.openInputStream(derivative).use { stream ->
                assertEquals(1, ExifInterface(checkNotNull(stream)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            }
        }
    }

    fun testFailedMediaStoreWriteDeletesItsPendingEntry() {
        if (Build.VERSION.SDK_INT < 29) return
        val before = galleryIds()
        val empty = File.createTempFile("empty-capture-", ".jpg", context.cacheDir).also { inputs.add(it) }
        val result = PhotoStore(context).save(empty, FilterCatalog.recipe(FilterPresetId.NATURAL))
        assertFalse(result.originalSaved)
        assertNotNull(result.error)
        assertEquals(before, galleryIds())
    }

    fun testManifestAllowsCloudRecommendations() {
        val info = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
        assertTrue(info.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true)
    }

    private fun galleryIds(): Set<Long> {
        val ids = mutableSetOf<Long>()
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID), "${MediaStore.Images.Media.RELATIVE_PATH} = ?",
            arrayOf("Pictures/AICamera/"), null).use { cursor ->
            while (cursor != null && cursor.moveToNext()) ids.add(cursor.getLong(0))
        }
        return ids
    }

    private fun temporaryFilters() = context.cacheDir.listFiles()?.filter { it.name.startsWith("filter-") }?.map { it.name }?.toSet().orEmpty()

    private fun bytes(uri: Uri): ByteArray = context.contentResolver.openInputStream(uri).use { checkNotNull(it).readBytes() }

    private fun track(result: PhotoSaveResult<Uri>) {
        result.originalUri?.let { outputs.add(it) }
        result.filteredUri?.let { outputs.add(it) }
    }

    private fun jpeg(orientation: Int): File {
        val file = File.createTempFile("test-capture-", ".jpg", context.cacheDir).also { inputs.add(it) }
        val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.rgb(120, 140, 180))
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            setAttribute(ExifInterface.TAG_MODEL, "Test camera")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:15 12:00:00")
            saveAttributes()
        }
        return file
    }
}
