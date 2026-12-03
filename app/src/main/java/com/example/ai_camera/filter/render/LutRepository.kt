package com.example.ai_camera.filter.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.security.MessageDigest
import org.json.JSONObject

/** Loads only project-generated, SHA-verified assets without Android density scaling. */
class LutRepository(private val assets: AssetManager, private val maxEntries: Int = 4) : AutoCloseable {
    private val cache = LinkedHashMap<String, LutCube>(maxEntries, 0.75f, true)
    private val manifest by lazy {
        JSONObject(assets.open("filters/filter_catalog.json").bufferedReader().use { it.readText() })
    }

    init { require(maxEntries in 1..16) }

    @Synchronized
    fun load(assetPath: String): LutCube {
        require(assetPath.startsWith("filters/luts/") && ".." !in assetPath)
        cache[assetPath]?.let { return it }
        val entries = manifest.getJSONArray("presets")
        val expected = (0 until entries.length()).asSequence().map { entries.getJSONObject(it) }
            .firstOrNull { it.getString("lut") == assetPath }
            ?: error("LUT missing from generated catalog")
        check(manifest.getString("colorDomain") == "sRGB-encoded")
        val bytes = assets.open(assetPath).use { it.readBytes() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(hash == expected.getString("sha256")) { "LUT SHA256 mismatch" }
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = Bitmap.Config.ARGB_8888 }))
        try {
            val size = bitmap.width
            require(size in 2..64 && bitmap.height == size * size)
            require(bitmap.config == Bitmap.Config.ARGB_8888)
            val pixels = IntArray(size * size * size)
            bitmap.getPixels(pixels, 0, size, 0, 0, size, size * size)
            return LutCube(size, pixels).also {
                cache[assetPath] = it
                while (cache.size > maxEntries) cache.remove(cache.keys.first())
            }
        } finally { bitmap.recycle() }
    }

    @Synchronized override fun close() { cache.clear() }
}
