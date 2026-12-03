package com.example.ai_camera.ai.runtime

import org.junit.Assert.*
import org.junit.Test

class ExecutionEvidenceParserTest {
    @Test fun allocationAndCapabilityLogsDoNotProveExecution() {
        assertNull(ExecutionEvidenceParser.parse("GPU accelerator loaded\nCreated GPU delegate", ComputeBackend.GPU, 110))
        assertNull(ExecutionEvidenceParser.parse("Replacing 110 node(s) with delegate (XNNPACK) node, yielding 1 partitions for subgraph 0.", ComputeBackend.GPU, 110))
    }
    @Test fun nativePartitionCountIsPreservedIncludingPartialDelegation() {
        val e = ExecutionEvidenceParser.parse("Replacing 109 out of 110 node(s) with delegate (GPU) node, yielding 3 partitions", ComputeBackend.GPU, 110)!!
        assertEquals(109, e.delegated); assertEquals(110, e.total); assertEquals(3, e.partitions)
    }
    @Test fun litertOpenClDelegateIsIdentifiedWithoutTreatingCpuDelegateAsGpu() {
        val e = ExecutionEvidenceParser.parse("Replacing 110 out of 110 node(s) with delegate (LITERT_CL) node, yielding 1 partitions for subgraph 0 (main).", ComputeBackend.GPU, 110)!!
        assertEquals(110, e.delegated); assertEquals(110, e.total); assertEquals(1, e.partitions)
    }
    @Test fun npuJitReportsOriginalGraphRatherThanRewrittenDispatchNodeCounts() {
        val logs = "Partitioned subgraph<0>, selected 109 ops, from a total of 110 ops. resulted in 2 partitions.\n" +
            "Replacing 2 out of 3 node(s) with delegate (DispatchDelegate) node, yielding 3 partitions for subgraph 0"
        val e = ExecutionEvidenceParser.parse(logs, ComputeBackend.QNN_HTP, 110)!!
        assertEquals(109, e.delegated); assertEquals(110, e.total); assertEquals(2, e.partitions)
    }
}
