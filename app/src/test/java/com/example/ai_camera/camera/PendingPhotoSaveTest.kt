package com.example.ai_camera.camera

import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PendingPhotoSaveTest {
    @get:Rule val files = TemporaryFolder()
    private fun shot() = CapturedPhoto(files.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) },
        FilterCatalog.recipe(FilterPresetId.MONO, .7f), true, PhotoLook(true, 35), PhotoFormat.PNG)

    @Test fun retriesUseTheSameFrozenPhotoAndNeverRepublishAfterSuccess() {
        val slot = PendingPhotoSave()
        val shot = shot()
        slot.begin(shot)
        assertTrue(slot.busy)
        assertNull(slot.retry())
        slot.finish(shot, retain = true)
        assertTrue(slot.canRetry)
        repeat(2) {
            assertSame(shot, slot.retry())
            assertFalse(slot.canRetry)
            assertArrayEquals(byteArrayOf(1, 2, 3), shot.jpeg.readBytes())
            slot.finish(shot, retain = it == 0)
        }
        assertNull(slot.retry())
        assertFalse(shot.jpeg.exists())
    }

    @Test fun discardReleasesFileAndSessionEndCleansLateFailure() {
        val slot = PendingPhotoSave()
        val first = shot()
        slot.begin(first)
        slot.finish(first, retain = true)
        slot.discard()
        assertNull(slot.retry())
        assertFalse(first.jpeg.exists())
        val second = shot()
        slot.begin(second)
        slot.endSession()
        assertTrue(second.jpeg.exists()) // background publisher still owns this input
        slot.finish(second, retain = true)
        assertFalse(second.jpeg.exists())
        assertFalse(slot.canRetry)
    }
}
