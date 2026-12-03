package com.example.ai_camera.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.test.InstrumentationTestCase
import java.io.File

@Suppress("DEPRECATION")
class MotionPhotoInstrumentedTest : InstrumentationTestCase() {
    fun testMovingJpegRetainsReadableStillAndTimedAvcTrack() {
        val directory = instrumentation.targetContext.cacheDir
        val still = File.createTempFile("still-", ".jpg", directory)
        val clip = File.createTempFile("clip-", ".mp4", directory)
        val motion = File.createTempFile("motion-test-", ".jpg", directory)
        try {
            val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.CYAN)
            still.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
            val frames = (0..11).map { i ->
                val rgb = IntArray(240 * 320) { pixel -> if (pixel % 240 < i * 18) Color.RED else Color.BLUE }
                MotionBuffer.Frame(i * 100L, 240, 320, rgb)
            }
            MotionPhoto.encode(frames, clip)
            MotionPhoto.combine(still, clip, 700000L, motion)
            val image = BitmapFactory.decodeFile(motion.path)
            assertEquals(240, image.width)
            image.recycle()
            val contents = motion.readBytes()
            assertTrue(contents.toString(Charsets.ISO_8859_1).contains("Item:Length=\""+clip.length()+"\""))
            assertTrue(clip.readBytes().contentEquals(contents.copyOfRange(contents.size - clip.length().toInt(), contents.size)))
            val extractor = MediaExtractor()
            try {
                motion.inputStream().use { extractor.setDataSource(it.fd, motion.length() - clip.length(), clip.length()) }
                val format = extractor.getTrackFormat(0)
                assertEquals("video/avc", format.getString(MediaFormat.KEY_MIME))
                extractor.selectTrack(0)
                var count = 1
                while (extractor.advance()) count++
                assertEquals(frames.size, count)
            } finally { extractor.release() }
        } finally {
            still.delete()
            clip.delete()
            motion.delete()
        }
    }
}
