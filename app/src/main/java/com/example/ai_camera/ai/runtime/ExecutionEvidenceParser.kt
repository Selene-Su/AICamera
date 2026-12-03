package com.example.ai_camera.ai.runtime

/** Parses native allocator evidence conservatively. Availability or initialization is insufficient. */
object ExecutionEvidenceParser {
    data class Delegation(val delegated: Int, val total: Int, val partitions: Int, val source: String)

    fun parse(logs: String, backend: ComputeBackend, expectedOperators: Int?): Delegation? {
        if (backend == ComputeBackend.CPU) return null
        if (backend == ComputeBackend.QNN_HTP) {
            // JIT rewrites each NPU island to one dispatch node. Preserve original-graph
            // counts instead of presenting e.g. 2/3 dispatch nodes as 2/3 original ops.
            val original = Regex("Partitioned subgraph<0>, selected (\\d+) ops, from a total of (\\d+) ops\\. resulted in (\\d+) partitions", RegexOption.IGNORE_CASE)
            for (line in logs.lineSequence()) original.find(line)?.let { match ->
                return Delegation(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt(), line.trim())
            }
        }
        val hardware = if (backend == ComputeBackend.GPU) Regex("(?i)GPU|ClGl|LITERT_CL|LITERT_GL") else Regex("(?i)QNN|Qualcomm|Dispatch|LITERT_NPU")
        val ratio = Regex("Replacing (\\d+) out of (\\d+) node\\(s\\) with delegate.*?yielding (\\d+) partitions", RegexOption.IGNORE_CASE)
        val count = Regex("Replacing (\\d+) node\\(s\\) with delegate.*?yielding (\\d+) partitions", RegexOption.IGNORE_CASE)
        for (line in logs.lineSequence()) {
            if (!hardware.containsMatchIn(line)) continue
            ratio.find(line)?.let { match ->
                return Delegation(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt(), line.trim())
            }
            count.find(line)?.let { match ->
                if (expectedOperators != null) return Delegation(match.groupValues[1].toInt(), expectedOperators, match.groupValues[2].toInt(), line.trim())
            }
        }
        return null
    }
}
