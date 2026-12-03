package com.example.ai_camera.cloud

import android.graphics.BitmapFactory
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint
import java.io.File
import java.util.UUID

/** Explicit public coffee fixture replay through the production Android plan/render/select API. */
@Suppress("DEPRECATION")
class JointCloudReplayTest : InstrumentationTestCase() {
    fun testPublicStillLife() {
        val runner = instrumentation as CompatibilityTestRunner
        if (runner.replayArguments.getString("publicJointReplay") != "true") return
        val context = runner.targetContext
        val jpeg = File(context.filesDir, "cloud-eval/still_life.jpg").readBytes()
        assertEquals("e7dc8710f8bd887a4fc6a87742f81c86303a271c265250ec09100ddb86499273", CloudFilterTrials.sha256(jpeg))
        val image = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
        try {
            val id = UUID.randomUUID().toString()
            val result = CloudCameraApi("http://127.0.0.1:8788").plan(
                CloudBinding("public-coffee", "coffee-reference", "v2-upright"), image,
                NormalizedBox(.063f, .233f, .785f, .653f), NormalizedPoint(.5f, .397f),
                1.3f, .6f, 5f, "cup", false, CloudRequestIdentity(id, "plan", 1L),
                jointContext = context, captureShortSide = 2400)
            assertEquals("JOINT_SELECTED", result.reasonCode)
            assertNotNull(result.crop)
        } finally { image.recycle() }
    }
}
