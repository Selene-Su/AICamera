package com.example.ai_camera.filter.render

import kotlin.math.roundToInt

/** Immutable encoded-sRGB cube, laid out exactly as Media3 HALD: index = B + N * (G + N * R). */
class LutCube(val size: Int, pixels: IntArray) {
    private val colors = pixels.copyOf()

    init {
        require(size in 2..64)
        require(pixels.size == size * size * size)
    }

    fun colorAt(index: Int): Int = colors[index]
    fun copyPixels(): IntArray = colors.copyOf()

    /** Trilinear interpolation; no objects, arrays or Android dependencies per pixel. */
    fun sample(color: Int): Int {
        val scale = (size - 1) / 255f
        val r = ((color ushr 16) and 255) * scale
        val g = ((color ushr 8) and 255) * scale
        val b = (color and 255) * scale
        val r0 = r.toInt(); val g0 = g.toInt(); val b0 = b.toInt()
        val r1 = minOf(r0 + 1, size - 1)
        val g1 = minOf(g0 + 1, size - 1)
        val b1 = minOf(b0 + 1, size - 1)
        val fr = r - r0; val fg = g - g0; val fb = b - b0
        val c000 = colors[b0 + size * (g0 + size * r0)]
        val c001 = colors[b1 + size * (g0 + size * r0)]
        val c010 = colors[b0 + size * (g1 + size * r0)]
        val c011 = colors[b1 + size * (g1 + size * r0)]
        val c100 = colors[b0 + size * (g0 + size * r1)]
        val c101 = colors[b1 + size * (g0 + size * r1)]
        val c110 = colors[b0 + size * (g1 + size * r1)]
        val c111 = colors[b1 + size * (g1 + size * r1)]
        val outR = channel(16, c000, c001, c010, c011, c100, c101, c110, c111, fr, fg, fb)
        val outG = channel(8, c000, c001, c010, c011, c100, c101, c110, c111, fr, fg, fb)
        val outB = channel(0, c000, c001, c010, c011, c100, c101, c110, c111, fr, fg, fb)
        return (color and -0x1000000) or (outR shl 16) or (outG shl 8) or outB
    }

    private fun channel(shift: Int, c000: Int, c001: Int, c010: Int, c011: Int,
                        c100: Int, c101: Int, c110: Int, c111: Int,
                        fr: Float, fg: Float, fb: Float): Int {
        val b00 = mix((c000 ushr shift) and 255, (c001 ushr shift) and 255, fb)
        val b01 = mix((c010 ushr shift) and 255, (c011 ushr shift) and 255, fb)
        val b10 = mix((c100 ushr shift) and 255, (c101 ushr shift) and 255, fb)
        val b11 = mix((c110 ushr shift) and 255, (c111 ushr shift) and 255, fb)
        return (b00 + (b01 - b00) * fg +
            ((b10 + (b11 - b10) * fg) - (b00 + (b01 - b00) * fg)) * fr)
            .roundToInt().coerceIn(0, 255)
    }

    private fun mix(a: Int, b: Int, f: Float) = a + (b - a) * f

    companion object {
        fun identity(size: Int = 16): LutCube {
            require(size in 2..64)
            val colors = IntArray(size * size * size)
            for (r in 0 until size) for (g in 0 until size) for (b in 0 until size) {
                colors[b + size * (g + size * r)] = -0x1000000 or
                    ((r * 255f / (size - 1)).roundToInt() shl 16) or
                    ((g * 255f / (size - 1)).roundToInt() shl 8) or
                    (b * 255f / (size - 1)).roundToInt()
            }
            return LutCube(size, colors)
        }
    }
}
