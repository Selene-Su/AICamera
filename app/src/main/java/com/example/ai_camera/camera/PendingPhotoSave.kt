package com.example.ai_camera.camera

import androidx.lifecycle.ViewModel
import com.example.ai_camera.filter.FilterRecipe
import java.io.File

internal data class CapturedPhoto(
    val jpeg: File, val recipe: FilterRecipe, val watermark: Boolean, val look: PhotoLook, val format: PhotoFormat,
    val motion: MotionBuffer.Shot? = null, val geometry: CaptureGeometry = CaptureGeometry(),
)

/** The Activity's retained slot owns at most one unpublished photo, including a rotation during I/O. */
internal class PendingPhotoSave : ViewModel() {
    private var active: CapturedPhoto? = null
    private var pending: CapturedPhoto? = null
    private var ended = false
    val busy get() = active != null
    val canRetry get() = pending != null
    var onChange: (() -> Unit)? = null

    fun begin(photo: CapturedPhoto) {
        check(!ended && !busy && !canRetry)
        active = photo
        onChange?.invoke()
    }

    fun retry(): CapturedPhoto? {
        val photo = pending ?: return null
        pending = null
        begin(photo)
        return photo
    }

    fun finish(photo: CapturedPhoto, retain: Boolean) {
        check(active === photo)
        active = null
        if (!ended && retain && photo.jpeg.isFile && photo.jpeg.length() > 0) pending = photo
        else photo.jpeg.delete()
        onChange?.invoke()
    }

    fun discard() {
        pending?.jpeg?.delete()
        pending = null
        onChange?.invoke()
    }

    fun endSession() {
        ended = true
        discard()
    }

    override fun onCleared() {
        onChange = null
        endSession()
    }
}
