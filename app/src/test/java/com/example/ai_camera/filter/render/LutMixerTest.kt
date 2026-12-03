package com.example.ai_camera.filter.render

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class LutMixerTest {
    private fun inverted(size: Int = 16): LutCube {
        val source = LutCube.identity(size).copyPixels()
        return LutCube(size, IntArray(source.size) { (source[it] xor 0x00ffffff) })
    }

    @Test fun zeroStrengthIsIdentity() {
        assertArrayEquals(LutCube.identity().copyPixels(), LutMixer().mix(inverted(), 0f).copyPixels())
    }

    @Test fun fullStrengthIsExactlyTarget() {
        val target = inverted()
        assertSame(target, LutMixer().mix(target, 1f))
    }

    @Test fun interpolationPreservesIdentityAcrossAllByteValues() {
        val identity = LutCube.identity()
        for (i in 0..255) {
            val color = (0x7f shl 24) or (i shl 16) or ((255 - i) shl 8) or ((i * 13) and 255)
            assertEquals(color, identity.sample(color))
        }
    }

    @Test fun trilinearInterpolationUsesEightCornersAndPreservesAlpha() {
        // A multilinear channel f(R,G,B)=255*R*G*B is recovered by trilinear interpolation.
        val colors = IntArray(8) { index ->
            val r = index / 4; val g = (index / 2) % 2; val b = index % 2
            -0x1000000 or ((255 * r * g * b) shl 16)
        }
        val actual = LutCube(2, colors).sample(0x55808080)
        assertEquals(0x55, actual ushr 24)
        assertEquals(32, (actual ushr 16) and 255)
    }

    @Test fun halfStrengthMixesIdentityAndTarget() {
        val mixed = LutMixer().mix(inverted(), .5f)
        for (color in mixed.copyPixels()) for (shift in listOf(0, 8, 16)) {
            assertTrue(abs(((color ushr shift) and 255) - 128) <= 1)
        }
    }

    @Test fun invalidAndOutOfRangeStrengthsAreSafe() {
        val mixer = LutMixer()
        val target = inverted()
        assertArrayEquals(LutCube.identity().copyPixels(), mixer.mix(target, Float.NaN).copyPixels())
        assertArrayEquals(LutCube.identity().copyPixels(), mixer.mix(target, -.4f).copyPixels())
        assertSame(target, mixer.mix(target, 1.4f))
    }

    @Test fun cacheIsBoundedAndReusesRepeatedStrength() {
        val mixer = LutMixer(3)
        val target = inverted()
        val first = mixer.mix(target, .1f)
        assertSame(first, mixer.mix(target, .1f))
        for (i in 1..99) mixer.mix(target, i / 100f)
        assertEquals(3, mixer.cachedEntryCount())
        mixer.close()
        assertEquals(0, mixer.cachedEntryCount())
    }

    @Test fun cubeDefensivelyCopiesInputAndOutput() {
        val original = LutCube.identity().copyPixels()
        val cube = LutCube(16, original)
        original[0] = 0
        cube.copyPixels()[0] = 0
        assertEquals(-0x1000000, cube.colorAt(0))
    }
}
