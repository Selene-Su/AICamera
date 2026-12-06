package com.example.ai_camera.camerab

import android.test.InstrumentationTestCase
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint
import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackedAnchor
import org.json.JSONArray
import org.json.JSONObject

@Suppress("DEPRECATION")
class CameraBFramingPlanInstrumentedTest : InstrumentationTestCase() {
    private val box = NormalizedBox(.56f,.41f,.66f,.59f)
    private val frame = GrayFrame(ByteArray(80*60), 80, 60, 123L, 100, 7, 3, 12)
    private val anchor = TrackedAnchor(NormalizedPoint(.61f,.5f), 1f, 1, 1f, box, frame)
    private fun response(gain: Double) = JSONObject().put("status","ok").put("sourceFrameId","12")
        .put("compositions", JSONArray()
            .put(JSONObject().put("zoomRatio",1).put("compositionScore",81))
            .put(JSONObject().put("zoomRatio",2).put("compositionScore",78)))
        .put("guidance",JSONObject().put("targetBox",JSONArray(listOf(.4,.25,.5,.5)))
            .put("targetZoomRatio",2).put("scoreGain",gain))

    fun testSmallPositiveGainKeepsFixedOffsetAndTransportsCropCenter() {
        val plan = checkNotNull(CameraBFramingPlan.from(response(.1),12,anchor,box,960,3f))
        assertTrue(plan.offset)
        assertEquals(.65f, plan.sourceCrop.centerX,.00001f)
        assertFalse(plan.safeToZoom(anchor))
        val live = anchor.copy(point = NormalizedPoint(.46f,.5f), box = NormalizedBox(.41f,.41f,.51f,.59f),
            frame = frame.copy(sensorTimestampNs = 124L))
        val projected = checkNotNull(plan.project(live))
        assertTrue(plan.aligned(projected))
        assertTrue(plan.safeToZoom(live))
        assertFalse(plan.safeToZoom(live.copy(box = NormalizedBox(.2f,.4f,.5f,.6f))))
        assertNull(plan.project(live.copy(seedId = 2)))
        assertNull(plan.project(live.copy(frame = frame.copy(epoch = 8))))
        assertNull(CameraBFramingPlan.from(response(.1),11,anchor,box,960,3f))
        assertNull(CameraBFramingPlan.from(response(.1),12,anchor,box,960,3f,124L))
        assertNotNull(CameraBFramingPlan.from(response(.1),12,anchor.copy(frame = frame.copy(frameId=17)),box,960,3f,123L))
    }

    fun testSelectedSubjectWinsCloseCenterScoresWithinHardwareAndDetailLimits() {
        val centered = checkNotNull(CameraBFramingPlan.from(response(0.0),12,anchor,box,960,3f))
        assertFalse(centered.offset)
        assertEquals(2f, centered.targetZoom, .00001f)
        for (plan in listOf(CameraBFramingPlan.from(response(8.0),12,anchor,box,960,1f),
            CameraBFramingPlan.from(response(.1),12,anchor,box,500,3f))) {
            checkNotNull(plan)
            assertFalse(plan.offset)
            assertEquals(1f, plan.targetZoom,.00001f)
            assertEquals(.5f,plan.sourceCrop.centerX,.00001f)
            assertTrue(plan.aligned(checkNotNull(plan.project(anchor))))
        }
    }

    fun testOffsetFromZoomedViewportUsesAbsoluteCommandAndReferencePixels() {
        val source = anchor.copy(zoomRatio = 1.6f)
        val reply = response(2.0)
        reply.getJSONObject("guidance").put("targetZoomRatio",3.2)
        reply.getJSONArray("compositions").getJSONObject(0).put("zoomRatio",1.6)
        val plan = checkNotNull(CameraBFramingPlan.from(reply,12,source,box,960,4f))
        assertTrue(plan.offset)
        assertEquals(3.2f,plan.targetZoom,.0001f)
        assertEquals(.5f,plan.sourceCrop.width,.0001f)
        val closer = checkNotNull(CameraBFramingPlan.from(reply,12,source,box,900,4f))
        assertFalse(closer.offset)
        assertEquals(2f, closer.targetZoom, .0001f)
        val small = checkNotNull(CameraBFramingPlan.from(reply,12,source,box,580,4f))
        assertFalse(small.offset)
        assertEquals(1.6f,small.targetZoom,.0001f)
        assertTrue(small.safeToZoom(source))
    }

    fun testOffsetAtThePhysicalMaximumSurvivesFloatCornerRounding() {
        val request = response(.1)
        request.getJSONObject("guidance").put("targetBox", JSONArray(listOf(.3504, .25, .5, .5)))
        val atLimit = checkNotNull(CameraBFramingPlan.from(request, 12, anchor, box, 960, 2f))
        assertTrue(atLimit.offset)
        assertEquals(2f, atLimit.targetZoom, 0f)
        val belowLimit = checkNotNull(CameraBFramingPlan.from(request, 12, anchor, box, 960, 1.9999f))
        assertFalse(belowLimit.offset)
    }
}
