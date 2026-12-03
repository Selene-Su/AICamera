package com.example.ai_camera.intelligence

import kotlin.math.exp

/** Small, local Bradley-Terry ranking head. Zero weights mean unknown, never a trained prior. */
class PairwisePreferenceModel(val choices: Int, val dimensions: Int) {
    private val weights = Array(choices) { FloatArray(dimensions) }
    var acceptedCaptures: Int = 0
        private set
    private val chosenCounts = IntArray(choices)
    val ready: Boolean get() = synchronized(this) { acceptedCaptures >= 12 && chosenCounts.count { it > 0 } >= 2 }

    @Synchronized fun scores(features: FloatArray): FloatArray {
        requireValid(features)
        return FloatArray(choices) { choice -> dot(weights[choice], features) }
    }

    /** One successful photograph is one noisy observation, irrespective of the card count. */
    @Synchronized fun observeCapture(features: FloatArray, selected: Int, compared: Set<Int>): Boolean {
        requireValid(features)
        require(selected in 0 until choices)
        val alternatives = compared.filter { it in 0 until choices && it != selected }
        if (alternatives.isEmpty()) return false
        val norm = features.sumOf { (it * it).toDouble() }.toFloat().coerceAtLeast(1f)
        for (alternative in alternatives) {
            val margin = (dot(weights[selected], features) - dot(weights[alternative], features)).coerceIn(-12f, 12f)
            // Capture is evidence of acceptance, not an explicit aesthetic rating. Small bounded update.
            val step = .12f / (1f + exp(margin)) / alternatives.size / norm
            for (i in features.indices) {
                weights[selected][i] = (weights[selected][i] * .9995f + step * features[i]).coerceIn(-2f, 2f)
                weights[alternative][i] = (weights[alternative][i] * .9995f - step * features[i]).coerceIn(-2f, 2f)
            }
        }
        acceptedCaptures++
        chosenCounts[selected]++
        return true
    }

    @Synchronized fun snapshot(): String = buildString {
        append("v1:").append(choices).append(':').append(dimensions).append(':').append(acceptedCaptures).append(':')
        append(chosenCounts.joinToString(",")).append(':')
        append(weights.flatMap { it.toList() }.joinToString(","))
    }

    @Synchronized fun restore(snapshot: String): Boolean = runCatching {
        val fields = snapshot.split(':')
        require(fields.size == 6 && fields[0] == "v1")
        val savedChoices = fields[1].toInt()
        require(savedChoices in 1..choices && fields[2].toInt() == dimensions)
        val count = fields[3].toInt().also { require(it in 0..1_000_000) }
        val counts = fields[4].split(',').map { it.toInt() }
        require(counts.size == savedChoices && counts.all { it in 0..count } && counts.sumOf { it.toLong() } == count.toLong())
        val values = fields[5].split(',').map { it.toFloat() }
        require(values.size == savedChoices * dimensions && values.all { it.isFinite() && it in -2f..2f })
        reset()
        for (c in 0 until savedChoices) {
            chosenCounts[c] = counts[c]
            for (i in 0 until dimensions) weights[c][i] = values[c * dimensions + i]
        }
        acceptedCaptures = count
        true
    }.getOrDefault(false)

    @Synchronized fun reset() { weights.forEach { it.fill(0f) }; chosenCounts.fill(0); acceptedCaptures = 0 }
    private fun requireValid(features: FloatArray) {
        require(features.size == dimensions && features.all { it.isFinite() && it in -4f..4f })
    }
    private fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }
}
