package com.example.ai_camera.camera

/** Original publication is the transaction boundary; a failed derivative never rolls it back. */
internal object PhotoSaveTransaction {
    fun <U> save(original: () -> U, filtered: ((U) -> U)?): PhotoSaveResult<U> {
        val originalUri = try {
            original()
        } catch (error: Exception) {
            return PhotoSaveResult(null, error = error)
        } catch (error: OutOfMemoryError) {
            return PhotoSaveResult(null, error = error)
        }
        if (filtered == null) return PhotoSaveResult(originalUri)
        return try {
            PhotoSaveResult(originalUri, filtered(originalUri))
        } catch (error: Exception) {
            PhotoSaveResult(originalUri, warning = PhotoSaveWarning.FILTER_FAILED, error = error)
        } catch (error: OutOfMemoryError) {
            PhotoSaveResult(originalUri, warning = PhotoSaveWarning.FILTER_FAILED, error = error)
        }
    }
}
