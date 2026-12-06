package com.example.ai_camera.filter.render

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.Gravity
import android.view.PixelCopy
import android.widget.FrameLayout
import android.widget.ImageView
import com.example.ai_camera.MainActivity
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.nativeRecipe
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.recommendation.SunnyFilmTrials
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@Suppress("DEPRECATION")
class SunnyFilmInstrumentedTest : InstrumentationTestCase() {
    private val context get() = instrumentation.targetContext

    fun testScoreCameraPixelsAndMatchOriginalFilmAssets() {
        val args = (instrumentation as CompatibilityTestRunner).replayArguments
        val input = if (args.getString("sunnyPhoto") == "1")
            checkNotNull(BitmapFactory.decodeFile(File(context.cacheDir, "sunny-test-source.jpg").path, BitmapFactory.Options().apply { inSampleSize = 4 }))
        else Bitmap.createBitmap(IntArray(48*48) { if (it < 48*22) Color.rgb(129, 182, 226) else Color.rgb(128, 147, 75) }, 48, 48, Bitmap.Config.ARGB_8888)
        val indoor = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        try {
            assertFalse(SunnyFilmTrials.isDaylightScene(indoor))
            CpuLutCaptureRenderer(LutRepository(context.assets)).use { renderer ->
                val ranked = SunnyFilmTrials.rank(input, PhotoLook(), renderer, 0L)
                assertEquals(LookCatalog.sunnyFilms.map { it.presetId }.toSet(), ranked.map { it.presetId }.toSet())
                assertTrue(ranked.zipWithNext().all { (a,b) -> a.score >= b.score })
                android.util.Log.i("SunnyFilmTest", ranked.joinToString { "${it.presetId}=${it.strength} (${it.score})" })
                val legacy = CameraBFilters(context.assets)
                val chart = chart()
                try {
                    for (offer in ranked) {
                        val recipe = LookCatalog.recipe(offer.presetId, checkNotNull(offer.strength))
                        assertEquals(recipe, recipe.toShotRecipe().nativeRecipe())
                        val reference = legacy.renderOwned(chart.copy(Bitmap.Config.ARGB_8888, true),
                            CameraBLook("standard", LookCatalog.definition(offer.presetId).lookId, .5, .5, recipe.intensity.toDouble()))
                        val rendered = renderer.render(chart, recipe)
                        try { compare(reference, rendered, 2) } finally { reference.recycle(); rendered.recycle() }
                    }
                } finally { chart.recycle() }
            }
        } finally { input.recycle(); indoor.recycle() }
    }

    fun testFilmPaletteChangesPixelsAndSurvivesShotRestore() {
        val film = LookCatalog.recipe(LookCatalog.sunnyFilms.first().presetId)
        val edited = film.copy(paletteX = .86f, paletteY = .24f)
        val restored = checkNotNull(edited.toShotRecipe().nativeRecipe())
        assertEquals(edited, restored)
        val source = chart()
        try {
            CpuLutCaptureRenderer(LutRepository(context.assets)).use { renderer ->
                val base = renderer.render(source, film)
                val actual = renderer.render(source, restored)
                try {
                    assertFalse("Film palette must change the original stock's pixels", base.sameAs(actual))
                } finally { base.recycle(); actual.recycle() }
            }
        } finally { source.recycle() }
    }

    private fun chart(): Bitmap = Bitmap.createBitmap(IntArray(64*64) { i ->
        Color.rgb((i*7)%256, (i*19 + i/23)%256, (i*67+i/11)%256)
    },64,64,Bitmap.Config.ARGB_8888).apply { density = Bitmap.DENSITY_NONE }

    private fun compare(a: Bitmap, b: Bitmap, limit: Int) {
        var worst = 0
        for (y in 0 until a.height) for (x in 0 until a.width) {
            val l = a.getPixel(x,y); val r = b.getPixel(x,y)
            for (shift in 0..16 step 8) worst = maxOf(worst, abs((l ushr shift and 255) - (r ushr shift and 255)))
        }
        assertTrue("Maximum RGB channel error = $worst, limit = $limit", worst <= limit)
    }

    fun testWindowLutPreviewMatchesCapturePixels() {
        if (Build.VERSION.SDK_INT < 33) return
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val source = chart()
        val rect = Rect()
        val resolver = FilterLutResolver(LutRepository(context.assets))
        val preview = ImageView(activity)
        try {
            instrumentation.runOnMainSync {
                val root = activity.findViewById<FrameLayout>(android.R.id.content)
                root.addView(preview, FrameLayout.LayoutParams(64,64,Gravity.CENTER))
                preview.scaleType = ImageView.ScaleType.FIT_XY
                preview.setImageBitmap(source)
            }
            CpuLutCaptureRenderer(LutRepository(context.assets)).use { renderer ->
                for (film in LookCatalog.sunnyFilms) {
                    val recipe = LookCatalog.recipe(film.presetId)
                    instrumentation.runOnMainSync {
                        preview.setRenderEffect(ColorMatrixPreviewRenderer.filmEffect(resolver.resolve(recipe)))
                    }
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(120)
                    instrumentation.runOnMainSync {
                        val location = IntArray(2); preview.getLocationInWindow(location)
                        rect.set(location[0], location[1], location[0]+64, location[1]+64)
                    }
                    val bitmap = Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
                    val expected = renderer.render(source, recipe)
                    try {
                        val count = CountDownLatch(1)
                        var result = PixelCopy.ERROR_UNKNOWN
                        PixelCopy.request(activity.window, rect, bitmap, { result = it; count.countDown() }, Handler(Looper.getMainLooper()))
                        assertTrue(count.await(3, TimeUnit.SECONDS))
                        assertEquals(PixelCopy.SUCCESS, result)
                        compare(expected, bitmap, 2)
                    } finally { expected.recycle(); bitmap.recycle() }
                }
            }
        } finally {
            instrumentation.runOnMainSync { preview.setImageDrawable(null); activity.finish() }
            source.recycle()
            resolver.close()
        }
    }
}
