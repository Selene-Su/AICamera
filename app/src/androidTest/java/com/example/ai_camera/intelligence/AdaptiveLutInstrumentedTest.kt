package com.example.ai_camera.intelligence

import android.graphics.BitmapFactory
import android.test.InstrumentationTestCase
import com.example.ai_camera.filter.FilterPresetId
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/** Real model/output readback against the pinned PyTorch author weights, plus independent LUT samples. */
@Suppress("DEPRECATION")
class AdaptiveLutInstrumentedTest : InstrumentationTestCase() {
    fun testPinnedClassifierAndBasisMatchAuthorReference() {
        val context = instrumentation.targetContext
        val references = JSONObject(context.assets.open("models/adaptive_lut/parity_reference.json")
            .bufferedReader().use { it.readText() }).getJSONArray("fixtures")
        val model = AdaptiveLutModel(context)
        val report = JSONObject().put("modelId", AdaptiveLutModel.PROFILE.modelId)
            .put("modelSha256", AdaptiveLutModel.PROFILE.sha256)
            .put("scope", "deterministic 256px RGB fixture; numerical conversion and basis layout, not scene preference validation")
        val results = JSONArray()
        try {
            for (i in 0 until references.length()) {
                val reference = references.getJSONObject(i)
                val image = checkNotNull(context.assets.open(reference.getString("imageAsset")).use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false })
                })
                try {
                    val prediction = model.predict(image)
                    val expected = reference.getJSONArray("pytorchWeights")
                    val maxWeightError = (0..2).maxOf { abs(prediction.weights[it] - expected.getDouble(it).toFloat()) }
                    assertTrue(prediction.numericallyValid)
                    assertTrue("Classifier coefficients differ from PyTorch: $maxWeightError",
                        maxWeightError <= reference.getDouble("maximumWeightError"))
                    assertTrue(prediction.presetDistances.keys.containsAll(FilterPresetId.entries))
                    assertTrue(prediction.presetDistances.values.all { it.isFinite() && it in 0f..1f })
                    assertTrue(prediction.presetScores.values.all { it.isFinite() && it in 0f..1f })
                    val samples = reference.getJSONArray("lutSamples")
                    var maxChannelError = 0
                    for (j in 0 until samples.length()) {
                        val sample = samples.getJSONObject(j)
                        val input = sample.getJSONArray("inputRgb")
                        val output = sample.getJSONArray("outputRgb")
                        val color = -0x1000000 or (input.getInt(0) shl 16) or (input.getInt(1) shl 8) or input.getInt(2)
                        val actual = prediction.lut.sample(color)
                        for (channel in 0..2) maxChannelError = maxOf(maxChannelError,
                            abs(((actual ushr (16 - channel * 8)) and 255) - output.getInt(channel)))
                    }
                    assertTrue("Basis layout/mixing differs from author samples: $maxChannelError", maxChannelError <= 2)
                    results.put(JSONObject().put("imageAsset", reference.getString("imageAsset"))
                        .put("weights", JSONArray(prediction.weights)).put("maxWeightError", maxWeightError)
                        .put("maxLutChannelError", maxChannelError).put("clippedChannelRatio", prediction.clippedChannelRatio)
                        .put("presetDistances", JSONObject(prediction.presetDistances.mapKeys { it.key.name })))
                } finally { image.recycle() }
            }
            report.put("cases", results).put("runtime", model.diagnostics().toString()).put("passed", true)
            File(context.filesDir, "adaptive-lut-parity.json").writeText(report.toString(2))
        } finally { model.close() }
    }

    fun testMalformedMixingCoefficientsAreRejected() {
        val model = AdaptiveLutModel(instrumentation.targetContext)
        try {
            for (weights in listOf(floatArrayOf(1f), floatArrayOf(1f, Float.NaN, 0f),
                    floatArrayOf(1f, Float.POSITIVE_INFINITY, 0f))) {
                try { model.compose(weights); fail("Invalid coefficients must not produce a LUT") }
                catch (_: IllegalArgumentException) { }
            }
        } finally { model.close() }
    }
}
