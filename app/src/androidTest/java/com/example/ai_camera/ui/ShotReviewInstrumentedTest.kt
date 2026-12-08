package com.example.ai_camera.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.lifecycle.ViewModelProvider
import com.example.ai_camera.ShotReviewActivity
import com.example.ai_camera.review.ShotReviewModel
import com.example.ai_camera.camera.CaptureGeometry
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.ShotRecords
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.gallery.GalleryActivity
import com.example.ai_camera.gallery.GalleryShareImage
import org.json.JSONArray
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

@Suppress("DEPRECATION")
class ShotReviewInstrumentedTest : InstrumentationTestCase() {
    fun testTwoSavedGradesSubmitTheSelectedFileAfterReopen() {
        val context = instrumentation.targetContext
        val source = File.createTempFile("review-versions", ".jpg", context.cacheDir)
        val output = File.createTempFile("review-share", ".jpg", context.cacheDir)
        val uris = mutableListOf<Uri>()
        var review: ShotReviewActivity? = null
        var gallery: GalleryActivity? = null
        try {
            val input = Bitmap.createBitmap(180, 120, Bitmap.Config.ARGB_8888)
            try {
                input.eraseColor(Color.rgb(115, 125, 135))
                source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            } finally { input.recycle() }
            val original = checkNotNull(PhotoStore(context).save(source, LookCatalog.recipe(FilterPresetId.NATURAL)).originalUri)
            uris += original
            val warm = LookCatalog.recipe(FilterPresetId.WARM_LIGHT, 1f, .9f, .8f)
            val cool = LookCatalog.recipe(FilterPresetId.CLEAR, 1f, .1f, .2f)
            val ranks = JSONArray()
            for (recipe in listOf(warm, cool) + LookCatalog.sunnyFilms.map { LookCatalog.recipe(it.presetId) }) {
                ranks.put(recipe.toShotRecipe())
            }
            fun launch(copy: Uri? = null): ShotReviewActivity {
                val intent = Intent(context, ShotReviewActivity::class.java).setData(original).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("rank_recipes", ranks.toString())
                    putExtra("format", "PNG")
                    if (copy != null) {
                        putExtra("captured", copy.toString())
                        putExtra("stored_record", checkNotNull(ShotRecords(context).read(copy)).toString())
                    }
                }
                return instrumentation.startActivitySync(intent) as ShotReviewActivity
            }
            fun click(activity: ShotReviewActivity, text: String) = instrumentation.runOnMainSync {
                assertTrue(all(activity.window.decorView).filterIsInstance<Button>().single { it.text == text }.performClick())
            }
            fun submit(activity: ShotReviewActivity, action: String): Uri {
                // A monitor may observe both create and resume of one activity.
                // Register per tap so the second check cannot consume the earlier window.
                val monitor = instrumentation.addMonitor(GalleryActivity::class.java.name, null, false)
                val opened = try {
                    click(activity, action)
                    checkNotNull(monitor.waitForActivityWithTimeout(5000) as? GalleryActivity)
                } finally { instrumentation.removeMonitor(monitor) }
                gallery = opened
                val file = checkNotNull(opened.intent.data)
                assertEquals("submit", opened.intent.getStringExtra("tab"))
                instrumentation.runOnMainSync { opened.finish() }
                instrumentation.waitForIdleSync()
                gallery = null
                return file
            }
            fun pixel(uri: Uri): Int {
                GalleryShareImage.prepare(context, uri, output)
                val bitmap = checkNotNull(BitmapFactory.decodeFile(output.path))
                return try { bitmap.getPixel(60, 60) } finally { bitmap.recycle() }
            }
            val first = launch()
            review = first
            lateinit var model: ShotReviewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(first)[ShotReviewModel::class.java] }
            waitUi { model.ready }
            val warmKey = model.candidates.single { it.startsWith("warm_soft/") }
            val coolKey = model.candidates.single { it.startsWith("natural_clean/") }
            instrumentation.runOnMainSync { model.select(warmKey) }
            waitUi { model.ready && model.selected == warmKey }
            click(first, "保存副本")
            waitUi { model.selectedUri != null }
            val warmFile = checkNotNull(model.selectedUri).also { uris += it }
            instrumentation.runOnMainSync { model.select(coolKey) }
            waitUi { model.ready && model.selected == coolKey }
            val coolFile = submit(first, "保存并投稿").also { uris += it }
            assertEquals(coolFile, model.lastCopy)
            assertTrue(warmFile != coolFile)
            val warmPixel = pixel(warmFile)
            val coolPixel = pixel(coolFile)
            assertTrue(abs(Color.red(warmPixel) - Color.red(coolPixel)) +
                abs(Color.blue(warmPixel) - Color.blue(coolPixel)) > 8)

