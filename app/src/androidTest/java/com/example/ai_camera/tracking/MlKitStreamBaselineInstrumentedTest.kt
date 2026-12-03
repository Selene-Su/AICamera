package com.example.ai_camera.tracking

import android.graphics.BitmapFactory
import android.os.Debug
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Optional comparison only. Uses a packaged public-domain portrait; never opens the camera/network. */
@Suppress("DEPRECATION")
class MlKitStreamBaselineInstrumentedTest : InstrumentationTestCase() {
    fun testPackagedStreamDetectorBaseline() {
        val bytes = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use { it.readBytes() }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("packaged Grace Hopper fixture must decode", bitmap)
        // The Debug target's MlKitInitProvider initializes the real Application exactly once.
        // Do not explicitly initialize it again; InputImage can use the registered context.
        val options = ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects().build()
        val detector = ObjectDetection.getClient(options)
        val samples = mutableListOf<Double>()
        val ids = mutableSetOf<Int>()
        val frameCounts = mutableListOf<Int>()
        val started = SystemClock.elapsedRealtime()
        val report = JSONObject().apply {
            put("library", "com.google.mlkit:object-detection:17.0.2")
            put("mode", "STREAM_MODE; multiple objects enabled; classification disabled")
            put("backend", "ML Kit internal runtime; per-operator allocation is not exposed/verified")
            put("fixture", "TensorFlow example Grace Hopper US Navy portrait, public domain")
            put("fixtureSource", "https://storage.googleapis.com/download.tensorflow.org/example_images/grace_hopper.jpg")
            put("fixtureSha256", MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) })
            put("fixtureSize", "${bitmap.width}x${bitmap.height}")
            put("networkOperationRequested", false)
            put("scope", "Packaged model compatibility and repeated still-frame task latency; not live-camera accuracy, long-term ReID, real occlusion, or GPU/NPU proof")
        }
        var firstDetectionFrame: Int? = null
        var completed = 0
        var detectedFrames = 0
        var nullTrackingIds = 0
        try {
            // STREAM_MODE can return incomplete early results. Give native startup real
            // wall-clock time, then feed distinct frame wrappers at a camera-like cadence.
            Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)), 20, TimeUnit.SECONDS)
            Thread.sleep(1_000)
            repeat(120) { frame ->
                val input = InputImage.fromBitmap(bitmap, 0)
                val before = SystemClock.elapsedRealtimeNanos()
                val objects = Tasks.await(detector.process(input), 20, TimeUnit.SECONDS)
                val elapsed = (SystemClock.elapsedRealtimeNanos() - before) / 1_000_000.0
                completed++
                if (frame >= 30) samples.add(elapsed)
                if (objects.isNotEmpty()) {
                    detectedFrames++
                    if (firstDetectionFrame == null) firstDetectionFrame = frame + 1
                }
                frameCounts.add(objects.size)
                objects.forEach { obj ->
                    if (obj.trackingId == null) nullTrackingIds++ else ids.add(obj.trackingId!!)
                }
                val remainingMs = 33 - ((SystemClock.elapsedRealtimeNanos() - before) / 1_000_000)
                if (remainingMs > 0) Thread.sleep(remainingMs)
            }
            report.put("status", "completed")
            // Zero detections is a valid negative quality result for a fixed fixture, not fabricated accuracy.
            assertEquals(120, completed)
            assertEquals("STREAM_MODE must attach IDs to every returned object", 0, nullTrackingIds)
        } catch (failure: Throwable) {
            report.put("status", "failed").put("failure", "${failure.javaClass.simpleName}: ${failure.message}")
            throw failure
        } finally {
            detector.close(); bitmap.recycle()
            val memory = Debug.MemoryInfo(); Debug.getMemoryInfo(memory)
            report.put("elapsedMs", SystemClock.elapsedRealtime() - started)
                .put("warmupFrames", 30).put("completedFrames", completed)
                .put("initialWarmupDelayMs", 1_000).put("frameIntervalTargetMs", 33)
                .put("detectedFrames", detectedFrames).put("objectCounts", JSONArray(frameCounts))
                .put("firstDetectionFrame", firstDetectionFrame ?: JSONObject.NULL)
                .put("uniqueStreamIds", JSONArray(ids.toList())).put("nullTrackingIds", nullTrackingIds)
                .put("measuredSamplesMs", JSONArray(samples))
                .put("p50TaskMs", percentile(samples, .50)).put("p95TaskMs", percentile(samples, .95))
                .put("processPssMbAtEnd", memory.totalPss / 1024.0)
                .put("measurementNote", "Task latency excludes 33ms pacing sleep and initial 1s startup delay; first 30 paced frames excluded. PSS is whole test process. Repeated still image cannot establish physical-scene ID stability.")
            File(instrumentation.targetContext.filesDir, "mlkit-stream-baseline-v040.json").writeText(report.toString(2))
        }
    }
    private fun percentile(values: List<Double>, quantile: Double): Any {
        if (values.isEmpty()) return JSONObject.NULL
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * quantile).toInt()]
    }
}
