package com.example.ai_camera.ai.runtime

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log

/** A per-model router; only benchmark-verified acceleration is eligible for the default path. */
class BackendRouter(context: Context) {
    private val app = context.applicationContext
    private val policies = BackendPolicyStore(app)

    fun open(profile: ModelProfile, requested: ComputeBackend? = null, allowFallback: Boolean = true): ModelRuntime {
        val desired = requested ?: policies.preferred(profile)
        return RoutedModelRuntime(profile, desired, allowFallback)
    }

    private inner class RoutedModelRuntime(
        private val contract: ModelProfile,
        private val requested: ComputeBackend,
        private val allowFallback: Boolean,
    ) : ModelRuntime {
        private var active: LiteRtModelRuntime? = null
        private var fallback: String? = null
        private var initialized = false
        private var closed = false

        init { initialize(contract) }

        override fun initialize(profile: ModelProfile): RuntimeInitResult {
            check(profile == contract && !closed)
            if (initialized) return RuntimeInitResult(active != null, diagnostics())
            initialized = true
            var runtime = LiteRtModelRuntime(app, requested, policies.evidence(contract)?.takeIf { it.backend == requested })
            val first = runtime.initialize(contract)
            if (!first.initialized) {
                fallback = first.diagnostics.fallbackReason
                runtime.close()
                if (requested == ComputeBackend.CPU || !allowFallback) throw IllegalStateException(fallback)
                policies.invalidate(contract)
                runtime = cpuFallback("initialization")
            }
            active = runtime
            return RuntimeInitResult(true, diagnostics())
        }

        private fun cpuFallback(stage: String): LiteRtModelRuntime {
            Log.w(LiteRtModelRuntime.TAG, "FALLBACK id=${contract.modelId} from=$requested to=CPU stage=$stage reason=$fallback")
            return LiteRtModelRuntime(app, ComputeBackend.CPU).also {
                val result = it.initialize(contract)
                if (!result.initialized) { it.close(); throw IllegalStateException(result.diagnostics.fallbackReason) }
            }
        }

        override fun infer(input: ModelInput): ModelOutput {
            check(!closed)
            var runtime = checkNotNull(active)
            if (Build.VERSION.SDK_INT >= 29 && runtime.diagnostics().loadedBackend != ComputeBackend.CPU &&
                (app.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                fallback = "Severe thermal pressure"
                runtime.close(); runtime = cpuFallback("thermal"); active = runtime
            }
            return try { runtime.infer(input) } catch (failure: RuntimeException) {
                if (!allowFallback || runtime.diagnostics().loadedBackend == ComputeBackend.CPU) throw failure
                fallback = "${failure.javaClass.simpleName}: ${failure.message}"
                policies.invalidate(contract)
                runtime.close()
                active = cpuFallback("inference")
                checkNotNull(active).infer(input) // Exactly one bounded retry.
            } catch (failure: LinkageError) {
                if (!allowFallback || runtime.diagnostics().loadedBackend == ComputeBackend.CPU) throw failure
                fallback = "${failure.javaClass.simpleName}: ${failure.message}"
                policies.invalidate(contract); runtime.close(); active = cpuFallback("inference_linkage")
                checkNotNull(active).infer(input)
            }
        }

        override fun diagnostics(): RuntimeDiagnostics = (active?.diagnostics() ?: RuntimeDiagnostics(
            contract.modelId, requested, null, null,
        )).copy(requestedBackend = requested, fallbackReason = fallback)

        override fun close() { if (!closed) { active?.close(); active = null; closed = true } }
    }
}
