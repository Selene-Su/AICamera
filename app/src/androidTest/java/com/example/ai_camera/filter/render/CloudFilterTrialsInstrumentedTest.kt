package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import android.graphics.Color
import android.test.AndroidTestCase
import com.example.ai_camera.filter.FilterPresetId
import java.io.ByteArrayOutputStream

@Suppress("DEPRECATION")
class CloudFilterTrialsInstrumentedTest : AndroidTestCase() {
    fun testEncodedCandidatesMatchTheCaptureRendererAtTheOfferedStrength() {
        val frame = Bitmap.createBitmap(IntArray(97 * 83) { i ->
            Color.rgb((i * 7) and 255, (i * 17) and 255, (i * 29) and 255)
        }, 97, 83, Bitmap.Config.ARGB_8888)
        try {
            CloudFilterTrials(context).use { trials ->
                val proposals = listOf(CloudFilterProposal(FilterPresetId.POSITIVE_FILM, .37f),
                    CloudFilterProposal(FilterPresetId.MONO, .78f))
                val batch = trials.render(frame, proposals)
                val choices = batch.trials
                assertEquals(5, choices.map { it.candidateId }.toSet().size)
                assertEquals(FilterPresetId.NATURAL, choices.first().recipe.presetId)
                assertTrue(choices.any { it.recipe.presetId == FilterPresetId.POSITIVE_FILM && it.recipe.intensity == .37f })
                assertTrue(choices.any { it.recipe.presetId == FilterPresetId.MONO && it.recipe.intensity == .78f })
                assertTrue(choices.filter { it.recipe.presetId == FilterPresetId.MONO }.map { it.recipe.intensity }.distinct().size > 1)
                val originalOnly = trials.render(frame, emptyList())
                assertEquals(batch.sourceFrameSha256, originalOnly.sourceFrameSha256)
                assertEquals(FilterPresetId.NATURAL, originalOnly.trials.single().recipe.presetId)
                assertFalse(originalOnly.trials.single().recipe.intensity > 0f)
                CpuLutCaptureRenderer(LutRepository(context.assets)).use { capture ->
                    for (choice in choices) {
                        val copy = checkNotNull(frame.copy(Bitmap.Config.ARGB_8888, true))
                        val saved = capture.renderOwned(copy, choice.recipe)
                        val bytes = ByteArrayOutputStream().use { out ->
                            assertTrue(saved.compress(Bitmap.CompressFormat.JPEG, 92, out))
                            out.toByteArray()
                        }
                        assertTrue("Mismatch for ${choice.recipe}", bytes.contentEquals(choice.jpeg))
                        if (saved !== copy) saved.recycle()
                        copy.recycle()
                    }
                }
            }
        } finally { frame.recycle() }
    }
}
