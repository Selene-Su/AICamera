package com.example.ai_camera.camera

import java.nio.ByteBuffer

/** A sparse sample of the live viewport controls hardware scene HDR on supported cameras. */
internal class AutoHdrMeter {
    private var lastSampleMs = -1L
    private var candidateSinceMs = -1L
    private var changedAtMs = -1L
    private var enabled = false

    /** Returns null between samples. The caller owns the buffer, including its position. */
    fun read(nowMs: Long, pixels: ByteBuffer, rowStride: Int, pixelStride: Int,
             left: Int, top: Int, width: Int, height: Int): Boolean? {
        if (width <= 0 || height <= 0 || pixelStride < 3 || rowStride <= 0) return null
        if (lastSampleMs >= 0 && nowMs - lastSampleMs < 500) return null
        val first = pixels.position().toLong() + top.toLong() * rowStride + left.toLong() * pixelStride
        val last = first + (height - 1L) * rowStride + (width - 1L) * pixelStride + 2
        if (first < 0 || last >= pixels.limit()) return null
        if (lastSampleMs >= 0 && nowMs - lastSampleMs > 1500) candidateSinceMs = -1
        lastSampleMs = nowMs
        // Leave HDR on over a wider range because the hardware can compress both luminance tails.
        val darkThreshold = if (enabled) 66 else 36
        val brightThreshold = if (enabled) 188 else 222
        var dark = 0
        var bright = 0
        for (row in 0 until 16) for (column in 0 until 16) {
            val y = (row * 2 + 1) * height / 32
            val x = (column * 2 + 1) * width / 32
            val offset = first.toInt() + y * rowStride + x * pixelStride
            val r = pixels.get(offset).toInt() and 255
            val g = pixels.get(offset + 1).toInt() and 255
            val b = pixels.get(offset + 2).toInt() and 255
            val luma = (54 * r + 183 * g + 19 * b) shr 8
            if (luma < darkThreshold) dark++
            if (luma > brightThreshold) bright++
        }
        val requiredTail = if (enabled) 8 else 20
        val candidate = dark >= requiredTail && bright >= requiredTail
        if (candidate == enabled) candidateSinceMs = -1
        else if (candidateSinceMs < 0) candidateSinceMs = nowMs
        else if (nowMs - candidateSinceMs >= (if (enabled) 2500 else 1000) &&
            (changedAtMs < 0 || nowMs - changedAtMs >= 5000)) {
            enabled = candidate
            changedAtMs = nowMs
            candidateSinceMs = -1
        }
        return enabled
    }
}
