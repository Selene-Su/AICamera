package com.example.ai_camera.camera

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class AutoHdrMeterTest {
    private fun frame(left: Int, right: Int): ByteBuffer {
        val data = ByteBuffer.allocate(135 * 16 + 1)
        data.position(1)
        for (y in 0 until 16) for (x in 0 until 32) {
            val value = (if (x < 16) left else right).toByte()
            repeat(3) { data.put(1 + y * 135 + x * 4 + it, value) }
        }
        return data
    }

    @Test fun stableBothTailsEnableHdrThenSustainedNormalRangeDisablesIt() {
        val meter = AutoHdrMeter()
        fun read(t: Long, pixels: ByteBuffer) = meter.read(t, pixels, 135, 4, 0, 0, 32, 16)
        val contrast = frame(12, 242)
        assertEquals(false, read(0, contrast))
        assertNull(read(200, contrast))
        assertEquals(false, read(500, contrast))
        assertEquals(true, read(1000, contrast))
        val compressed = frame(52, 202)
        for (t in 1500L..4000L step 500) assertEquals(true, read(t, compressed))
        val normal = frame(120, 150)
        for (t in 4500L..6500L step 500) assertEquals(true, read(t, normal))
        assertEquals(false, read(7000, normal))
        assertEquals(1, contrast.position())
    }

    @Test fun meteringOnlySeesTheViewportAndRejectsUniformDarkOrBrightScenes() {
        val data = frame(12, 242)
        for (left in listOf(0, 16)) {
            val meter = AutoHdrMeter()
            for (t in 0L..3000L step 500) assertEquals(false, meter.read(t, data, 135, 4, left, 0, 16, 16))
        }
    }
}
