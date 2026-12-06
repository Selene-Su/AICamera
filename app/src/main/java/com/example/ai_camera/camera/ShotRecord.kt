package com.example.ai_camera.camera

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Base64
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.CameraBLook
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Camera state at the shutter. Retries and review copies keep the same capture identity. */
internal data class CaptureGeometry(
    val id: String = UUID.randomUUID().toString(),
    val zoom: Float? = null,
    val viewport: String? = null,
    val rotationDegrees: Int? = null,
    val frontFacing: Boolean? = null,
    val digitalScale: Float = 1f,
) {
    fun toJson(): JSONObject = JSONObject().put("capture_id", id).put("shutter_zoom", zoom)
        .put("viewport_aspect", viewport).put("rotation_degrees", rotationDegrees).put("front_facing", frontFacing)
}

internal fun FilterRecipe.toShotRecipe(): JSONObject {
    val canonical = version == LookCatalog.RECIPE_VERSION
    val renderer = when {
        presetId.isFilmStock -> LookCatalog.FILM_RENDERER
        canonical -> LookCatalog.RENDERER_VERSION
        useColorMatrix -> "android-srgb-matrix-v1"
        else -> "android-lut-v1"
    }
    return JSONObject().put("look_id", if (canonical) LookCatalog.definition(presetId).lookId else presetId.name)
        .put("recipe_version", version).put("renderer_version", renderer).put("strength", intensity.toDouble())
        .apply {
            if (hasPaletteAdjustment) {
                put("palette_x", paletteX.toDouble())
                put("palette_y", paletteY.toDouble())
            }
        }
}

private fun JSONObject.applyStoredPalette(recipe: FilterRecipe): FilterRecipe? {
    if (!has("palette_x") && !has("palette_y")) return recipe
    val x = optDouble("palette_x", Double.NaN)
    val y = optDouble("palette_y", Double.NaN)
    if (x !in 0.0..1.0 || y !in 0.0..1.0) return null
    return recipe.copy(paletteX = x.toFloat(), paletteY = y.toFloat(), intensity = getDouble("strength").toFloat())
}

/** Versioned records are accepted only when both the catalog and operator contract match. */
internal fun JSONObject.canonicalRecipe(): FilterRecipe? {
    if (optDouble("recipe_version", Double.NaN) != LookCatalog.RECIPE_VERSION.toDouble()) return null
    val entry = LookCatalog.find(optString("look_id")) ?: return null
    val expected = if (entry.presetId.isFilmStock) LookCatalog.FILM_RENDERER else LookCatalog.RENDERER_VERSION
    if (optString("renderer_version") != expected) return null
    val strength = optDouble("strength", Double.NaN)
    if (strength !in 0.0..1.0) return null
    val recipe = applyStoredPalette(LookCatalog.recipe(entry.presetId, strength.toFloat())) ?: return null
    return recipe.takeUnless { entry.presetId == FilterPresetId.NATURAL && strength != 0.0 && !it.hasPaletteAdjustment }
}

internal fun JSONObject.nativeRecipe(): FilterRecipe? {
    if (optInt("recipe_version", -1) != 1) return canonicalRecipe()
    val matrix = when (optString("renderer_version")) {
        "android-srgb-matrix-v1" -> true
        "android-lut-v1" -> false
        else -> return null
    }
    val id = FilterPresetId.entries.firstOrNull { it.name == optString("look_id") } ?: return null
    val strength = optDouble("strength", Double.NaN)
    if (strength !in 0.0..1.0) return null
    return applyStoredPalette(FilterCatalog.recipe(id, strength.toFloat()).copy(useColorMatrix = matrix))
}

/** Short private JSON records keep the source reference out of shared files and the original bytes intact. */
internal class ShotRecords(context: Context) {
    private val directory = File(context.filesDir, "shot-records")

    private fun file(uri: Uri): AtomicFile {
        val hash = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(Charsets.UTF_8))
        val key = Base64.encodeToString(hash, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        return AtomicFile(File(directory, "$key.json"))
    }

    fun read(uri: Uri): JSONObject? = try {
        JSONObject(file(uri).openRead().bufferedReader().use { it.readText() })
            .also { require(it.getString("uri") == uri.toString() && it.getString("original_uri").isNotBlank()) }
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    fun remove(uri: Uri) = file(uri).delete()

    fun publish(uri: Uri, record: JSONObject, finishPublication: () -> Unit): Uri {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val target = file(uri)
        val output = target.startWrite()
        try {
            output.write(record.put("uri", uri.toString()).toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (error: Throwable) {
            target.failWrite(output)
            throw error
        }
        try {
            finishPublication()
            return uri
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    companion object {
        fun record(original: Uri, geometry: JSONObject, recipe: FilterRecipe, look: PhotoLook,
                   watermark: Boolean, format: PhotoFormat, sdkLook: CameraBLook? = null): JSONObject {
            val applied = sdkLook?.let {
                JSONObject().put("look_id", it.lookId).put("strength", it.intensity)
                    .put("recipe_version", 1).put("renderer_version", "camera-b-lut-v1")
                    .put("palette_x", it.paletteX).put("palette_y", it.paletteY).put("preset_id", it.presetId)
            } ?: recipe.toShotRecipe()
            return JSONObject().put("original_uri", original.toString()).put("capture", geometry)
                .put("recipe", applied).put("classic", look.classic).put("beauty", look.beauty)
                .put("watermark", watermark).put("format", format.name)
        }
    }
}
