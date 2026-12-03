package com.example.ai_camera.camera

import org.junit.Assert.*
import org.junit.Test

class ExifMetadataCopierTest {
    @Test fun uprightPixelsAlwaysResetOrientationAndDimensions() {
        for (orientation in 1..8) {
            val output = ExifMetadataCopier.uprightAttributes(mapOf(
                "Orientation" to orientation.toString(), "ImageWidth" to "4000", "ImageLength" to "3000",
            ), 1920, 2560)
            assertEquals("1", output["Orientation"])
            assertEquals("1920", output["ImageWidth"])
            assertEquals("2560", output["ImageLength"])
            assertEquals("1920", output["PixelXDimension"])
            assertEquals("2560", output["PixelYDimension"])
        }
    }

    @Test fun retainsCameraExposureAndSubsecondTimeMetadata() {
        val metadata = mapOf("Make" to "test maker", "Model" to "test camera", "Software" to "camera",
            "DateTimeOriginal" to "2026:11:15 12:00:00", "SubSecTimeOriginal" to "123",
            "ExposureTime" to "1/125", "FNumber" to "18/10", "PhotographicSensitivity" to "100",
            "FocalLength" to "60/10", "FocalLengthIn35mmFilm" to "24", "LensModel" to "test lens")
        val output = ExifMetadataCopier.uprightAttributes(metadata, 640, 480)
        metadata.forEach { (tag, value) -> assertEquals(value, output[tag]) }
    }

    @Test fun gpsIsCopiedOnlyWhenPresentInOriginal() {
        val withoutGps = ExifMetadataCopier.uprightAttributes(emptyMap(), 640, 480)
        assertFalse(withoutGps.keys.any { it.startsWith("GPS") })
        val gps = mapOf("GPSLatitudeRef" to "N", "GPSLatitude" to "1/1,2/1,3/1",
            "GPSLongitudeRef" to "E", "GPSLongitude" to "4/1,5/1,6/1")
        val withGps = ExifMetadataCopier.uprightAttributes(gps, 640, 480)
        gps.forEach { (tag, value) -> assertEquals(value, withGps[tag]) }
    }

    @Test fun excludesStaleOffsetsThumbnailMakerNoteAndColorEncoding() {
        val output = ExifMetadataCopier.uprightAttributes(mapOf("JPEGInterchangeFormat" to "250",
            "JPEGInterchangeFormatLength" to "1000", "MakerNote" to "private", "Compression" to "6",
            "ColorSpace" to "65535", "StripOffsets" to "500", "UnknownVendorTag" to "value"), 640, 480)
        assertEquals(setOf("Orientation", "ImageWidth", "ImageLength", "PixelXDimension", "PixelYDimension"), output.keys)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesInvalidOutputDimensions() {
        ExifMetadataCopier.uprightAttributes(emptyMap(), 0, 1)
    }
}
