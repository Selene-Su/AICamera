package com.example.ai_camera.filter.render

import kotlin.math.roundToInt

/** Bounded LRU of immutable sRGB LUTs. Strength is bucketed to 0.1%, never recomputed per frame. */
class LutMixer(private val maxEntries: Int = 8) : AutoCloseable {
    private data class Key(val target: LutCube, val bucket: Int)
    private val cache = LinkedHashMap<Key, LutCube>(maxEntries, 0.75f, true)
    private val identities = mutableMapOf<Int, LutCube>()

    init { require(maxEntries in 1..32) }

    @Synchronized
    fun mix(target: LutCube, intensity: Float): LutCube {
        val amount = if (intensity.isFinite()) intensity.coerceIn(0f, 1f) else 0f
        val bucket = (amount * 1000).roundToInt()
        if (bucket == 1000) return target
        val identity = identities.getOrPut(target.size) {
            // At most the sizes retained by the bounded cache plus the current one.
            if (identities.size >= maxEntries) identities.clear()
            LutCube.identity(target.size)
        }
        if (bucket == 0) return identity
        val key = Key(target, bucket)
        cache[key]?.let { return it }
        val t = bucket / 1000f
        val output = IntArray(target.size * target.size * target.size)
        for (i in output.indices) {
            val a = identity.colorAt(i); val b = target.colorAt(i)
            var color = -0x1000000
            for (channel in 0..2) {
                val shift = 16 - channel * 8
                val av = (a ushr shift) and 255
                val bv = (b ushr shift) and 255
                color = color or ((av + (bv - av) * t).roundToInt().coerceIn(0, 255) shl shift)
            }
            output[i] = color
        }
        return LutCube(target.size, output).also {
            cache[key] = it
            while (cache.size > maxEntries) cache.remove(cache.keys.first())
        }
    }

    @Synchronized fun cachedEntryCount(): Int = cache.size
    @Synchronized override fun close() { cache.clear(); identities.clear() }
}
