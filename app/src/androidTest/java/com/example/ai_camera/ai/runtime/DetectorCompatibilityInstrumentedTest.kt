package com.example.ai_camera.ai.runtime

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.YoloObjectDetector
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.GuidanceEngine
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.tracking.AssociationEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

@Suppress("DEPRECATION")
class DetectorCompatibilityInstrumentedTest : InstrumentationTestCase() {
    fun testYoloDetectsAndLocatesPersonInPortraitAndWideFrame() {
        val target = instrumentation.targetContext
        val portrait = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val wide = Bitmap.createBitmap(800, 480, Bitmap.Config.ARGB_8888)
        val placement = Rect(488, 150, 744, 450)
        try {
            Canvas(wide).apply {
                drawColor(Color.rgb(50, 55, 60))
                drawBitmap(portrait, null, placement, Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val initStart = SystemClock.elapsedRealtimeNanos()
            YoloObjectDetector(target).use { detector ->
                val initMs = (SystemClock.elapsedRealtimeNanos() - initStart) / 1e6
                val detected = DetectionFrame(detector.detect(portrait), timestampMs = 1000L)
                val portraitPerson = findPerson(detected.objects)
                val portraitBox = portraitPerson.box
                assertTrue("Portrait box should cover the subject", portraitBox.left < .5f &&
                    portraitBox.right > .5f && portraitBox.top < .5f && portraitBox.bottom > .5f &&
                    portraitBox.width > .45f && portraitBox.height > .55f)
                val guidance = GuidanceEngine()
                assertEquals(TargetOrigin.USER_OBJECT, guidance.selectSubjectAt(.5f, .28f, detected, portrait.width, portrait.height))
                assertEquals("person", guidance.update(detected, 1f, .5f, 5f).target?.label)
                val expected = NormalizedBox(
                    (placement.left + portraitBox.left * placement.width()) / wide.width,
                    (placement.top + portraitBox.top * placement.height()) / wide.height,
                    (placement.left + portraitBox.right * placement.width()) / wide.width,
                    (placement.top + portraitBox.bottom * placement.height()) / wide.height,
                )
                val wideSamples = JSONArray()
                repeat(3) {
                    val started = SystemClock.elapsedRealtimeNanos()
                    val results = detector.detect(wide)
                    val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                    val person = findPerson(results)
                    val iou = AssociationEngine.iou(person.box, expected)
                    assertTrue("Person box ${person.box} should overlap translated portrait box $expected (IoU=$iou)", iou >= .65f)
                    wideSamples.put(JSONObject().put("detectMs", elapsedMs)
                        .put("score", person.score.toDouble()).put("iou", iou.toDouble())
                        .put("box", boxJson(person.box)))
                }
                val evidence = JSONObject().put("modelAsset", YoloObjectDetector.MODEL_ASSET)
                    .put("backendName", detector.backendName)
                    .put("scope", "Bundled public-domain portrait and three calls on its translated copy")
                    .put("initializeMs", initMs).put("portraitScore", portraitPerson.score.toDouble())
                    .put("portraitBox", boxJson(portraitBox)).put("wideExpectedBox", boxJson(expected))
                    .put("wideSamples", wideSamples)
                File(target.filesDir, "yolo26s-compatibility.json").writeText(evidence.toString(2))
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("stream", "\nYOLO_COMPATIBILITY $evidence\n")
                })
            }
        } finally {
            wide.recycle()
            portrait.recycle()
        }
    }

    private fun findPerson(objects: List<DetectedObject>): DetectedObject {
        for (obj in objects) {
            val box = obj.box
            assertTrue("Invalid detection: $obj", obj.score in 0f..1f &&
                box.left in 0f..1f && box.top in 0f..1f && box.right in 0f..1f && box.bottom in 0f..1f &&
                box.width > 0f && box.height > 0f)
        }
        return checkNotNull(objects.filter { it.label == "person" && it.score >= .5f }.maxByOrNull { it.score }) {
            "No selectable person in fixture: $objects"
        }
    }

    private fun boxJson(box: NormalizedBox): JSONArray = JSONArray()
        .put(box.left.toDouble()).put(box.top.toDouble()).put(box.right.toDouble()).put(box.bottom.toDouble())
}
