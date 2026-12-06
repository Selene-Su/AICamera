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
        cache[assetPath]?.let { return it }
        val film = com.example.ai_camera.filter.LookCatalog.sunnyFilms.find { it.template.lutAssetPath == assetPath }
        if (film != null) {
            val bytes = assets.open(assetPath).use { it.readBytes() }
            val n = 33
            require(bytes.size == n * n * n * 3)
            val colors = IntArray(n * n * n)
            for (r in 0 until n) for (g in 0 until n) for (b in 0 until n) {
                val i = 3 * (r + n * (g + n * b))
                colors[b + n * (g + n * r)] = android.graphics.Color.rgb(
                    bytes[i].toInt() and 255, bytes[i + 1].toInt() and 255, bytes[i + 2].toInt() and 255)
            }
            return remember(assetPath, LutCube(n, colors))
        }
        require(assetPath.startsWith("filters/luts/") && ".." !in assetPath)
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
            return remember(assetPath, LutCube(size, pixels))
        } finally { bitmap.recycle() }
    }

    private fun remember(path: String, cube: LutCube): LutCube {
        cache[path] = cube
        while (cache.size > maxEntries) cache.remove(cache.keys.first())
        return cube
    }

    @Synchronized override fun close() { cache.clear() }
}
