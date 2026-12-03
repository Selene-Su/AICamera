package com.example.ai_camera.ai.runtime

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.util.Log
import com.example.ai_camera.BuildConfig
import com.example.ai_camera.intelligence.AdaptiveLutModel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs independently of the camera and lock screen. Writes real measurements, never fabricated values. */
@Suppress("DEPRECATION")
class ModelRuntimeBenchmarkInstrumentedTest : InstrumentationTestCase() {
    private data class Run(val json: JSONObject, val output: FloatArray?, val logs: String)

    fun testCpuGpuQnnVisualModelsAndFallback() {
        val context = instrumentation.targetContext
        val profiles = listOf(VisionModelProfiles.APPEARANCE, VisionModelProfiles.AESTHETIC,
            VisionModelProfiles.SCENE, AdaptiveLutModel.PROFILE)
        val results = JSONArray()
        val accepted = JSONArray()
        val start = SystemClock.elapsedRealtime()
        File(context.filesDir, "runtime-benchmark-v040.json").delete()
        fun checkpoint() {
            File(context.filesDir, "runtime-benchmark-v040-partial.json").writeText(JSONObject()
                .put("partial", true).put("pid", Process.myPid()).put("sourceSha256", BuildConfig.SOURCE_SNAPSHOT_SHA256)
                .put("results", results).put("acceptedPolicies", accepted).toString(2))
        }
        checkpoint()
        profiles.forEach { profile ->
            val input = makeInput(profile)
            val cpu = runBackend(context, profile, ComputeBackend.CPU, input)
            results.put(cpu.json)
            checkpoint()
            assertNotNull("CPU baseline must run for ${profile.modelId}: ${cpu.json}", cpu.output)
            listOf(ComputeBackend.GPU, ComputeBackend.QNN_HTP).forEach { backend ->
                val run = runBackend(context, profile, backend, input)
                val cosine = if (run.output != null) RuntimeStatistics.cosine(cpu.output!!, run.output) else Double.NaN
                val relativeL2 = if (run.output != null) RuntimeStatistics.relativeL2(cpu.output!!, run.output) else Double.NaN
                run.json.put("cpuOutputCosine", if (cosine.isFinite()) cosine else JSONObject.NULL)
                    .put("cpuOutputRelativeL2Error", if (relativeL2.isFinite()) relativeL2 else JSONObject.NULL)
                if (run.output != null) run.json.put("cpuOutputMaxAbsError", run.output.indices.maxOf { kotlin.math.abs(run.output[it] - cpu.output!![it]) })
                val delegation = ExecutionEvidenceParser.parse(run.logs, backend, profile.operatorCount)
                if (delegation != null) {
                    run.json.put("delegatedOperators", delegation.delegated).put("totalOperators", delegation.total)
                        .put("partitions", delegation.partitions).put("operatorEvidence", delegation.source)
                        .put("delegationPlanObserved", true)
                }
                if (delegation != null && run.output != null) {
                    run.json
                        .put("actualBackend", if (delegation.delegated == delegation.total) backend.name else "${backend.name}+CPU")
                    val proof = BackendEvidence(backend, delegation.delegated, delegation.total, delegation.partitions,
                        run.json.getDouble("p50Ms"), run.json.getDouble("p95Ms"), cpu.json.getDouble("p50Ms"),
                        cpu.json.getDouble("p95Ms"), cosine, delegation.source, relativeL2)
                    val selected = BackendPolicyStore(context).record(profile, proof)
                    run.json.put("eligibleForDefault", proof.eligible).put("policyRecorded", selected)
                    if (selected) accepted.put("${profile.modelId}:$backend")
                } else {
                    run.json.put("eligibleForDefault", false).put("policyRecorded", false)
                    if (delegation == null) run.json.put("operatorEvidence", "Unavailable: native Kotlin API exposes no per-node execution plan; see raw logcat")
                }
                results.put(run.json)
                checkpoint()
            }
        }
        // Deterministic failure injection at model admission exercises bounded failure without camera access.
        val badProfile = VisionModelProfiles.APPEARANCE.copy(sha256 = "0".repeat(64))
        try {
            BackendRouter(context).open(badProfile, ComputeBackend.GPU).close()
            fail("Corrupt model must be rejected by both primary and CPU fallback")
        } catch (_: IllegalStateException) { }
        val report = JSONObject().apply {
            put("runtime", BackendPolicyStore.RUNTIME_VERSION)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("sourceSha256", BuildConfig.SOURCE_SNAPSHOT_SHA256)
            put("pid", Process.myPid())
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("fingerprint", Build.FINGERPRINT)
            put("soc", if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER}/${Build.SOC_MODEL}" else Build.HARDWARE)
            put("api", Build.VERSION.SDK_INT); put("elapsedMs", SystemClock.elapsedRealtime() - start)
            put("input", "TensorFlow official grace_hopper.jpg, US Navy public-domain portrait, SHA256 a8ca6d734765703b09728ab47fe59f473d93ae3967fc24c7c0288c3c7adb7130. One portrait validates cross-backend output agreement, not dataset-level accuracy.")
            put("results", results); put("acceptedPolicies", accepted)
            put("fallbackIntegrityCheck", "Corrupt model SHA rejected; CPU fallback also rejects mismatched weights")
        }
        val file = File(context.filesDir, "runtime-benchmark-v040.json")
        file.writeText(report.toString(2))
        Log.i(TAG, "BENCHMARK_REPORT path=${file.absolutePath} elapsedMs=${SystemClock.elapsedRealtime() - start} accepted=$accepted")
    }

