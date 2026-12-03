package com.example.ai_camera.ai.runtime

import android.test.InstrumentationTestCase
import org.json.JSONObject
import java.io.File

/** Reproduces the observed MobileNet/QNN partition failure and validates usable CPU recovery. */
@Suppress("DEPRECATION")
class BackendRouterFallbackInstrumentedTest : InstrumentationTestCase() {
    fun testObservedHtpPartitionFailureRecoversOnceToTheCpuBaseline() {
        val context = instrumentation.targetContext.applicationContext
        val profile = VisionModelProfiles.APPEARANCE
        val input = ModelInput(FloatArray(profile.inputElements) { index -> (index % 256) / 255f })
        val routed = BackendRouter(context).open(profile, ComputeBackend.QNN_HTP)
        val output: ModelOutput
        val diagnostics: RuntimeDiagnostics
        try {
            output = routed.infer(input)
            diagnostics = routed.diagnostics()
            assertEquals(ComputeBackend.QNN_HTP, diagnostics.requestedBackend)
            assertEquals("Known 109/110 QNN graph must recover to CPU on this tested runtime", ComputeBackend.CPU, diagnostics.loadedBackend)
            assertEquals(ComputeBackend.CPU, diagnostics.actualBackend)
            assertTrue("Failure reason must survive recovery", !diagnostics.fallbackReason.isNullOrBlank())
            assertEquals(profile.outputElements, output.values.size)
            assertTrue(output.values.all { it.isFinite() })
        } finally { routed.close() }
        val cpu = BackendRouter(context).open(profile, ComputeBackend.CPU)
        val baseline = try { cpu.infer(input).values } finally { cpu.close() }
        val cosine = RuntimeStatistics.cosine(baseline, output.values)
        val relative = RuntimeStatistics.relativeL2(baseline, output.values)
        assertTrue(cosine >= .999999)
        assertEquals(0.0, relative, 1e-7)
        File(context.filesDir, "runtime-fallback-v040.json").writeText(JSONObject().apply {
            put("modelId", profile.modelId); put("sha256", profile.sha256)
            put("requestedBackend", diagnostics.requestedBackend.name)
            put("actualBackend", diagnostics.actualBackend?.name)
            put("loadedBackend", diagnostics.loadedBackend?.name)
            put("fallbackReason", diagnostics.fallbackReason)
            put("inferenceMs", output.elapsedMs); put("outputCosineAgainstCpu", cosine)
            put("outputRelativeL2AgainstCpu", relative)
            put("scope", "Observed HTP initialization/warmup failure, one CPU recovery; same immutable input and weights")
        }.toString(2))
    }
}
