package com.example.ai_camera.gallery

import android.net.Uri
import android.content.Context
import android.test.InstrumentationTestCase
import java.io.File
import java.io.IOException

@Suppress("DEPRECATION")
class GalleryDraftInstrumentedTest : InstrumentationTestCase() {
    private fun withDraft(run: (Context, GalleryDraft) -> Unit) {
        val target = instrumentation.targetContext
        val testId = "gallery-draft-test-" + java.util.UUID.randomUUID()
        val directory = File(target.cacheDir, testId).apply { check(mkdirs()) }
        val context = object : android.content.ContextWrapper(target) {
            override fun getNoBackupFilesDir(): File = directory
            override fun getSharedPreferences(name: String, mode: Int) =
                target.getSharedPreferences(testId, mode)
        }
        val store = GalleryDraft(context)
        try {
            run(context, store)
        } finally {
            store.clear()
            target.deleteSharedPreferences(testId)
            directory.deleteRecursively()
        }
    }

    fun testRetryUsesSameIdForSameSubmissionAfterEditingTitleOrTheme() = withDraft { context, store ->
        store.select("https://team.example\n1", Uri.parse("content://media/external/images/media/101"))
        store.edit(theme = "9", title = "晚霞")
        store.markAttempted()
        val sent = store.revision

        store.edit(title = "  晚霞　")
        val restored = GalleryDraft(context)
        assertEquals("  晚霞　", restored.title)
        assertEquals("晚霞", restored.submissionTitle)
        assertEquals(sent, restored.revision)
        assertTrue(restored.attempted)

        restored.edit(title = "晚霞映山")
        assertFalse(restored.attempted)
        assertFalse(sent == restored.revision)
        restored.edit(theme = "10", title = "晚霞")
        assertFalse(restored.attempted)
        restored.edit(theme = "9")
        assertEquals(sent, restored.revision)
        assertTrue(restored.attempted)

        restored.renewRevision()
        restored.edit(title = "晚霞映山")
        restored.edit(title = "晚霞")
        assertFalse(restored.attempted)
        assertFalse(sent == restored.revision)
    }

    fun testRetryRotationAndAccountChangeKeepOnlyTheSelectedShare() = withDraft { context, store ->
        val a = "https://team.example\n1"
        val b = "https://team.example\n2"
        val first = Uri.parse("content://media/external/images/media/101")
        val second = Uri.parse("content://media/external/images/media/102")
        val temp = File.createTempFile("gallery-test-", ".jpg", context.cacheDir)
        try {
            store.select(a, first)
            assertTrue(store.publicAudience)
            store.edit(theme = "9", title = "暖调")
            val firstId = store.revision
            temp.writeText("first saved version")
            store.publish(a, first, store.file, temp)
            store.markAttempted()
            val rotated = GalleryDraft(context)
            rotated.select(a, first)
            assertTrue(rotated.attempted)
            // Model a draft created by the previous APK, including one awaiting its upload receipt.
            context.getSharedPreferences("gallery_submission", 0).edit().remove("public_audience").commit()
            assertFalse(rotated.publicAudience)
            assertEquals(firstId, rotated.revision)
            assertEquals("first saved version", rotated.file.readText())
            rotated.edit(title = "黄昏")
            assertFalse(rotated.publicAudience)
            assertFalse(rotated.attempted)
            assertFalse(firstId == rotated.revision)
            val staleTarget = rotated.file
            rotated.select(a, second)
            assertTrue(rotated.publicAudience)
            assertFalse(staleTarget.exists())
            assertEquals("", rotated.title)
            rotated.select(b, second)
            temp.writeText("late first-account copy")
            try {
                store.publish(a, first, staleTarget, temp)
                fail("A late preparation must not resurrect a signed-out account's image")
            } catch (_: IOException) {}
            assertFalse(staleTarget.exists())
            assertFalse(rotated.file.exists())
            assertEquals(b, rotated.owner)
        } finally {
            temp.delete()
        }
    }
}