    private fun runBackend(context: Context, profile: ModelProfile, backend: ComputeBackend, input: FloatArray): Run {
        val marker = "BENCHMARK_BEGIN ${profile.modelId} $backend ${SystemClock.elapsedRealtimeNanos()}"
        Log.i(TAG, marker)
        val json = JSONObject().put("modelId", profile.modelId).put("sha256", profile.sha256)
            .put("requestedBackend", backend.name).put("actualBackend", JSONObject.NULL)
            .put("staticOriginalOperatorCount", profile.operatorCount ?: JSONObject.NULL)
        var runtime: ModelRuntime? = null
        val before = environment(context)
        var output: FloatArray? = null
        try {
            // Strict runtime: no router fallback can contaminate a hardware benchmark.
            val engine = LiteRtModelRuntime(context, backend)
            runtime = engine
            val init = engine.initialize(profile)
            json.put("initializationMs", init.diagnostics.initializationMs).put("warmupMs", init.diagnostics.warmupMs)
            if (!init.initialized) throw IllegalStateException(init.diagnostics.fallbackReason)
            val modelInput = ModelInput(input)
            repeat(12) { engine.infer(modelInput) }
            val samples = ArrayList<Double>()
            repeat(100) {
                val result = engine.infer(modelInput)
                samples.add(result.elapsedMs)
                output = result.values
            }
            json.put("iterations", samples.size).put("p50Ms", RuntimeStatistics.percentile(samples, .5))
                .put("p95Ms", RuntimeStatistics.percentile(samples, .95)).put("samplesMs", JSONArray(samples))
            // 10 s sustained model workload, paced at 20 Hz; does not require the user to unlock the phone.
            val stressStart = SystemClock.elapsedRealtime()
            var stressFrames = 0
            while (SystemClock.elapsedRealtime() - stressStart < 10_000) {
                val tick = SystemClock.elapsedRealtime()
                engine.infer(modelInput); stressFrames++
                val remaining = 50 - (SystemClock.elapsedRealtime() - tick)
                if (remaining > 0) Thread.sleep(remaining)
            }
            json.put("sustainedMs", SystemClock.elapsedRealtime() - stressStart).put("sustainedFrames", stressFrames)
                .put("peakProcessPssMb", engine.diagnostics().peakMemoryMb)
                .put("completedSynchronizedInference", true)
                .put("actualBackend", if (backend == ComputeBackend.CPU) "CPU" else "UNVERIFIED_PENDING_NATIVE_OPERATOR_EVIDENCE")
        } catch (failure: Throwable) {
            output = null
            json.put("failure", "${failure.javaClass.simpleName}: ${failure.message}")
                .put("completedSynchronizedInference", false)
        } finally { runtime?.close() }
        json.put("environmentBefore", before).put("environmentAfter", environment(context))
        val rawLogs = readOwnLogs()
        val logs = rawLogs.substringAfterLast(marker, rawLogs)
        File(context.filesDir, "runtime-${profile.modelId}-${backend.name}.log").writeText(logs)
        val warnings = logs.lineSequence().filter {
            it.contains("unsupported", true) || it.contains("not supported", true) || it.contains("fallback", true)
        }.take(40).toList()
        json.put("unsupportedOpWarnings", JSONArray(warnings))
        Log.i(TAG, "BENCHMARK_END model=${profile.modelId} requested=$backend completed=${output != null}")
        return Run(json, output, logs)
    }

    private fun readOwnLogs(): String = try {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "--pid=${Process.myPid()}")
            .redirectErrorStream(true).start()
        val reader = Executors.newSingleThreadExecutor { task -> Thread(task, "benchmark-log-reader").apply { isDaemon = true } }
        try {
            reader.submit<String> { process.inputStream.bufferedReader().use { it.readText() } }.get(2, TimeUnit.SECONDS)
        } finally {
            process.destroy()
            reader.shutdownNow()
        }
    } catch (failure: Exception) { "Own-logcat unavailable: ${failure.javaClass.simpleName}" }

    private fun environment(context: Context): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val memory = Debug.MemoryInfo(); Debug.getMemoryInfo(memory)
        return JSONObject().apply {
            put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
            put("batteryTemperatureC", (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
            put("batteryPercent", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
            put("charging", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
            put("chargeCounterUah", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER))
            put("currentNowUa", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))
            put("thermalStatus", if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else JSONObject.NULL)
            put("processPssMb", memory.totalPss / 1024.0)
            put("note", "Short workload while charging: battery current and temperature are trends, not isolated model energy measurements")
        }
    }

    private fun makeInput(profile: ModelProfile): FloatArray {
        val nchw = profile.inputShape[1] == 3
        val size = if (nchw) profile.inputShape[2] else profile.inputShape[1]
        val original = instrumentation.context.assets.open("runtime/grace_hopper.jpg").use { BitmapFactory.decodeStream(it) }
        checkNotNull(original) { "Official benchmark fixture missing" }
        val bitmap = Bitmap.createScaledBitmap(original, size, size, true)
        if (original !== bitmap) original.recycle()
        val pixels = IntArray(size * size); bitmap.getPixels(pixels, 0, size, 0, 0, size, size); bitmap.recycle()
        val result = FloatArray(profile.inputElements)
        val mean = floatArrayOf(.485f, .456f, .406f); val std = floatArrayOf(.229f, .224f, .225f)
        pixels.forEachIndexed { index, rgb ->
            val channels = intArrayOf((rgb shr 16) and 255, (rgb shr 8) and 255, rgb and 255)
            repeat(3) { channel ->
                result[if (nchw) channel * pixels.size + index else index * 3 + channel] =
                    if (nchw) (channels[channel] / 255f - mean[channel]) / std[channel]
                    else if (profile.modelId == VisionModelProfiles.AESTHETIC.modelId) channels[channel] / 127.5f - 1f
                    else channels[channel] / 255f
            }
        }
        return result
    }
    companion object { private const val TAG = "AICameraBenchmark" }
}
