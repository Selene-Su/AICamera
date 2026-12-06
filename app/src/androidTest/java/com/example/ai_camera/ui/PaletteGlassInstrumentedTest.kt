package com.example.ai_camera.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.test.InstrumentationTestCase
import kotlin.math.abs

@Suppress("DEPRECATION")
class PaletteGlassInstrumentedTest : InstrumentationTestCase() {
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
