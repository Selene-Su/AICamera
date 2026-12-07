package com.example.ai_camera.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.test.InstrumentationTestCase
import kotlin.math.abs

@Suppress("DEPRECATION")
class PaletteGlassInstrumentedTest : InstrumentationTestCase() {
    fun testFloatingSheetReflectsOnlyThePartInsideTheOpticalFrame() {
        val sheet = PaletteGlassDrawable(instrumentation.targetContext, floatingSheet = true)
        sheet.setBounds(0, 0, 120, 120)
        val frame = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        val result = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        fun draw() {
            result.eraseColor(0xff151618.toInt())
            sheet.draw(Canvas(result))
        }
        try {
            // The panel starts 100 pixels down the finder. Its bottom half is outside the shot.
            frame.eraseColor(Color.RED)
            sheet.updateFrame(frame, 160, 160, -20, -100)
            draw()
            val inside = result.getPixel(60, 30)
            val outside = result.getPixel(60, 90)
            frame.eraseColor(Color.BLUE)
            sheet.updateFrame(frame, 160, 160, -20, -100)
            draw()
            assertTrue("The scene must tint the sheet", Color.red(inside) > Color.red(result.getPixel(60, 30)) + 35)
            assertEquals("Glass may not extend the photograph into a margin", outside, result.getPixel(60, 90))
            sheet.clearFrame()
            draw()
            assertTrue(abs(Color.red(result.getPixel(60, 30)) - Color.blue(result.getPixel(60, 30))) < 12)
        } finally {
            sheet.clearFrame()
            frame.recycle()
            result.recycle()
        }
    }

    fun testGlassFollowsTheLowerCameraFrameAndDropsItWhenCleared() {
        val glass = PaletteGlassDrawable(instrumentation.targetContext)
        glass.setBounds(0, 0, 128, 48)
        val frame = Bitmap.createBitmap(128, 192, Bitmap.Config.ARGB_8888)
        val result = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888)
        try {
            frame.eraseColor(Color.BLUE)
            Canvas(frame).drawRect(0f, 96f, 128f, 192f, Paint().apply { color = Color.RED })
            glass.updateFrame(frame, 128, 192)
            frame.eraseColor(Color.GREEN) // The camera dispatcher can immediately reuse its input.
            val output = Canvas(result)
            glass.draw(output)
            val warm = result.getPixel(64, 32)
            assertTrue(Color.red(warm) > Color.blue(warm) + 40)
            assertTrue(Color.red(warm) > Color.green(warm) + 40)

            glass.updateFrame(frame, 128, 192)
            glass.draw(output)
            val green = result.getPixel(64, 32)
            assertTrue(Color.green(green) > Color.red(green) + 40)

            glass.clearFrame()
            glass.draw(output)
            val cleared = result.getPixel(64, 32)
            assertTrue(abs(Color.red(cleared) - Color.green(cleared)) < 10)
        } finally {
            glass.clearFrame()
            frame.recycle()
            result.recycle()
        }
    }
}
