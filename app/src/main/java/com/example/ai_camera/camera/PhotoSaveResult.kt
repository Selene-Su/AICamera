package com.example.ai_camera.camera

enum class PhotoSaveWarning { FILTER_FAILED, MOTION_UNAVAILABLE }

/** URI type is generic so failure semantics can be verified without Android framework mocks. */
data class PhotoSaveResult<out U>(
    val originalUri: U?,
    val filteredUri: U? = null,
    val warning: PhotoSaveWarning? = null,
    val error: Throwable? = null,
) {
    init {
        require(filteredUri == null || originalUri != null) { "Filtered output requires a saved original" }
        require(warning != PhotoSaveWarning.FILTER_FAILED || originalUri != null && filteredUri == null) {
            "Filter failure warning requires an original-only result"
        }
    }

    val originalSaved: Boolean get() = originalUri != null
    val filteredSaved: Boolean get() = filteredUri != null
    val preferredUri: U? get() = filteredUri ?: originalUri
    val isPartialSuccess: Boolean get() = originalSaved && warning == PhotoSaveWarning.FILTER_FAILED
}
