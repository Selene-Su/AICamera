package com.example.ai_camera.intelligence

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.RuntimeStatistics
import com.example.ai_camera.filter.recommendation.SceneFeatures
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Explicitly invoked 15-minute fixed-image stress. This does not certify live-camera or real-scene quality. */
@Suppress("DEPRECATION")
class PhotographyCompatibilityInstrumentedTest : InstrumentationTestCase() {
    fun testFifteenMinuteOfflineModelCompatibility() {
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use { BitmapFactory.decodeStream(it) }
        checkNotNull(fixture)
        val engine = LearnedPhotographyEngine(context, FilterRankingModel(context))
        val times = ArrayList<Double>(1800)
        val memory = JSONArray()
        val report = JSONObject().put("scope", "15-minute offline fixed public-domain fixture; no live camera")
            .put("fingerprint", android.os.Build.FINGERPRINT)
        val started = SystemClock.elapsedRealtime()
        var lastSample = -30_000L
        var peakPssKb = 0
        var maximumThermalStatus = 0
        var failures = 0
        try {
            do {
                val cycle = SystemClock.elapsedRealtime()
                val timestamp = SystemClock.uptimeMillis()
                val features = SceneFeatures(timestamp, .5f, .2f, .8f, .4f, 0f, 0f, 0f, 0f)
                val t0 = System.nanoTime()
                val result = engine.assess(fixture, emptyList(), features, null, 1f, .5f, 5f, true, timestamp)
                times += (System.nanoTime() - t0) / 1e6
                if (result == null) failures++
                val elapsed = SystemClock.elapsedRealtime() - started
                val thermal = if (android.os.Build.VERSION.SDK_INT >= 29)
                    (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus else -1
                maximumThermalStatus = maxOf(maximumThermalStatus, thermal)
                if (elapsed - lastSample >= 30_000L) {
                    lastSample = elapsed
                    val info = Debug.MemoryInfo(); Debug.getMemoryInfo(info)
                    peakPssKb = maxOf(peakPssKb, info.totalPss)
                    memory.put(JSONObject().put("elapsedMs", elapsed).put("pssKb", info.totalPss).put("thermalStatus", thermal))
                    android.util.Log.i("PhotographyStress", "elapsedMs=$elapsed iterations=${times.size} failures=$failures pssKb=${info.totalPss} thermal=$thermal")
                }
                val remaining = 500L - (SystemClock.elapsedRealtime() - cycle)
                if (remaining > 0) Thread.sleep(remaining)
            } while (SystemClock.elapsedRealtime() - started < 900_000L)
            report.put("elapsedMs", SystemClock.elapsedRealtime() - started).put("iterations", times.size)
                .put("failures", failures).put("assessmentP50Ms", RuntimeStatistics.percentile(times, .5))
                .put("assessmentP95Ms", RuntimeStatistics.percentile(times, .95)).put("peakPssKb", peakPssKb)
                .put("maximumThermalStatus", maximumThermalStatus).put("memoryTimeline", memory)
                .put("models", JSONObject(engine.diagnostics()))
            File(context.filesDir, "photography-15min-compatibility.json").writeText(report.toString(2))
            assertEquals("Fixed-input model assessment failed", 0, failures)
            assertTrue("No sustained model work", times.size >= 300)
            // Compare steady state after model initialization, permitting bounded runtime allocator caching.
            val firstSteady = memory.optJSONObject(2)?.optInt("pssKb") ?: peakPssKb
            val last = memory.optJSONObject(memory.length() - 1)?.optInt("pssKb") ?: peakPssKb
            assertTrue("Sustained memory growth exceeds 80MB", last - firstSteady < 80 * 1024)
        } finally { engine.close(); fixture.recycle() }
    }
}
