package com.example.ai_camera.camera

import androidx.exifinterface.media.ExifInterface
import java.io.File

/** Copies only understood metadata; never offsets, thumbnails or maker-specific data. */
object ExifMetadataCopier {
    // EXIF tag names are kept as strings to make the exact policy testable on the JVM.
    val safeTags: Set<String> = setOf(
        "DateTime", "DateTimeOriginal", "DateTimeDigitized",
        "SubSecTime", "SubSecTimeOriginal", "SubSecTimeDigitized",
        "OffsetTime", "OffsetTimeOriginal", "OffsetTimeDigitized",
        "Make", "Model", "Software", "ExposureTime", "FNumber",
        "PhotographicSensitivity", "ISOSpeedRatings", "FocalLength", "FocalLengthIn35mmFilm",
        "WhiteBalance", "Flash", "LensMake", "LensModel",
        "GPSVersionID", "GPSLatitudeRef", "GPSLatitude", "GPSLongitudeRef", "GPSLongitude",
        "GPSAltitudeRef", "GPSAltitude", "GPSTimeStamp", "GPSDateStamp",
        "GPSProcessingMethod", "GPSAreaInformation", "GPSDOP", "GPSMeasureMode",
        "GPSSatellites", "GPSStatus", "GPSSpeedRef", "GPSSpeed",
        "GPSTrackRef", "GPSTrack", "GPSImgDirectionRef", "GPSImgDirection",
        "GPSMapDatum", "GPSDestLatitudeRef", "GPSDestLatitude", "GPSDestLongitudeRef",
        "GPSDestLongitude", "GPSDestBearingRef", "GPSDestBearing", "GPSDestDistanceRef",
        "GPSDestDistance", "GPSDifferential", "GPSHPositioningError",
    )

    /** Width/height describe already-upright encoded pixels, regardless of input orientation. */
    fun uprightAttributes(source: Map<String, String>, width: Int, height: Int): Map<String, String> {
        require(width > 0 && height > 0)
        return source.filterKeys { it in safeTags }.toMutableMap().apply {
            put("Orientation", "1")
            put("ImageWidth", width.toString())
            put("ImageLength", height.toString())
            put("PixelXDimension", width.toString())
            put("PixelYDimension", height.toString())
        }
    }

    fun copyToUpright(source: File, destination: File, width: Int, height: Int) {
        val original = ExifInterface(source)
        val values = safeTags.mapNotNull { tag -> original.getAttribute(tag)?.let { tag to it } }.toMap()
        val output = ExifInterface(destination)
        uprightAttributes(values, width, height).forEach { (tag, value) -> output.setAttribute(tag, value) }
        output.saveAttributes()
    }
}