            instrumentation.runOnMainSync { first.finish() }
            instrumentation.waitForIdleSync()
            val reopened = launch(coolFile)
            review = reopened
            instrumentation.runOnMainSync { model = ViewModelProvider(reopened)[ShotReviewModel::class.java] }
            waitUi { model.ready && model.selectedUri == coolFile }
            instrumentation.runOnMainSync {
                // A reopened copy loads its frozen catalog plus remembered siblings.
                val choices = model.candidates.toList()
                choices.first { id -> model.select(id); model.selectedUri == warmFile }
            }
            waitUi { model.ready && model.selectedUri == warmFile }
            val savedState = android.os.Bundle()
            instrumentation.runOnMainSync { model.storeState(savedState) }
            assertEquals(warmFile.toString(), savedState.getString("selected_uri"))
            val recreations = instrumentation.addMonitor(ShotReviewActivity::class.java.name, null, false)
            val recreated = try {
                instrumentation.runOnMainSync { reopened.recreate() }
                checkNotNull(recreations.waitForActivityWithTimeout(5000) as? ShotReviewActivity)
            } finally { instrumentation.removeMonitor(recreations) }
            review = recreated
            instrumentation.runOnMainSync { model = ViewModelProvider(recreated)[ShotReviewModel::class.java] }
            waitUi { model.ready && model.selectedUri == warmFile }
            val chosen = submit(recreated, "投稿到主题")
            assertEquals(warmFile, chosen)
            assertEquals(warmPixel, pixel(chosen))
            deleteOutputs(listOf(warmFile))
            uris.remove(warmFile)
            val unavailable = instrumentation.addMonitor(GalleryActivity::class.java.name, null, false)
            try {
                click(recreated, "投稿到主题")
                waitUi { !model.saving && model.message.contains("重新选择") }
                assertEquals(0, unavailable.hits)
            } finally { instrumentation.removeMonitor(unavailable) }
            instrumentation.runOnMainSync { recreated.finish() }
            instrumentation.waitForIdleSync()

