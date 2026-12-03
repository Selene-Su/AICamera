package com.example.ai_camera.filter.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** B uses standard as the base preset for each externally authored look. */
internal data class CameraBLook(val presetId: String, val lookId: String, val paletteX: Double,
                               val paletteY: Double, val intensity: Double) {
    companion object {
        fun fromRecommendation(row: JSONObject): CameraBLook? {
            if (row.optString("role") != "filter") return null
            val config = row.optJSONObject("config") ?: return null
            val preset = config.optString("presetId")
            val id = config.optString("lookId", preset)
            if (id.isBlank() || id == "standard" || id != row.optString("lookId")) return null
            val look = CameraBLook(preset, id, config.optDouble("paletteX"), config.optDouble("paletteY"),
                config.optDouble("intensity"))
            return look.takeIf { it.paletteX in 0.0..1.0 && it.paletteY in 0.0..1.0 && it.intensity in 0.0..1.0 }
        }
    }
}

/** Reads the SDK's red-fast RGB8 texture directly. Only built-in recipes and the .cube need a generated table. */
internal class CameraBFilters(private val assets: AssetManager) {
    private val catalog by lazy {
        JSONObject(assets.open("camera-b-native/catalog.json").bufferedReader().use { it.readText() })
    }
    private var previous: CameraBLook? = null
    private var sampler: CameraBColorGrade? = null

    fun name(look: CameraBLook): String? = catalog.optJSONObject(look.lookId)?.optString("name")

    fun renderOwned(input: Bitmap, look: CameraBLook): Bitmap {
        if (look.intensity == 0.0) return input
        if (previous != look) {
            val entry = catalog.getJSONObject(look.lookId)
            val bytes = assets.open(entry.getString("path")).use { it.readBytes() }
            sampler = CameraBColorGrade(look, entry.getInt("size"), bytes, entry.getBoolean("internal"))
            previous = look
        }
        val transform = checkNotNull(sampler)
        val output = if (input.isMutable && input.config == Bitmap.Config.ARGB_8888) input
            else checkNotNull(input.copy(Bitmap.Config.ARGB_8888, true))
        try {
            val width = output.width
            val rows = minOf(output.height, 16)
            val buffer = IntArray(width * rows)
            for (y in 0 until output.height step rows) {
                val height = minOf(rows, output.height - y)
                output.getPixels(buffer, 0, width, 0, y, width, height)
                for (i in 0 until width * height) buffer[i] = transform.apply(buffer[i])
                output.setPixels(buffer, 0, width, 0, y, width, height)
            }
            return output
        } catch (error: Throwable) {
            if (output !== input) output.recycle()
            throw error
        }
    }
}

/** Same trilinear interpolation, manual grade, output protection and final blend as SDK gradeBytes. */
internal class CameraBColorGrade(private val look: CameraBLook, size: Int, grid: ByteArray, private val protect: Boolean) {
    init { require(size in 2..65 && grid.size == size * size * size * 3) }
    private val table = IntArray(grid.size) { grid[it].toInt() and 255 }
    private val row = size * 3
    private val plane = row * size
    private val bases = IntArray(256) { minOf(size - 2, it * (size - 1) / 255) }
    private val fractions = DoubleArray(256) { it * (size - 1) / 255.0 - bases[it] }
    private val saturation = look.paletteX * 2
    private val tone = 2.0.pow((.5 - look.paletteY) * 1.8) - 1
    private val manual = saturation != 1.0 || tone != 0.0

    fun apply(pixel: Int): Int {
        val r = (pixel ushr 16) and 255; val g = (pixel ushr 8) and 255; val b = pixel and 255
        val base = 3 * bases[r] + row * bases[g] + plane * bases[b]
        val fx = fractions[r]; val fy = fractions[g]; val fz = fractions[b]
        var red = interpolate(base, fx, fy, fz)
        var green = interpolate(base + 1, fx, fy, fz)
        var blue = interpolate(base + 2, fx, fy, fz)
        if (manual) {
            val y = red * .2126 + green * .7152 + blue * .0722
            val target = y * (1 + tone) / (1 + y * tone)
            val low = minOf(red, green, blue); val high = maxOf(red, green, blue)
            var scale = if (saturation <= 1) saturation else 1 + (saturation - 1) * (1 - .40 * (high - low))
            val knee = .07 * minOf(1.0, abs(scale - 1) + abs(tone))
            val demand = maxOf((high - y) * scale / maxOf(1e-8, 1 - target),
                (y - low) * scale / maxOf(1e-8, target))
            if (demand > 1 - knee) {
                val excess = demand - (1 - knee)
                scale *= (1 - knee + knee * excess / (knee + excess)) / demand
            }
            red = target + (red - y) * scale
            green = target + (green - y) * scale
            blue = target + (blue - y) * scale
        }
        return (pixel and -0x1000000) or (blend(r, red) shl 16) or (blend(g, green) shl 8) or blend(b, blue)
    }

    private fun interpolate(i: Int, fx: Double, fy: Double, fz: Double): Double {
        val ix = 1 - fx; val iy = 1 - fy
        val low = (table[i] * ix + table[i+3] * fx) * iy + (table[i+row] * ix + table[i+row+3] * fx) * fy
        val high = (table[i+plane] * ix + table[i+plane+3] * fx) * iy +
            (table[i+plane+row] * ix + table[i+plane+row+3] * fx) * fy
        return (low + (high - low) * fz) / 255
    }

    private fun blend(original: Int, value: Double): Int {
        val source = original / 255.0
        var edited = value
        if (protect) {
            val upper = edited > source
            val before = if (upper) 1 - source else source
            val after = if (upper) 1 - edited else edited
            val floor = minOf(before, 5.0 / 255); val width = 6.0 / 255
            val penetration = floor + width - after
            if (penetration > 0) {
                val guarded = minOf(before, floor + width * width / (width + penetration))
                edited = if (upper) 1 - guarded else guarded
            }
        }
        return (255 * (source + (edited - source) * look.intensity)).roundToInt().coerceIn(0, 255)
    }
}
