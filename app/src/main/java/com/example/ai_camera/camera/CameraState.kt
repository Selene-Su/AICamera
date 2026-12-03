package com.example.ai_camera.camera

import android.util.Size

enum class PhotoFlash { OFF, AUTO, ON, TORCH }
enum class PhotoHdr { OFF, AUTO, ON }
enum class PhotoFormat(val extension: String, val mimeType: String) {
    JPEG("jpg", "image/jpeg"), PNG("png", "image/png")
}

/** Hardware-reported values; UI must use these limits instead of assuming a zoom/EV range. */
data class CameraState(
    val ready: Boolean = false,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val zoomRatio: Float = 1f,
    val exposureMin: Int = 0,
    val exposureMax: Int = 0,
    val exposureIndex: Int = 0,
    val exposureStepEv: Float = 0f,
    val lowLightSupported: Boolean = false,
    val lowLightEnabled: Boolean = false,
    val isFrontFacing: Boolean = false,
    val capturing: Boolean = false,
    val lensSwitchSupported: Boolean = false,
    val flashSupported: Boolean = false,
    val flashMode: PhotoFlash = PhotoFlash.OFF,
    val hdrSupported: Boolean = false,
    val hdrEnabled: Boolean = false,
    val hdrMode: PhotoHdr = PhotoHdr.OFF,
    val hdrAutoSupported: Boolean = false,
    val focusLocked: Boolean = false,
    val mirrorSelfie: Boolean = false,
    val photoSizes: List<Size> = emptyList(),
    val photoSize: Size? = null,
    val photoFormat: PhotoFormat = PhotoFormat.JPEG,
    val macroSupported: Boolean = false,
    val macroEnabled: Boolean = false,
    val watermarkEnabled: Boolean = false,
    val analysisAvailable: Boolean = true,
    val canRetrySave: Boolean = false,
    val activePhysicalCamera: String? = null,
    val captureViewportShortSide: Int? = null,
)