            // Choosing the recipe again on its original can regenerate the deleted file.
            val fromOriginal = launch()
            review = fromOriginal
            instrumentation.runOnMainSync { model = ViewModelProvider(fromOriginal)[ShotReviewModel::class.java] }
            waitUi { model.ready }
            instrumentation.runOnMainSync { model.select(warmKey) }
            waitUi { model.selected == warmKey && model.ready && !model.selectedIsStored }
            val replacement = submit(fromOriginal, "保存并投稿").also { uris += it }
            assertTrue(replacement != warmFile)
            assertEquals(warmPixel, pixel(replacement))
            instrumentation.runOnMainSync { model.select(coolKey) }
            waitUi { model.ready && model.selectedUri == coolFile }
            instrumentation.runOnMainSync { model.select(warmKey) }
            waitUi { model.ready && model.selectedUri == replacement }
            assertTrue(context.contentResolver.openInputStream(original)!!.use { it.readBytes() }.contentEquals(source.readBytes()))
        } finally {
            instrumentation.runOnMainSync { gallery?.finish(); review?.finish() }
            output.delete()
            source.delete()
            deleteOutputs(uris)
        }
    }

    fun testSunnyShotBeforeAlignmentOffersRankedFilmAndSavesTheDisplayedRecipe() {
        val context = instrumentation.targetContext
        val replay = (instrumentation as com.example.ai_camera.ai.runtime.CompatibilityTestRunner).replayArguments
        val source = File.createTempFile("sunny-review", ".jpg", context.cacheDir)
        val uris = mutableListOf<Uri>()
        var activity: ShotReviewActivity? = null
        try {
            if (replay.getString("sunnyPhoto") == "1") {
                File(context.cacheDir, "sunny-test-source.jpg").copyTo(source, overwrite = true)
            } else {
                val scene = Bitmap.createBitmap(IntArray(128*96) { i ->
                    if (i/128 < 48) Color.rgb(142,184,217) else Color.rgb(110 + i%35,148,62)
                },128,96,Bitmap.Config.ARGB_8888)
                try { source.outputStream().use { check(scene.compress(Bitmap.CompressFormat.JPEG, 95, it)) } }
                finally { scene.recycle() }
            }
            val store = PhotoStore(context)
            val original = checkNotNull(store.save(source, LookCatalog.recipe(FilterPresetId.NATURAL)).originalUri)
            uris += original
            val shot = instrumentation.startActivitySync(Intent(context, ShotReviewActivity::class.java).apply {
                data = original
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("rank_recipes", "[]")
                putExtra("format", "PNG")
            }) as ShotReviewActivity
            activity = shot
            lateinit var model: ShotReviewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(shot)[ShotReviewModel::class.java] }
            waitUi { model.ready && !model.catalogOnly && model.candidates.size == 7 }
            val first = model.candidates[1]
            assertEquals(LookCatalog.sunnyFilms.map { it.lookId }.toSet(), model.candidates.drop(1).map { it.substringBefore('/') }.toSet())
            instrumentation.runOnMainSync { model.select(first) }
            waitUi { model.ready && model.selected == first }
            val preview = checkNotNull(model.image)
            instrumentation.runOnMainSync { model.save() }
            waitUi { model.lastCopy != null }
            val copy = checkNotNull(model.lastCopy)
            uris += copy
            val applied = checkNotNull(ShotRecords(context).read(copy)).getJSONObject("recipe")
            assertEquals(first.substringBefore('/'), applied.getString("look_id"))
            val strength = first.substringAfter('/', "").toDoubleOrNull()
                ?: checkNotNull(LookCatalog.find(first)).defaultStrength.toDouble()
            assertEquals(strength, applied.getDouble("strength"), .00001)
            assertEquals(LookCatalog.FILM_RENDERER, applied.getString("renderer_version"))
            val full = context.contentResolver.openInputStream(copy).use { checkNotNull(BitmapFactory.decodeStream(it)) }
            try {
                // Compare patch means at two output resolutions so fine detail and JPEG subsampling
                // don't masquerade as a different colour transform.
                fun patch(image: Bitmap, col: Int, row: Int): IntArray {
                    val sum = IntArray(3)
                    var count = 0
                    for (y in row*image.height/6 until (row+1)*image.height/6)
                        for (x in col*image.width/6 until (col+1)*image.width/6) {
                            val pixel = image.getPixel(x,y)
                            for (c in 0..2) sum[c] += pixel ushr (8*c) and 255
                            count++
                        }
                    return IntArray(3) { sum[it]/count }
                }
                for (row in listOf(1,3,4)) for (col in listOf(1,3,4)) {
                    val a = patch(preview,col,row); val b = patch(full,col,row)
                    assertTrue("Review and saved pixels differ", (0..2).all { abs(a[it]-b[it]) <= 4 })
                }
            } finally { full.recycle() }
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            uris.forEach { uri -> context.contentResolver.delete(uri,null,null); ShotRecords(context).remove(uri) }
            source.delete()
        }
    }

    fun testAlignedShotReviewSelectsFromOriginalAndKeepsOneCopy() {
        val context = instrumentation.targetContext
        val source = File.createTempFile("review-ui-", ".jpg", context.cacheDir)
        val input = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
        val uris = mutableListOf<Uri>()
        var activity: ShotReviewActivity? = null
        try {
            input.eraseColor(Color.rgb(148, 50, 120))
            source.outputStream().use { check(input.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            val original = checkNotNull(PhotoStore(context).save(source, FilterCatalog.recipe(FilterPresetId.NATURAL)).originalUri)
            uris += original
            val shot = instrumentation.startActivitySync(Intent(context, ShotReviewActivity::class.java).apply {
                data = original
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putStringArrayListExtra("ranks", arrayListOf(FilterPresetId.MONO.name))
                putExtra("rank_strengths", floatArrayOf(.34f))
                putExtra("rank_color_matrices", booleanArrayOf(false))
                putExtra("capture_strength", 1f)
                ShotReviewActivity.attachCameraBLooks(this, JSONObject("""{"recommendedLookId":"amber","looks":[
                    {"role":"filter","lookId":"amber","config":{"presetId":"amber","paletteX":0.53,"paletteY":0.52,"intensity":0.87}}]}"""))
            }) as ShotReviewActivity
            activity = shot
            lateinit var model: ShotReviewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(shot)[ShotReviewModel::class.java] }
            waitUi { model.ready }
            fun control(description: String) = all(shot.window.decorView).first { it.contentDescription == description }
            instrumentation.runOnMainSync {
                assertEquals(FilterPresetId.NATURAL.name, model.selected)
                assertEquals(listOf(FilterPresetId.NATURAL.name, FilterPresetId.MONO.name, "amber"), model.candidates)
                assertEquals(View.GONE, control("保存副本").visibility)
                control(model.title(FilterPresetId.MONO.name)).performClick()
            }
            waitUi { model.ready && model.selected == FilterPresetId.MONO.name }
            val expected = PhotoStore(context).renderReview(checkNotNull(BitmapFactory.decodeFile(source.path)),
                FilterCatalog.recipe(FilterPresetId.MONO, .34f), PhotoLook(), watermark = false)
            try {
                instrumentation.runOnMainSync {
                    assertColorNear(checkNotNull(model.image).getPixel(30, 30), expected.getPixel(30, 30))
                }
            } finally { expected.recycle() }
            instrumentation.runOnMainSync {
                val save = control("保存副本")
                assertTrue(save.isEnabled)
                save.performClick()
                assertFalse(save.isEnabled)
            }
            waitUi { model.lastCopy != null }
            instrumentation.runOnMainSync {
                uris += checkNotNull(model.lastCopy)
                assertFalse(control("保存副本").isEnabled)
                control("原图").performClick()
            }
            waitUi { model.ready && model.selected == FilterPresetId.NATURAL.name }
            instrumentation.runOnMainSync {
                assertEquals(View.GONE, control("保存副本").visibility)
                assertTrue((control("继续拍摄") as Button).performClick())
                assertTrue(shot.isFinishing)
            }
            assertTrue(context.contentResolver.openInputStream(original)!!.use { it.readBytes() }.contentEquals(source.readBytes()))
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            input.recycle()
            source.delete()
            deleteOutputs(uris)
        }
    }

    fun testCameraBRendersRecommendedExternalAndBuiltInLooksAndSavesFullSizeCopy() {
        val context = instrumentation.targetContext
        val source = File.createTempFile("sdk-review-", ".jpg", context.cacheDir)
        val input = Bitmap.createBitmap(1600, 960, Bitmap.Config.ARGB_8888)
        val uris = mutableListOf<Uri>()
        var activity: ShotReviewActivity? = null
        try {
            val colors = IntArray(input.width * input.height) { index ->
                if (index % input.width < input.width / 2) Color.rgb(148, 50, 120) else Color.rgb(25, 180, 210)
            }
            input.setPixels(colors, 0, input.width, 0, 0, input.width, input.height)
            source.outputStream().use { check(input.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            val original = checkNotNull(PhotoStore(context).save(source, FilterCatalog.recipe(FilterPresetId.NATURAL)).originalUri)
            uris += original
            val external = "t3-kodak-portra-400"
            val group = JSONObject("""{
                "recommendedLookId":"$external", "looks":[
                  {"role":"original","lookId":"standard","config":{"presetId":"standard","intensity":0,"paletteX":0.5,"paletteY":0.5}},
                  {"role":"filter","lookId":"$external","config":{"presetId":"standard","lookId":"$external","intensity":0.69,"paletteX":0.72,"paletteY":0.4}},
                  {"role":"filter","lookId":"amber","config":{"presetId":"amber","intensity":0.87,"paletteX":0.53,"paletteY":0.52}}
                ]}""")
            val shot = instrumentation.startActivitySync(Intent(context, ShotReviewActivity::class.java).apply {
                data = original
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("format", "PNG")
                ShotReviewActivity.attachCameraBLooks(this, group)
            }) as ShotReviewActivity
            activity = shot
            lateinit var model: ShotReviewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(shot)[ShotReviewModel::class.java] }
            waitUi { model.ready && model.selected == external }
            lateinit var preview: Bitmap
            instrumentation.runOnMainSync {
                preview = checkNotNull(model.image)
                assertTrue(preview.width < input.width)
                // Reference RGB values from the SDK's gradeBytes. JPEG decoding can differ by a few levels.
                assertColorNear(preview.getPixel(preview.width / 4, preview.height / 2), Color.rgb(192, 39, 136))
                assertColorNear(preview.getPixel(preview.width * 3 / 4, preview.height / 2), Color.rgb(11, 209, 240))
                all(shot.window.decorView).first { it.contentDescription == "保存副本" }.performClick()
            }
            waitUi { model.lastCopy != null }
            val copyUri = checkNotNull(model.lastCopy)
            uris += copyUri
            val copy = context.contentResolver.openInputStream(copyUri)!!.use { checkNotNull(BitmapFactory.decodeStream(it)) }
            try {
                assertEquals(input.width, copy.width)
                assertEquals(input.height, copy.height)
                assertEquals(preview.getPixel(preview.width / 4, preview.height / 2), copy.getPixel(copy.width / 4, copy.height / 2))
                assertEquals(preview.getPixel(preview.width * 3 / 4, preview.height / 2), copy.getPixel(copy.width * 3 / 4, copy.height / 2))
            } finally { copy.recycle() }
            instrumentation.runOnMainSync {
                all(shot.window.decorView).first { it.contentDescription == model.title("amber") }.performClick()
            }
            waitUi { model.ready && model.selected == "amber" }
            instrumentation.runOnMainSync {
                assertColorNear(checkNotNull(model.image).getPixel(preview.width / 4, preview.height / 2), Color.rgb(145, 41, 89))
                assertColorNear(checkNotNull(model.image).getPixel(preview.width * 3 / 4, preview.height / 2), Color.rgb(35, 179, 208))
            }
            assertTrue(context.contentResolver.openInputStream(original)!!.use { it.readBytes() }.contentEquals(source.readBytes()))
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            input.recycle()
            source.delete()
            deleteOutputs(uris)
        }
    }

    fun testLockedNaturalKeepsCaptureAndShowsUneditedOriginal() {
        val context = instrumentation.targetContext
        val source = File.createTempFile("locked-review-", ".jpg", context.cacheDir)
        val input = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
        val uris = mutableListOf<Uri>()
        var activity: ShotReviewActivity? = null
        try {
            input.eraseColor(Color.rgb(238, 72, 20))
            source.outputStream().use { check(input.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            val result = PhotoStore(context).save(source, FilterCatalog.recipe(FilterPresetId.NATURAL),
                watermark = true, look = PhotoLook(classic = true))
            val original = checkNotNull(result.originalUri).also { uris += it }
            val captured = checkNotNull(result.filteredUri).also { uris += it }
            val b = JSONObject("""{"recommendedLookId":"amber","looks":[
                {"role":"filter","lookId":"amber","config":{"presetId":"amber","paletteX":0.53,"paletteY":0.52,"intensity":0.87}}]}""")
            val shot = instrumentation.startActivitySync(Intent(context, ShotReviewActivity::class.java).apply {
                data = original
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("captured", captured.toString())
                putExtra("classic", true)
                putExtra("watermark", true)
                putExtra("capture_filter", FilterPresetId.NATURAL.name)
                putExtra("capture_filter_locked", true)
                ShotReviewActivity.attachCameraBLooks(this, b)
            }) as ShotReviewActivity
            activity = shot
            lateinit var model: ShotReviewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(shot)[ShotReviewModel::class.java] }
            waitUi { model.ready }
            var capturedPixel = 0
            instrumentation.runOnMainSync {
                assertEquals("拍摄成片", model.title(model.selected))
                assertTrue(model.selectedIsStored)
                capturedPixel = checkNotNull(model.image).getPixel(30, 30)
                all(shot.window.decorView).first { it.contentDescription == "原图" }.performClick()
            }
            waitUi { model.ready && model.selected == FilterPresetId.NATURAL.name }
            val raw = checkNotNull(BitmapFactory.decodeFile(source.absolutePath))
            try {
                instrumentation.runOnMainSync {
                    val pixel = checkNotNull(model.image).getPixel(30, 30)
                    assertEquals(raw.getPixel(30, 30), pixel)
                    assertTrue(capturedPixel != pixel)
                    assertTrue(model.selectedIsStored)
                    assertEquals(View.GONE, all(shot.window.decorView).first { it.contentDescription == "保存副本" }.visibility)
                    assertTrue("amber" in model.candidates)
                }
            } finally { raw.recycle() }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            input.recycle()
            source.delete()
            deleteOutputs(uris)
        }
    }

    fun testReopenedCopyRetainsSourceCaptureAndFrozenStrength() {
        verifyReopenedPalette(LookCatalog.recipe(FilterPresetId.WARM_LIGHT, .38f).copy(paletteX = .8f, paletteY = .3f))
    }

    fun testReopenedNaturalPaletteIsDistinctFromOriginal() {
        verifyReopenedPalette(LookCatalog.recipe(FilterPresetId.NATURAL).copy(paletteX = .2f, paletteY = .7f, intensity = .9f))
    }

    private fun verifyReopenedPalette(adjusted: FilterRecipe) {
        val context = instrumentation.targetContext
        val source = File.createTempFile("reopen-review-", ".jpg", context.cacheDir)
        val input = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
        val uris = mutableListOf<Uri>()
        var activity: ShotReviewActivity? = null
        try {
            input.eraseColor(Color.rgb(173, 89, 42))
            source.outputStream().use { check(input.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            val store = PhotoStore(context)
            val captured = store.save(source, LookCatalog.recipe(FilterPresetId.MONO),
                format = PhotoFormat.PNG, geometry = CaptureGeometry("test-shot", 1.6f, "3/4"))
            val original = checkNotNull(captured.originalUri).also { uris += it }
            val styled = checkNotNull(captured.filteredUri).also { uris += it }
            val copy = store.saveReviewCopy(styled, adjusted, false, PhotoLook(), PhotoFormat.PNG).also { uris += it }
            val record = checkNotNull(ShotRecords(context).read(copy))
            assertEquals(original.toString(), record.getString("original_uri"))
            assertEquals("test-shot", record.getJSONObject("capture").getString("capture_id"))
            assertEquals("3/4", record.getJSONObject("capture").getString("viewport_aspect"))
            assertEquals(1.6, record.getJSONObject("capture").getDouble("shutter_zoom"), .001)
            val recipe = record.getJSONObject("recipe")
            assertEquals(LookCatalog.definition(adjusted.presetId).lookId, recipe.getString("look_id"))
            assertEquals(adjusted.intensity.toDouble(), recipe.getDouble("strength"), .001)
            assertEquals(adjusted.paletteX.toDouble(), recipe.getDouble("palette_x"), .001)
            assertEquals(adjusted.paletteY.toDouble(), recipe.getDouble("palette_y"), .001)
            assertEquals(LookCatalog.RENDERER_VERSION, recipe.getString("renderer_version"))

            val shot = instrumentation.startActivitySync(Intent(context, ShotReviewActivity::class.java).apply {
                data = original
                putExtra("captured", copy.toString())
                putExtra("stored_record", record.toString())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as ShotReviewActivity
            activity = shot
            lateinit var model: ShotReviewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(shot)[ShotReviewModel::class.java] }
            waitUi { model.ready }
            val expected = store.renderReview(checkNotNull(BitmapFactory.decodeFile(source.path)), adjusted, PhotoLook(), false)
            try {
                instrumentation.runOnMainSync {
                    assertEquals(model.captureKey, model.selected)
                    assertFalse(model.captureKey == FilterPresetId.NATURAL.name)
                    assertColorNear(checkNotNull(model.image).getPixel(32, 48), expected.getPixel(32, 48))
                    assertTrue("warm_soft" in model.candidates)
                    model.select(FilterPresetId.NATURAL.name)
                }
            } finally { expected.recycle() }
            waitUi { model.ready && model.selected == FilterPresetId.NATURAL.name }
            assertTrue(context.contentResolver.openInputStream(original)!!.use { it.readBytes() }.contentEquals(source.readBytes()))
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            input.recycle()
            source.delete()
            deleteOutputs(uris)
        }
    }

    fun testManualPalettePreservesOriginalAndReopensSavedCopy() {
        val context = instrumentation.targetContext
        val source = File.createTempFile("imported-review-", ".png", context.cacheDir)
        val original = Uri.fromFile(source)
        val pixels = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        val copies = mutableListOf<Uri>()
        var activity: ShotReviewActivity? = null
        lateinit var model: ShotReviewModel
        fun launch(copy: Uri? = null): ShotReviewActivity {
            val intent = Intent(context, ShotReviewActivity::class.java).setData(original)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("format", "PNG")
            if (copy != null) {
                intent.putExtra("captured", copy.toString())
                intent.putExtra("stored_record", checkNotNull(ShotRecords(context).read(copy)).toString())
            }
            val review = instrumentation.startActivitySync(intent) as ShotReviewActivity
            activity = review
            instrumentation.runOnMainSync { model = ViewModelProvider(review)[ShotReviewModel::class.java] }
            waitUi { model.ready }
            return review
        }
        fun click(review: ShotReviewActivity, text: String) = instrumentation.runOnMainSync {
            val button = all(review.window.decorView).filterIsInstance<Button>().single { it.isShown && it.text == text }
            assertTrue(button.isEnabled)
            button.performClick()
        }
        fun previewPixel(): Int {
            var pixel = 0
            instrumentation.runOnMainSync { pixel = checkNotNull(model.image).getPixel(48, 32) }
            return pixel
        }
        try {
            pixels.eraseColor(Color.rgb(104, 120, 138))
            source.outputStream().use { assertTrue(pixels.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val untouched = source.readBytes()
            val review = launch()
            val before = previewPixel()
            instrumentation.runOnMainSync { model.prepareAlbum(Uri.fromFile(File(source.parentFile, "missing-${source.name}"))) }
            waitUi { !model.saving && model.message.contains("无法读取") }
            assertEquals(original, model.selectedUri)
            click(review, "手动调色")
            instrumentation.runOnMainSync { model.adjustPalette(.9f, .12f, .8f) }
            waitUi { model.ready && model.palette.active }
            val first = previewPixel()
            assertTrue("Palette must visibly change the selected image", first != before)
            click(review, "重置")
            waitUi { model.ready && !model.palette.active }
            assertEquals(before, previewPixel())
            instrumentation.runOnMainSync { model.adjustPalette(.9f, .12f, .8f) }
            waitUi { model.ready && model.palette.active }
            click(review, "完成")
            assertFalse(model.editingPalette)
            click(review, "手动调色")
            instrumentation.runOnMainSync {
                model.adjustPalette(.1f, .85f, .55f)
                review.onBackPressedDispatcher.onBackPressed()
            }
            waitUi { model.ready && !model.editingPalette }
            assertEquals(first, previewPixel())
            click(review, "保存副本")
            waitUi { !model.saving && model.lastCopy != null }
            val copy = checkNotNull(model.lastCopy).also { copies += it }
            assertEquals(copy, model.selectedUri)
            assertTrue(original != copy)
            val record = checkNotNull(ShotRecords(context).read(copy))
            assertEquals(original.toString(), record.getString("original_uri"))
            assertTrue(record.has("review_palette"))
            context.contentResolver.openInputStream(copy)!!.use { stream ->
                val bitmap = checkNotNull(BitmapFactory.decodeStream(stream))
                try {
                    assertEquals(120, bitmap.width); assertEquals(80, bitmap.height)
                    assertColorNear(first, bitmap.getPixel(48, 32))
                } finally { bitmap.recycle() }
            }
            assertTrue(untouched.contentEquals(source.readBytes()))
            instrumentation.runOnMainSync { review.finish() }
            instrumentation.waitForIdleSync()
            val reopened = launch(copy)
            assertEquals(copy, model.selectedUri)
            assertColorNear(first, previewPixel())
            click(reopened, "手动调色")
            assertFalse(model.palette.active)
            instrumentation.runOnMainSync { model.adjustPalette(.2f, .8f, .55f) }
            waitUi { model.ready && model.palette.active }
            val next = previewPixel()
            assertTrue(next != first)
            click(reopened, "保存副本")
            waitUi { !model.saving && model.lastCopy != null }
            val second = checkNotNull(model.lastCopy).also { copies += it }
            assertTrue(copy != second)
            context.contentResolver.openInputStream(second)!!.use {
                val bitmap = checkNotNull(BitmapFactory.decodeStream(it))
                try { assertColorNear(next, bitmap.getPixel(48, 32)) } finally { bitmap.recycle() }
            }
            assertTrue(untouched.contentEquals(source.readBytes()))
            val monitor = instrumentation.addMonitor(ShotReviewActivity::class.java.name, null, false)
            try {
                instrumentation.runOnMainSync { model.prepareAlbum(original) }
                val album = instrumentation.waitForMonitorWithTimeout(monitor, 15_000L) as? ShotReviewActivity
                assertNotNull("Opening an album image should replace the review", album)
                activity = checkNotNull(album)
                instrumentation.runOnMainSync { model = ViewModelProvider(album)[ShotReviewModel::class.java] }
                waitUi { model.ready }
                assertEquals(original, model.selectedUri)
                assertEquals("Browsing another image must preserve the newest camera thumbnail", second, model.lastCopy)
            } finally { instrumentation.removeMonitor(monitor) }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            pixels.recycle()
            deleteOutputs(copies)
            source.delete()
        }
    }


    private fun deleteOutputs(uris: List<Uri>) {
        val context = instrumentation.targetContext
        val records = ShotRecords(context)
        uris.forEach { uri ->
            records.remove(uri)
            if (uri.scheme == "file") File(checkNotNull(uri.path)).delete() else context.contentResolver.delete(uri, null, null)
        }
    }

    private fun assertColorNear(actual: Int, expected: Int) {
        val difference = maxOf(abs(Color.red(actual) - Color.red(expected)), abs(Color.green(actual) - Color.green(expected)),
            abs(Color.blue(actual) - Color.blue(expected)))
        assertTrue("Actual ${Integer.toHexString(actual)}, expected ${Integer.toHexString(expected)}", difference <= 4)
    }

    private fun waitUi(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15000L
        while (SystemClock.uptimeMillis() < deadline) {
            var ok = false
            instrumentation.runOnMainSync { ok = predicate() }
            if (ok) return
            SystemClock.sleep(30L)
        }
        fail("Review did not reach the expected state")
    }

    private fun all(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) repeat(view.childCount) { addAll(all(view.getChildAt(it))) }
    }
}
