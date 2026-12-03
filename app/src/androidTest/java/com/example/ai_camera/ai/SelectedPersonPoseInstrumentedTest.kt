package com.example.ai_camera.ai

import android.graphics.BitmapFactory
import android.test.InstrumentationTestCase
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidancePhase
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.google.mediapipe.framework.image.BitmapImageBuilder

@Suppress("DEPRECATION")
class SelectedPersonPoseInstrumentedTest : InstrumentationTestCase() {
    fun testBundledLandmarkerOnlyMeasuresSelectedPerson() {
        val bitmap = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use(BitmapFactory::decodeStream)
        val image = BitmapImageBuilder(bitmap).build()
        val detector = SelectedPersonPose(instrumentation.targetContext)
        val person = DetectedObject("person", .95f, NormalizedBox(0f, 0f, 1f, 1f))
        val state = GuidanceState(GuidancePhase.READY, person, null, null, 1f, 1f,
            targetOrigin = TargetOrigin.USER_OBJECT, trackId = 7L, observedAtMs = 100L)
        try {
            assertNull(detector.observe(image, listOf(person), null, 100))
            val pose = detector.observe(image, listOf(person), state, 150)
            assertNotNull("Bundled pose model should locate the selected portrait's nose and shoulders", pose)
            assertEquals(7L, pose!!.trackId)
            assertTrue(pose.nose.y < maxOf(pose.rightShoulder.y, pose.leftShoulder.y))
            assertNull(detector.observe(image, emptyList(), state, 400))
            assertNull(detector.observe(image, listOf(person), state.copy(trackId = null), 600))
        } finally {
            detector.close()
            image.close()
        }
    }
}
