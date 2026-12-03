package com.example.ai_camera.ai.runtime

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.ArrayDeque

/** Standalone CompiledModel: no Play-services download, no camera dependency. */
class LiteRtModelRuntime(
    context: Context,
    private val backend: ComputeBackend,
    private val verifiedEvidence: BackendEvidence? = null,
) : ModelRuntime {
    private val app = context.applicationContext
    private var owner: Long? = null
    private var compiled: CompiledModelBridge? = null
    private var profile: ModelProfile? = null
    private val durations = ArrayDeque<Double>()
    private val statisticsLock = Any()
    private var completedInferences = 0L
    @Volatile private var peakMemoryMb = 0
    private var closed = false
    @Volatile private var report = RuntimeDiagnostics("uninitialized", backend, null, null)

    private fun checkOwner() {
        val current = Thread.currentThread().id
        if (owner == null) owner = current
        check(owner == current) { "LiteRT must be created, run and closed on one worker thread" }
    }

    override fun initialize(profile: ModelProfile): RuntimeInitResult {
        checkOwner()
        check(!closed && compiled == null) { "Runtime already initialized or closed" }
        this.profile = profile
        val start = SystemClock.elapsedRealtimeNanos()
        report = RuntimeDiagnostics(profile.modelId, backend, null, null,
            inputShape = profile.inputShape, totalOperatorCount = profile.operatorCount)
        try {
            verifyModel(profile)
            if (backend == ComputeBackend.QNN_HTP) {
                if (Build.VERSION.SDK_INT < 31) throw IllegalStateException("QNN HTP requires API31+")
                check(Build.SOC_MANUFACTURER.contains("Qualcomm", true) || Build.SOC_MANUFACTURER.equals("QTI", true)) {
                    "Device SoC is not Qualcomm: ${Build.SOC_MANUFACTURER}/${Build.SOC_MODEL}"
                }
                val directory = File(app.applicationInfo.nativeLibraryDir)
                listOf("libLiteRtCompilerPlugin_Qualcomm.so", "libLiteRtDispatch_Qualcomm.so", "libQnnHtp.so").forEach {
                    check(File(directory, it).isFile) { "QNN runtime library is absent: $it" }
                }
            }
            Log.i(TAG, "MODEL_BEGIN id=${profile.modelId} requested=$backend sha256=${profile.sha256}")
            compiled = CompiledModelBridge.create(app, backend.name, profile.assetPath, profile.inputName, profile.inputShape)
            val initMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
            val warmStart = SystemClock.elapsedRealtimeNanos()
            runModel(ModelInput(FloatArray(profile.inputElements)))
            val warmMs = (SystemClock.elapsedRealtimeNanos() - warmStart) / 1e6
            report = report.copy(
                loadedBackend = backend,
                actualBackend = if (backend == ComputeBackend.CPU) ComputeBackend.CPU else verifiedEvidence?.backend,
                initializationMs = initMs, warmupMs = warmMs,
                delegatedOperatorCount = verifiedEvidence?.delegatedOperators,
                partitions = verifiedEvidence?.partitions,
                evidence = verifiedEvidence?.source ?: if (backend == ComputeBackend.CPU)
                    "CPU-only CompiledModel completed output readback" else
                    "Inference and readback completed; operator/backend evidence must be collected separately",
            )
            sampleMemory()
            Log.i(TAG, "MODEL_READY id=${profile.modelId} requested=$backend actual=${report.actualBackend ?: "UNVERIFIED"} initMs=$initMs warmupMs=$warmMs")
            return RuntimeInitResult(true, diagnostics())
        } catch (failure: Throwable) {
            releaseResources()
            report = report.copy(initializationMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6,
                fallbackReason = "${failure.javaClass.simpleName}: ${failure.message}")
            Log.w(TAG, "MODEL_FAILED id=${profile.modelId} requested=$backend reason=${report.fallbackReason}")
            if (failure is VirtualMachineError && failure !is OutOfMemoryError) throw failure
            return RuntimeInitResult(false, report)
        }
    }

    private fun verifyModel(profile: ModelProfile) {
        val digest = MessageDigest.getInstance("SHA-256")
        app.assets.open(profile.assetPath).use { stream ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        check(actual == profile.sha256) { "Model SHA256 mismatch for ${profile.modelId}" }
    }

    private fun runModel(input: ModelInput): ModelOutput {
        val contract = checkNotNull(profile)
        require(input.values.size == contract.inputElements) { "Input tensor element count mismatch" }
        val start = SystemClock.elapsedRealtimeNanos()
        // Bridge includes output readback: run() alone is not a latency sample.
        val values = checkNotNull(compiled).run(input.values)
        check(values.size == contract.outputElements && values.all { it.isFinite() }) { "Invalid model output tensor" }
        return ModelOutput(values, (SystemClock.elapsedRealtimeNanos() - start) / 1e6)
    }

    override fun infer(input: ModelInput): ModelOutput {
        checkOwner(); check(!closed && compiled != null) { "Runtime is not available" }
        return runModel(input).also {
            val sampleMemoryNow = synchronized(statisticsLock) {
                durations.addLast(it.elapsedMs)
                if (durations.size > 240) durations.removeFirst()
                completedInferences++
                completedInferences % 20 == 0L
            }
            if (sampleMemoryNow) sampleMemory()
        }
    }

    private fun sampleMemory() {
        val memory = Debug.MemoryInfo()
        Debug.getMemoryInfo(memory)
        peakMemoryMb = maxOf(peakMemoryMb, (memory.totalPss + 1023) / 1024)
    }

    override fun diagnostics(): RuntimeDiagnostics = synchronized(statisticsLock) { report.copy(
        p50Ms = RuntimeStatistics.percentile(durations, 0.50),
        p95Ms = RuntimeStatistics.percentile(durations, 0.95), peakMemoryMb = peakMemoryMb,
    ) }

    private fun releaseResources() {
        // Each resource is released even if another native close fails.
        runCatching { compiled?.close() }; compiled = null
    }
    override fun close() { checkOwner(); if (!closed) { closed = true; releaseResources() } }
    companion object { const val TAG = "AICameraRuntime" }
}
