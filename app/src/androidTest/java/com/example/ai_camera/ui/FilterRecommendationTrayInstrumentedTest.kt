package com.example.ai_camera.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.recommendation.AlignedLookTrials
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterController
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterUiState
import com.example.ai_camera.filter.recommendation.FilterRecommendation
import kotlin.math.roundToInt
import kotlin.math.abs

@Suppress("DEPRECATION")
class FilterRecommendationTrayInstrumentedTest : InstrumentationTestCase() {
    fun testAlignedViewOffersTheWinningTrialAndSuppressesVisuallyIdenticalCandidates() {
        val mono = LookCatalog.recipe(FilterPresetId.MONO, .8f)
        val original = LookCatalog.recipe(FilterPresetId.NATURAL)
        val recipes = listOf(original, mono, LookCatalog.recipe(FilterPresetId.CLEAR, .01f))
        val group = org.json.JSONObject().put("recommendedLookId", "mono_classic").put("looks",
            org.json.JSONArray(recipes.map {
                org.json.JSONObject().put("lookId", LookCatalog.definition(it.presetId).lookId).put("recipe", it.toShotRecipe())
            }))
        val ranked = AlignedLookTrials.fromComposition(group)
        assertEquals(mono.presetId, ranked.first().presetId)
        val frame = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            frame.eraseColor(Color.rgb(52, 140, 210))
            val checked = AlignedLookTrials.compare(frame, PhotoLook(), ranked, 100L)
            assertEquals(listOf(FilterPresetId.MONO, FilterPresetId.NATURAL), checked.map { it.presetId })
            val controller = FilterController { 120L }
            controller.publishAlignedLooks(checked)
            assertEquals(original, controller.freezeForCapture())
            controller.selectPreset(checked.first().presetId)
            assertEquals(mono, controller.freezeForCapture())
            frame.eraseColor(Color.rgb(127, 127, 127))
            val identical = AlignedLookTrials.compare(frame, PhotoLook(), ranked, 121L)
            assertEquals(listOf(FilterPresetId.NATURAL), identical.map { it.presetId })
        } finally { frame.recycle() }
    }

    fun testThreeCandidatesShareCurrentCropAndOwnTheirPixels() {
        val context = instrumentation.targetContext
        lateinit var tray: FilterRecommendationTray
        var selected: FilterPresetId? = null
        val ids = listOf(FilterPresetId.MONO, FilterPresetId.CLEAR, FilterPresetId.WARM_LIGHT)
        val now = SystemClock.uptimeMillis()
        onMain {
            tray = FilterRecommendationTray(context) { selected = it }
            tray.update(FilterUiState(recommendations = ids.map {
                FilterRecommendation(it, .8f, .8f, "PREFERENCE_WARMUP", createdAtMs = now)
            }), true)
            val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            for (y in 0 until 64) for (x in 0 until 64) source.setPixel(x, y, when {
                x < 32 && y < 32 -> Color.rgb(210, 145, 105)
                x >= 32 && y < 32 -> Color.rgb(25, 80, 190)
                x < 32 -> Color.rgb(50, 160, 70)
                else -> Color.rgb(230, 225, 215)
            })
            tray.submitFrame(source, now)
            source.recycle()
            tray.setActive(true)
        }
        try {
            waitForImages(tray)
            onMain {
                assertEquals(3, (0 until tray.childCount).count { tray.getChildAt(it).visibility == View.VISIBLE })
                val checks = listOf(16 to 16, 48 to 16, 16 to 48, 48 to 48)
                val colors = listOf(Color.rgb(210, 145, 105), Color.rgb(25, 80, 190),
                    Color.rgb(50, 160, 70), Color.rgb(230, 225, 215))
                for (index in ids.indices) {
                    val bitmap = ((image(tray, index).drawable as BitmapDrawable).bitmap)
                    assertEquals(64, bitmap.width); assertEquals(64, bitmap.height)
                    val controller = FilterController()
                    controller.selectPreset(ids[index])
                    val matrix = FilterCatalog.matrix(controller.freezeForCapture())
                    checks.forEachIndexed { point, coordinates ->
                        val actual = bitmap.getPixel(coordinates.first, coordinates.second)
                        val source = colors[point]
                        for (channel in 0..2) {
                            val row = channel * 5
                            val expected = (matrix[row] * Color.red(source) + matrix[row + 1] * Color.green(source) +
                                matrix[row + 2] * Color.blue(source) + matrix[row + 4]).roundToInt().coerceIn(0, 255)
                            assertTrue(abs(((actual ushr (16 - channel * 8)) and 255) - expected) <= 1)
                        }
                    }
                }
                tray.getChildAt(0).performClick()
                assertEquals(ids[0], selected)
                tray.clearFrames()
                repeat(3) { assertNull(image(tray, it).drawable) }
            }
        } finally { onMain { tray.close() } }
    }

    fun testMoreRecommendationsStillExposeAtMostThreeAndStaleFramesAreRejected() {
        lateinit var tray: FilterRecommendationTray
        onMain {
            tray = FilterRecommendationTray(instrumentation.targetContext) { }
            val now = SystemClock.uptimeMillis()
            tray.update(FilterUiState(recommendations = FilterPresetId.entries.map {
                FilterRecommendation(it, .7f, .7f, "PREFERENCE_WARMUP", createdAtMs = now)
            }), true)
            assertEquals(3, (0 until tray.childCount).count { tray.getChildAt(it).visibility == View.VISIBLE })
            val stale = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            tray.submitFrame(stale, (now - 3000).coerceAtLeast(0))
            stale.recycle()
            tray.setActive(true)
            repeat(3) { assertNull(image(tray, it).drawable) }
            tray.close()
        }
    }

    private fun image(tray: FilterRecommendationTray, index: Int): ImageView =
        (((tray.getChildAt(index) as LinearLayout).getChildAt(0) as FrameLayout).getChildAt(0) as ImageView)
    private fun waitForImages(tray: FilterRecommendationTray) {
        val deadline = SystemClock.uptimeMillis() + 2000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = (0 until 3).all { image(tray, it).drawable != null } }
            if (ready) return
            SystemClock.sleep(10)
        }
        fail("Current-frame filter cards were not rendered")
    }
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync { block() }
}
