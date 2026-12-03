package com.example.ai_camera.camerab

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.net.Uri
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** A private, per-job WebView response. RGBA planes follow width and height (two big-endian ints). */
internal object CameraBTrialBatch {
    private val variants = LookCatalog.looks.flatMap { look ->
        val strengths = if (look.presetId == FilterPresetId.NATURAL) listOf(0f)
            else listOf(look.defaultStrength * .55f, look.defaultStrength)
        strengths.map { strength -> look to LookCatalog.recipe(look.presetId, strength) }
    }

    fun manifest() = JSONArray().apply {
        for ((look, recipe) in variants) put(JSONObject().put("displayName", look.displayName)
            .put("family", look.family).put("scenes", JSONArray(look.scenes)).put("qualityPolicy", look.qualityPolicy)
            .put("recipe", recipe.toShotRecipe()))
    }

    fun render(assets: AssetManager, pixels: IntArray, width: Int, height: Int,
               uri: Uri, current: () -> Boolean): ByteArray? {
        fun coord(key: String) = uri.getQueryParameter(key)?.toDoubleOrNull()?.takeIf { it in 0.0..1.0 }
        val x = coord("x") ?: return null
        val y = coord("y") ?: return null
        val w = coord("width") ?: return null
        val h = coord("height") ?: return null
        if (w <= 0 || h <= 0 || x + w > 1.000001 || y + h > 1.000001) return null
        val left = (x * width).roundToInt()
        val top = (y * height).roundToInt()
        val cropWidth = ((x + w) * width).roundToInt() - left
        val cropHeight = ((y + h) * height).roundToInt() - top
        if (cropWidth <= 0 || cropHeight <= 0 || left + cropWidth > width || top + cropHeight > height || !current()) return null
        val crop = Bitmap.createBitmap(pixels, top * width + left, width, cropWidth, cropHeight, Bitmap.Config.ARGB_8888)
        val scale = minOf(1.0, 224.0 / maxOf(cropWidth, cropHeight))
        val sw = maxOf(1, (cropWidth * scale).roundToInt())
        val sh = maxOf(1, (cropHeight * scale).roundToInt())
        val sample = try { Bitmap.createScaledBitmap(crop, sw, sh, true) }
            catch (error: Throwable) { crop.recycle(); throw error }
        if (sample !== crop) crop.recycle()
        try {
            val out = ByteBuffer.allocate(8 + sw * sh * 4 * variants.size)
            out.putInt(sw).putInt(sh)
            val argb = IntArray(sw * sh)
            CpuLutCaptureRenderer(LutRepository(assets)).use { renderer ->
                for ((_, recipe) in variants) {
                    if (!current()) return null
                    val image = renderer.render(sample, recipe)
                    try { image.getPixels(argb, 0, sw, 0, 0, sw, sh) }
                    finally { if (image !== sample) image.recycle() }
                    for (pixel in argb) out.putInt((pixel shl 8) or (pixel ushr 24))
                }
            }
            return out.array()
        } finally { sample.recycle() }
    }
}
