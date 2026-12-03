package com.example.ai_camera.camera

import java.io.File
import java.io.FileOutputStream

/** API 24..28 publication: never expose half-written destination files. */
internal object AtomicPhotoFilePublisher {
    fun publish(source: File, directory: File, name: String): File {
        check(directory.isDirectory || directory.mkdirs()) { "Photo directory unavailable" }
        val destination = File(directory, name)
        val pending = File.createTempFile(".pending-", ".jpg", directory)
        try {
            FileOutputStream(pending).use { output ->
                source.inputStream().use { it.copyTo(output) }
                output.fd.sync()
            }
            check(pending.length() > 0 && !destination.exists()) { "Invalid photo destination" }
            check(pending.renameTo(destination)) { "Unable to publish photo" }
            return destination
        } finally {
            pending.delete()
        }
    }
}
