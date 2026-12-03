package com.example.ai_camera.ai.runtime

enum class ComputeBackend { CPU, GPU, QNN_HTP }

/** A versioned, immutable model contract. No backend choice belongs in a business module. */
data class ModelProfile(
    val modelId: String,
    val assetPath: String,
    val sha256: String,
    val inputShape: List<Int>,
    val outputElements: Int,
    val inputName: String? = null,
    val outputName: String? = null,
    val precision: String = "float32",
    val operatorCount: Int? = null,
) {
    init {
        require(modelId.isNotBlank() && assetPath.isNotBlank())
        require(sha256.matches(Regex("[a-f0-9]{64}")))
        require(inputShape.isNotEmpty() && inputShape.all { it > 0 })
        require(inputShape.fold(1L) { n, d -> n * d } <= 16_777_216L)
        require(outputElements > 0)
    }
    val inputElements: Int get() = inputShape.fold(1) { n, d -> n * d }
}

data class RuntimeInitResult(val initialized: Boolean, val diagnostics: RuntimeDiagnostics)
data class ModelInput(val values: FloatArray)
data class ModelOutput(val values: FloatArray, val elapsedMs: Double)

data class RuntimeDiagnostics(
    val modelId: String,
    val requestedBackend: ComputeBackend,
    /** Null means execution was not independently verified; allocation is never proof. */
    val actualBackend: ComputeBackend?,
    val loadedBackend: ComputeBackend?,
    val initializationMs: Double = 0.0,
    val warmupMs: Double = 0.0,
    val delegatedOperatorCount: Int? = null,
    val totalOperatorCount: Int? = null,
    val partitions: Int? = null,
    val unsupportedOps: List<String> = emptyList(),
    val fallbackReason: String? = null,
    val evidence: String = "No execution evidence collected",
    val inputShape: List<Int> = emptyList(),
    val p50Ms: Double = 0.0,
    val p95Ms: Double = 0.0,
    val peakMemoryMb: Int = 0,
)

/** Synchronous and thread confined: initialize, infer and close on the same worker. */
interface ModelRuntime : AutoCloseable {
    fun initialize(profile: ModelProfile): RuntimeInitResult
    fun infer(input: ModelInput): ModelOutput
    fun diagnostics(): RuntimeDiagnostics
    override fun close()
}

data class BackendEvidence(
    val backend: ComputeBackend,
    val delegatedOperators: Int,
    val totalOperators: Int,
    val partitions: Int,
    val inferenceP50Ms: Double,
    val inferenceP95Ms: Double,
    val cpuP50Ms: Double,
    val cpuP95Ms: Double,
    val outputCosine: Double,
    val source: String,
    val outputRelativeError: Double = 0.0,
) {
    /** Mixed graphs are reported but never silently admitted as the default accelerator. */
    val eligible: Boolean get() = backend != ComputeBackend.CPU &&
        delegatedOperators > 0 && delegatedOperators == totalOperators && partitions == 1 &&
        inferenceP50Ms > 0 && inferenceP95Ms >= inferenceP50Ms &&
        inferenceP50Ms < cpuP50Ms * 0.95 && inferenceP95Ms <= cpuP95Ms &&
        outputCosine.isFinite() && outputCosine >= 0.995 &&
        outputRelativeError.isFinite() && outputRelativeError in 0.0..0.02 && source.isNotBlank()
}

object RuntimeStatistics {
    fun percentile(values: Collection<Double>, fraction: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val index = kotlin.math.ceil(fraction.coerceIn(0.0, 1.0) * sorted.size).toInt() - 1
        return sorted[index.coerceIn(0, sorted.lastIndex)]
    }
    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || a.size != b.size) return Double.NaN
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        a.indices.forEach { i -> dot += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return if (aa > 0.0 && bb > 0.0) dot / kotlin.math.sqrt(aa * bb) else Double.NaN
    }
    fun relativeL2(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || a.size != b.size) return Double.NaN
        var error = 0.0; var magnitude = 0.0
        a.indices.forEach { i ->
            val difference = a[i].toDouble() - b[i]
            error += difference * difference; magnitude += a[i].toDouble() * a[i]
        }
        return if (magnitude > 1e-20) kotlin.math.sqrt(error / magnitude) else Double.NaN
    }
}

object VisionModelProfiles {
    val APPEARANCE = ModelProfile(
        "mobilenet_v3_small_embedding_v1", "models/mobilenet_v3_small_embedding.tflite",
        "b3ad0401a3585ca765e3796c71204b512c9d7907cf3bad6b292f595afaed9d3f",
        listOf(1, 224, 224, 3), 1024,
        "serving_default_inputs:0", "StatefulPartitionedCall:0", operatorCount = 110,
    )
    val AESTHETIC = ModelProfile(
        "nima_mobilenet_ava_v1", "nima_aesthetic_fp16.tflite",
        "09b69bc5d2a04f1639d646e6e1f7d06989dcfa77819f01d6465e4517567ab95a",
        listOf(1, 224, 224, 3), 10,
        "serving_default_keras_tensor:0", "StatefulPartitionedCall_1:0",
        precision = "float16 weights / float32 IO", operatorCount = 86,
    )
    val SCENE = ModelProfile(
        "places365_resnet18_v1", "places_fp16.tflite",
        "8eb6c7ee5ec21be435d6d11f24bd68e13199bb457ff4c01fb07bde213f289d39",
        listOf(1, 3, 224, 224), 365,
        "serving_default_args_0", "serving_default_output_0_output",
        precision = "float16 weights / float32 IO", operatorCount = 61,
    )
}
