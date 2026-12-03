package com.example.ai_camera.filter.recommendation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.test.AndroidTestCase
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox

/** Real Bitmap sampling and ownership checks, without creating a camera or detector. */
@Suppress("DEPRECATION")
class SceneFeatureExtractorInstrumentedTest : AndroidTestCase() {
    fun testGrayStatisticsBorrowBitmapAndThrottleToOneSamplePerSecond() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(128, 128, 128))
        try {
            val extractor = SceneFeatureExtractor()
            val first = checkNotNull(extractor.extract(bitmap, 0, emptyList(), SceneMode.SUBJECT))
            assertEquals(128f / 255f, first.meanLuma, .0001f)
            assertEquals(128f / 255f, first.p10Luma, .0001f)
            assertEquals(first.p10Luma, first.p90Luma, 0f)
            assertEquals(0f, first.meanSaturation, 0f)
            assertEquals(0f, first.warmth, 0f)
            assertFalse(first.deviceStable)
            assertNull(extractor.extract(bitmap, 999, emptyList(), SceneMode.SUBJECT))
            val second = checkNotNull(extractor.extract(bitmap, 1000, emptyList(), SceneMode.SUBJECT))
            assertTrue(second.deviceStable)
            assertFalse(bitmap.isRecycled)
            assertEquals(Color.rgb(128, 128, 128), bitmap.getPixel(10, 10))
        } finally { bitmap.recycle() }
    }

    fun testNewEpochAndCameraSessionResetStabilityWithoutBypassingGlobalSamplingClock() {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GRAY)
        try {
            val extractor = SceneFeatureExtractor()
            assertNotNull(extractor.extract(bitmap, 1000, emptyList(), SceneMode.SUBJECT, 1, 1))
            assertTrue(checkNotNull(extractor.extract(bitmap, 2000, emptyList(), SceneMode.SUBJECT, 1, 1)).deviceStable)
            assertNull(extractor.extract(bitmap, 2001, emptyList(), SceneMode.SUBJECT, 2, 1))
            assertFalse(checkNotNull(extractor.extract(bitmap, 3000, emptyList(), SceneMode.SUBJECT, 2, 1)).deviceStable)
            assertNull(extractor.extract(bitmap, 3001, emptyList(), SceneMode.SUBJECT, 2, 2))
            assertFalse(checkNotNull(extractor.extract(bitmap, 4000, emptyList(), SceneMode.SUBJECT, 2, 2)).deviceStable)
        } finally { bitmap.recycle() }
    }

    fun testSpatialPanWithSameGlobalMeansRemainsUnstable() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            val extractor = SceneFeatureExtractor()
            paintHalves(bitmap, false)
            assertNotNull(extractor.extract(bitmap, 0, emptyList(), SceneMode.LANDSCAPE))
            assertTrue(checkNotNull(extractor.extract(bitmap, 1000, emptyList(), SceneMode.LANDSCAPE)).deviceStable)
            paintHalves(bitmap, true)
            assertFalse(checkNotNull(extractor.extract(bitmap, 2000, emptyList(), SceneMode.LANDSCAPE)).deviceStable)
            assertFalse(bitmap.isRecycled)
        } finally { bitmap.recycle() }
    }

    fun testRecycledBitmapFailureIsIsolatedAndValidFrameCanStillBeSampled() {
        val invalid = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { recycle() }
        val valid = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        try {
            val extractor = SceneFeatureExtractor()
            assertNull(extractor.extract(invalid, 1000, emptyList(), SceneMode.SUBJECT))
            val recovered = checkNotNull(extractor.extract(valid, 1500, emptyList(), SceneMode.SUBJECT))
            assertEquals(1f, recovered.highlightClipRatio, 0f)
            assertNull(extractor.extract(valid, 2000, emptyList(), SceneMode.SUBJECT))
            assertFalse(valid.isRecycled)
        } finally { valid.recycle() }
    }

    fun testNonfinitePersonGeometryIsRejectedWithoutChangingInput() {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val invalidObject = DetectedObject("person", .9f, NormalizedBox(Float.NaN, 0f, 1f, 1f))
        try {
            val extractor = SceneFeatureExtractor()
            assertNull(extractor.extract(bitmap, 0, listOf(invalidObject), SceneMode.SUBJECT))
            val recovered = checkNotNull(extractor.extract(bitmap, 1000, emptyList(), SceneMode.SUBJECT))
            assertTrue(recovered.isValid())
            assertEquals(-1f, recovered.warmth, 0f)
            assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
            assertFalse(bitmap.isRecycled)
        } finally { bitmap.recycle() }
    }

    fun testSamplingIsBoundedForLargeInputAndDoesNotRetainOrRecycleIt() {
        PipelineDiagnostics.reset()
        val bitmap = Bitmap.createBitmap(2560, 1920, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        try {
            val result = SceneFeatureExtractor().extract(bitmap, 1000, emptyList(), SceneMode.SUBJECT)
            assertNotNull(result)
            assertFalse(bitmap.isRecycled)
            assertEquals(4096, SceneFeatureExtractor.MAX_SAMPLES)
            val csv = PipelineDiagnostics.snapshotCsv()
            val count = Regex("filter_feature_samples.current=(\\d+)").find(csv)?.groupValues?.get(1)?.toInt()
            assertNotNull("Sample count diagnostic must be present", count)
            assertTrue(checkNotNull(count) in 1..SceneFeatureExtractor.MAX_SAMPLES)
        } finally { bitmap.recycle() }
    }

    private fun paintHalves(bitmap: Bitmap, reversed: Boolean) {
        val canvas = Canvas(bitmap)
        val paint = Paint()
        paint.color = if (reversed) Color.rgb(200, 200, 200) else Color.rgb(50, 50, 50)
        canvas.drawRect(0f, 0f, 32f, 64f, paint)
        paint.color = if (reversed) Color.rgb(50, 50, 50) else Color.rgb(200, 200, 200)
        canvas.drawRect(32f, 0f, 64f, 64f, paint)
    }
}
