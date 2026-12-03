package com.example.ai_camera.ai.runtime

import android.content.Context
import android.os.Build
import org.json.JSONObject

/** A benchmark verdict is valid only for these exact weights, runtime and OS/driver build. */
class BackendPolicyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("verified_model_backends_v1", Context.MODE_PRIVATE)
    private fun key(profile: ModelProfile) = "${profile.modelId}:${profile.sha256}:$RUNTIME_VERSION:${Build.FINGERPRINT}"

    fun preferred(profile: ModelProfile): ComputeBackend = evidence(profile)?.backend ?: ComputeBackend.CPU

    fun evidence(profile: ModelProfile): BackendEvidence? = try {
        prefs.getString(key(profile), null)?.let { value ->
            val j = JSONObject(value)
            BackendEvidence(ComputeBackend.valueOf(j.getString("backend")), j.getInt("delegated"),
                j.getInt("total"), j.getInt("partitions"), j.getDouble("p50"), j.getDouble("p95"),
                j.getDouble("cpuP50"), j.getDouble("cpuP95"), j.getDouble("cosine"), j.getString("source"), j.getDouble("relativeL2"))
                .takeIf { it.eligible }
        }
    } catch (_: Exception) { null }

    fun record(profile: ModelProfile, evidence: BackendEvidence): Boolean {
        if (!evidence.eligible) return false
        if (this.evidence(profile)?.let { it.inferenceP95Ms < evidence.inferenceP95Ms } == true) return false
        return prefs.edit().putString(key(profile), JSONObject().apply {
            put("backend", evidence.backend.name); put("delegated", evidence.delegatedOperators)
            put("total", evidence.totalOperators); put("partitions", evidence.partitions)
            put("p50", evidence.inferenceP50Ms); put("p95", evidence.inferenceP95Ms)
            put("cpuP50", evidence.cpuP50Ms); put("cpuP95", evidence.cpuP95Ms)
            put("cosine", evidence.outputCosine); put("source", evidence.source)
            put("relativeL2", evidence.outputRelativeError)
        }.toString()).commit()
    }

    fun invalidate(profile: ModelProfile) { prefs.edit().remove(key(profile)).apply() }
    companion object { const val RUNTIME_VERSION = "LiteRT-2.3.0_QAIRT-2.50.0" }
}
