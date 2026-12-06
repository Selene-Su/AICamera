package com.example.ai_camera.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint
import com.example.ai_camera.guidance.TargetOrigin
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** Opt-in replay through the phone's configured service using a camera original staged by the tester. */
@Suppress("DEPRECATION")
class SunnyCloudReplayTest : InstrumentationTestCase() {
    fun testDaylightPlanAndFilterComparison() {
        val args = (instrumentation as CompatibilityTestRunner).replayArguments
        if (args.getString("sunnyCloud") != "1") return
        val context = instrumentation.targetContext
        val raw = checkNotNull(BitmapFactory.decodeFile(File(context.cacheDir, "sunny-test-source.jpg").path,
            BitmapFactory.Options().apply { inSampleSize = 4 }))
        val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(-90f) }, true)
        try {
            val api = CloudCameraApi(CloudBackendSettings.PERSONAL, context)
            val subject = NormalizedBox(.36f, .34f, .55f, .52f)
            val binding = CloudBinding("willow", UUID.randomUUID().toString(), "landscape-4x3")
            val identity = CloudRequestIdentity(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 1L)
            val plan = api.plan(binding, upright, subject, NormalizedPoint(subject.centerX, subject.centerY),
                1f, 1f, 50f, "tree", false, identity, TargetOrigin.USER_REGION, jointContext = context, captureShortSide = 2160)
            assertTrue("Cloud plan: ${plan.reasonCode} ${plan.reason}", plan.proposals.isNotEmpty())
            assertTrue(plan.proposals.all { it.filterId.isFilmStock })
            val box = checkNotNull(plan.crop)
            val l = (box.left * upright.width).roundToInt()
            val t = (box.top * upright.height).roundToInt()
            val frame = Bitmap.createBitmap(upright, l,t, (box.right*upright.width).roundToInt()-l,
                (box.bottom*upright.height).roundToInt()-t)
            try {
                val batch = CloudFilterTrials(context).use { it.render(frame, plan.proposals) }
                val projected = NormalizedBox((subject.left-box.left)/box.width, (subject.top-box.top)/box.height,
                    (subject.right-box.left)/box.width, (subject.bottom-box.top)/box.height)
                val answer = api.filters(binding, identity.copy(requestId = UUID.randomUUID().toString()), plan.planId,
                    UUID.randomUUID().toString(), batch, projected, 1f/box.width, false)
                assertTrue("Cloud filter comparison: ${answer.reasonCode} ${answer.reason}", answer.looks.isNotEmpty() ||
                    answer.reasonCode == "FILTER_UNCERTAIN")
                assertTrue(answer.looks.all { it.recipe.isNoOp || it.recipe.presetId.isFilmStock })
                android.util.Log.i("SunnyCloudReplay", "drafts=${plan.proposals} selected=${answer.looks.map { it.recipe }} status=${answer.reasonCode}")
            } finally { if (frame !== upright) frame.recycle() }
        } finally { upright.recycle(); raw.recycle() }
    }
}
