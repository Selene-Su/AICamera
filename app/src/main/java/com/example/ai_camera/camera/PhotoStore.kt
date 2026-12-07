package com.example.ai_camera.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics
import com.example.ai_camera.filter.render.CameraBFilters
import com.example.ai_camera.filter.render.CameraBLook
import com.example.ai_camera.filter.render.CaptureFilterRenderer
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Runs on the serial photo executor. Original JPEG bytes are published before any decoding. */
internal class PhotoStore(
    private val context: Context,
    private val renderer: CaptureFilterRenderer = CpuLutCaptureRenderer(LutRepository(context.assets)),
) {
    private val records = ShotRecords(context)
    val cameraB by lazy { CameraBFilters(context.assets) }

    fun save(source: File, recipe: FilterRecipe, watermark: Boolean = false, look: PhotoLook = PhotoLook(),
             format: PhotoFormat = PhotoFormat.JPEG, motion: File? = null, motionTimeUs: Long = -1,
             geometry: CaptureGeometry = CaptureGeometry()): PhotoSaveResult<Uri> {
        if (geometry.digitalScale <= 1f) return saveViewport(source, recipe, watermark, look, format, motion, motionTimeUs, geometry)
        val cropped = File.createTempFile("zoom-", ".jpg", context.cacheDir)
        return try {
            DigitalZoom.cropJpeg(source, cropped, geometry.digitalScale)
            saveViewport(cropped, recipe, watermark, look, format, motion, motionTimeUs, geometry)
        } finally { cropped.delete() }
    }

    private fun saveViewport(source: File, recipe: FilterRecipe, watermark: Boolean, look: PhotoLook,
                             format: PhotoFormat, motion: File?, motionTimeUs: Long, geometry: CaptureGeometry): PhotoSaveResult<Uri> {
        val started = System.nanoTime()
        val name = "AICamera_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}_${UUID.randomUUID().toString().take(8)}"
        FilterDiagnostics.event("filter_capture_start", recipe, renderer = renderer.javaClass.simpleName)
        val shutter = geometry.toJson()
        val originalRecipe = if (recipe.version == LookCatalog.RECIPE_VERSION) LookCatalog.recipe(FilterPresetId.NATURAL)
            else FilterCatalog.recipe(FilterPresetId.NATURAL, 0f)
        val bypass = recipe.isNoOp &&
            (recipe.presetId == FilterPresetId.NATURAL || recipe.version == LookCatalog.RECIPE_VERSION)
        val result = PhotoSaveTransaction.save(
            original = {
                publishPhoto(source, "${name}_original.jpg", PhotoFormat.JPEG, motion, motionTimeUs) { uri ->
                    ShotRecords.record(uri, shutter, originalRecipe, PhotoLook(), false, PhotoFormat.JPEG)
                        .put("shutter_recipe", recipe.toShotRecipe())
                }.also {
                    FilterDiagnostics.event("filter_original_saved", recipe)
                }
            },
            filtered = if (bypass && !watermark && look.isOriginal && format == PhotoFormat.JPEG) null else ({ original ->
                val temporary = File.createTempFile("filter-", ".${format.extension}", context.cacheDir)
                try {
                    writeFiltered(source, recipe, temporary, watermark, look, format)
                    val suffix = if (watermark) "_watermark" else ""
                    publishPhoto(temporary, "${name}_${recipe.presetId.name.lowercase(Locale.US)}${suffix}.${format.extension}", format, motion, motionTimeUs) {
                        ShotRecords.record(original, shutter, recipe, look, watermark, format)
                    }.also {
                        FilterDiagnostics.event("filter_filtered_saved", recipe)
                    }
                } finally {
                    temporary.delete()
                }
            }),
        )
        FilterDiagnostics.event("filter_capture_end", recipe, renderer = renderer.javaClass.simpleName,
            durationNs = System.nanoTime() - started, fallback = result.isPartialSuccess)
        if (result.error != null) {
            FilterDiagnostics.event("filter_capture_failed", recipe, fallback = result.isPartialSuccess,
                error = result.error.javaClass.simpleName)
        }
        return result
    }

    /** Publish only the chosen variant of an already-saved capture, at its original resolution. */
    fun saveReviewCopy(original: Uri, recipe: FilterRecipe, watermark: Boolean, look: PhotoLook, format: PhotoFormat,
                       sdkLook: CameraBLook? = null, palette: FilterRecipe? = null, displayedFile: Uri? = null): Uri {
        val previous = records.read(original)
        val neutral = previous?.getString("original_uri")?.let(Uri::parse) ?: original
        val geometry = previous?.getJSONObject("capture") ?: CaptureGeometry().toJson()
        val source = File.createTempFile("review-source-", ".jpg", context.cacheDir)
        try {
            checkNotNull(context.contentResolver.openInputStream(displayedFile ?: neutral)).use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            val output = File.createTempFile("review-copy-", ".${format.extension}", context.cacheDir)
            try {
                writeFiltered(source, recipe, output, watermark, look, format, sdkLook, palette, displayedFile != null)
                val style = sdkLook?.lookId ?: recipe.presetId.name.lowercase(Locale.US)
                val name = "AICamera_${UUID.randomUUID()}_${style}.${format.extension}"
                return publish(output, name, format) {
                    ShotRecords.record(neutral, geometry, recipe, look, watermark, format, sdkLook).apply {
                        // A review edit runs over the chosen version, including its existing watermark.
                        palette?.let { put("review_palette", it.toShotRecipe()) }
                    }
                }
            } finally { output.delete() }
        } finally { source.delete() }
    }

    private fun publishPhoto(source: File, name: String, format: PhotoFormat, motion: File?, timeUs: Long,
                             record: (Uri) -> JSONObject): Uri {
        if (motion == null || format != PhotoFormat.JPEG) return publish(source, name, format, record)
        val container = File.createTempFile("moving-still-", ".jpg", context.cacheDir)
        return try {
            MotionPhoto.combine(source, motion, timeUs, container)
            publish(container, name, format, record)
        } finally { container.delete() }
    }

    private fun publish(source: File, name: String, format: PhotoFormat, record: (Uri) -> JSONObject): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToGallery(source, name, format, record)
        else saveToPrivatePictures(source, name, record)

    private fun saveToPrivatePictures(source: File, name: String, record: (Uri) -> JSONObject): Uri {
        // API 24..28 intentionally need no broad storage permission.
        val directory = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            ?: File(context.filesDir, "Pictures"), "AICamera")
        val uri = Uri.fromFile(File(directory, name))
        return records.publish(uri, record(uri)) { AtomicPhotoFilePublisher.publish(source, directory, name) }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToGallery(source: File, name: String, format: PhotoFormat, record: (Uri) -> JSONObject): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/AICamera")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) {
            "Unable to create photo entry"
        }
        try {
            check(source.length() > 0) { "Empty photo source" }
            checkNotNull(resolver.openOutputStream(uri, "w")) { "Unable to open photo output" }.use { output ->
                source.inputStream().use { it.copyTo(output) }
            }
            val finished = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            return records.publish(uri, record(uri)) {
                check(resolver.update(uri, finished, null, null) > 0) { "Unable to publish photo entry" }
            }
        } catch (error: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    private fun writeFiltered(source: File, recipe: FilterRecipe, destination: File, watermark: Boolean,
                              look: PhotoLook, format: PhotoFormat, sdkLook: CameraBLook? = null, palette: FilterRecipe? = null, alreadyStyled: Boolean = false) {
        val decoded = decodeUpright(source)
        val base = if (alreadyStyled) decoded else renderReview(decoded, recipe, look, watermark, sdkLook)
        val image = if (palette == null) base else renderReview(base, palette, PhotoLook(), false)
        try {
            FileOutputStream(destination).use { stream ->
                val encoding = if (format == PhotoFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                check(image.compress(encoding, JPEG_QUALITY, stream)) { "Photo encoding failed" }
                stream.fd.sync()
            }
            ExifMetadataCopier.copyToUpright(source, destination, image.width, image.height)
        } finally { image.recycle() }
    }

    /** Takes ownership of input and returns the styled bitmap, also used by the preview. */
    fun renderReview(input: Bitmap, recipe: FilterRecipe, look: PhotoLook, watermark: Boolean,
                     sdkLook: CameraBLook? = null): Bitmap {
        var image = input
        fun replace(next: Bitmap) {
            if (next !== image) image.recycle()
            image = next
        }
        try {
            replace(if (sdkLook == null) renderer.renderOwned(image, recipe) else cameraB.renderOwned(image, sdkLook))
            replace(look.apply(image))
            if (watermark) {
                if (!image.isMutable) replace(checkNotNull(image.copy(Bitmap.Config.ARGB_8888, true)))
                stamp(image)
            }
            return image
        } catch (error: Throwable) {
            image.recycle()
            throw error
        }
    }

    private fun stamp(image: Bitmap) {
        val shortSide = minOf(image.width, image.height)
        val margin = shortSide * .03f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 255, 255)
            textSize = shortSide * .032f
            textAlign = Paint.Align.RIGHT
            setShadowLayer(textSize * .08f, 0f, textSize * .035f, Color.BLACK)
        }
        Canvas(image).drawText("AICamera", image.width - margin, image.height - margin, paint)
    }

    private fun decodeUpright(source: File): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder applies JPEG EXIF orientation while decoding directly to writable pixels.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        }
        val exif = ExifInterface(source)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val transform = orientationMatrix(orientation)
        val bitmap = checkNotNull(BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        })) { "Captured JPEG cannot be decoded" }
        if (transform.isIdentity) return bitmap
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
        } finally { bitmap.recycle() }
    }

    private fun orientationMatrix(orientation: Int) = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }

    companion object {
        private const val JPEG_QUALITY = 95
    }
}
