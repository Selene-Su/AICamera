package com.example.ai_camera.camera

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AtomicPhotoFilePublisherTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun successfulPublicationPreservesEverySourceByteAndLeavesNoPendingFile() {
        val source = temporary.newFile("source.jpg").apply { writeBytes(ByteArray(64 * 1024) { (it * 31).toByte() }) }
        val directory = File(temporary.root, "photos")
        val destination = AtomicPhotoFilePublisher.publish(source, directory, "original.jpg")
        assertArrayEquals(source.readBytes(), destination.readBytes())
        assertEquals(listOf("original.jpg"), directory.listFiles()?.map { it.name })
    }

    @Test fun emptyInputCannotLeaveZeroByteOutputOrPendingFile() {
        val source = temporary.newFile("empty.jpg")
        val directory = temporary.newFolder("photos")
        try {
            AtomicPhotoFilePublisher.publish(source, directory, "original.jpg")
            fail("Empty input must fail")
        } catch (_: IllegalStateException) { }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun missingInputCleansThePartiallyOpenedTemporaryFile() {
        val directory = temporary.newFolder("photos")
        try {
            AtomicPhotoFilePublisher.publish(File(temporary.root, "missing.jpg"), directory, "original.jpg")
            fail("Missing input must fail")
        } catch (_: java.io.FileNotFoundException) { }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun destinationCollisionPreservesPreviouslySavedPhoto() {
        val source = temporary.newFile("new.jpg").apply { writeText("new bytes") }
        val directory = temporary.newFolder("photos")
        val existing = File(directory, "original.jpg").apply { writeText("existing bytes") }
        try {
            AtomicPhotoFilePublisher.publish(source, directory, existing.name)
            fail("Existing output must not be overwritten")
        } catch (_: IllegalStateException) { }
        assertEquals("existing bytes", existing.readText())
        assertEquals(listOf("original.jpg"), directory.listFiles()?.map { it.name })
    }
}
