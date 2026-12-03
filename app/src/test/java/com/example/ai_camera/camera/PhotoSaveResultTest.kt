package com.example.ai_camera.camera

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PhotoSaveResultTest {
    @Test fun naturalPublishesOnlyOriginalWithoutCallingFilter() {
        val result = PhotoSaveTransaction.save({ "original" }, null)
        assertTrue(result.originalSaved)
        assertFalse(result.filteredSaved)
        assertEquals("original", result.preferredUri)
        assertNull(result.error)
    }

    @Test fun derivativeFailurePreservesSuccessfulOriginal() {
        val failure = IOException("encoding failed")
        val result = PhotoSaveTransaction.save({ "original" }, { throw failure })
        assertTrue(result.isPartialSuccess)
        assertTrue(result.originalSaved)
        assertFalse(result.filteredSaved)
        assertEquals("original", result.preferredUri)
        assertEquals(PhotoSaveWarning.FILTER_FAILED, result.warning)
        assertSame(failure, result.error)
    }

    @Test fun memoryPressureInFilterStillReturnsOriginal() {
        val result = PhotoSaveTransaction.save({ "original" }, { throw OutOfMemoryError("test") })
        assertTrue(result.isPartialSuccess)
        assertTrue(result.error is OutOfMemoryError)
    }

    @Test fun originalFailureDoesNotAttemptDerivative() {
        var filterCalls = 0
        val result = PhotoSaveTransaction.save<String>({ throw IOException("full storage") }, {
            filterCalls++
            "filtered"
        })
        assertFalse(result.originalSaved)
        assertFalse(result.filteredSaved)
        assertNull(result.preferredUri)
        assertEquals(0, filterCalls)
        assertFalse(result.isPartialSuccess)
    }

    @Test fun bothSuccessesPreferTheFilteredOutput() {
        val order = mutableListOf<String>()
        val result = PhotoSaveTransaction.save({ order.add("original"); "original" }, {
            order.add("filtered"); "filtered"
        })
        assertEquals(listOf("original", "filtered"), order)
        assertTrue(result.originalSaved)
        assertTrue(result.filteredSaved)
        assertEquals("filtered", result.preferredUri)
        assertFalse(result.isPartialSuccess)
    }

    @Test(expected = IllegalArgumentException::class)
    fun filteredResultCannotClaimSuccessWithoutAnOriginal() {
        PhotoSaveResult(null, "filtered")
    }
}
