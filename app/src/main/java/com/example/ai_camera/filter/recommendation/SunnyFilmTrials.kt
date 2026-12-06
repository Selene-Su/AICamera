package com.example.ai_camera.filter.recommendation

import android.graphics.Bitmap
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Compare film stocks on exactly the same camera pixels, including the finishing style. */
internal object SunnyFilmTrials {
    private fun red(c: Int) = c ushr 16 and 255
    private fun green(c: Int) = c ushr 8 and 255
    private fun blue(c: Int) = c and 255
    private fun luma(c: Int) = (54 * red(c) + 183 * green(c) + 19 * blue(c)) / 256
    private fun sky(r: Int, g: Int, b: Int) = b >= 98 && b - r >= 12 && b + 5 >= g && g > r
    private fun leaves(r: Int, g: Int, b: Int) = g > 40 && g - b > 12 && g > r * .78 && r < g * 1.45

    /** Frame-wide evidence, independent of phone orientation. A bright wall alone is insufficient. */
    fun isDaylightScene(frame: Bitmap): Boolean {
        var skyCount = 0
        var plantCount = 0
        var greenCount = 0
        var lit = 0
        var neutral = 0
        var sum = 0
        val side = 32
        for (y in 0 until side) for (x in 0 until side) {
            val c = frame.getPixel((2*x+1)*frame.width/(2*side), (2*y+1)*frame.height/(2*side))
            val r = red(c); val g = green(c); val b = blue(c)
            val lum = luma(c)
            sum += lum
            if (sky(r,g,b)) skyCount++
            if (leaves(r,g,b)) plantCount++
            if (g - r > 5 && g - b > 22) greenCount++
            if (lum > 165) lit++
            if (lum in 85..230 && maxOf(r,g,b) - minOf(r,g,b) < 26) neutral++
        }
        return sum > side*side*78 && lit >= 65 &&
            (skyCount >= 45 && (plantCount >= 22 || neutral >= 90) || plantCount >= 210 && greenCount >= 65 && lit >= 160)
    }

    fun rank(frame: Bitmap, style: PhotoLook, renderer: CpuLutCaptureRenderer, now: Long, portrait: Boolean = false): List<FilterRecommendation> {
        if (!isDaylightScene(frame)) return emptyList()
        val sample = Bitmap.createScaledBitmap(frame, 56, 56, true)
        fun pixels(bitmap: Bitmap): IntArray {
            val output = style.apply(bitmap)
            return try { IntArray(56 * 56).also { output.getPixels(it, 0, 56, 0, 0, 56, 56) } }
            finally { if (output !== bitmap) output.recycle() }
        }
        try {
            val source = pixels(sample)
            return LookCatalog.sunnyFilms.map { film ->
                listOf(-.10f, 0f, .10f).map { offset ->
                    val strength = ((film.defaultStrength + offset) * 100).roundToInt() / 100f
                    val image = renderer.render(sample, LookCatalog.recipe(film.presetId, strength))
                    val score = try { score(source, pixels(image), portrait) } finally { image.recycle() }
                    val preference = if (portrait && film.presetId == FilterPresetId.PRO_400H) .025f
                        else if (portrait && film.presetId == FilterPresetId.VELVIA_50) -.065f else 0f
                    FilterRecommendation(film.presetId, (score + preference - .025f * abs(offset)).coerceIn(0f, 1f),
                        .8f, "SUNNY_FILM", "已比较晴天胶片试片的高光、色彩和明暗层次", now, strength)
                }.maxBy { it.score }
            }.sortedByDescending { it.score }
        } finally { if (sample !== frame) sample.recycle() }
    }

    private fun score(source: IntArray, trial: IntArray, portrait: Boolean): Float {
        var cast = 0.0
        var clip = 0
        var change = 0.0
        var texture = 0.0
        for (i in source.indices) {
            val a = source[i]; val b = trial[i]
            val r = red(a); val g = green(a); val bl = blue(a)
            val dr = red(b)-r; val dg = green(b)-g; val db = blue(b)-bl
            change += (abs(dr)+abs(dg)+abs(db))/3.0
            val lum = luma(a)
            val weight = when {
                portrait && r > g && g > bl && r-bl in 18..140 -> 1.5
                sky(r,g,bl) || leaves(r,g,bl) -> .65
                maxOf(r,g,bl)-minOf(r,g,bl) < 24 -> .95
                else -> .30
            }
            cast += weight * (abs(dr-dg) + abs(dg-db)) / 2
            if ((lum in 10..246 && luma(b) !in 4..251) ||
                (r in 10..245 && red(b) !in 2..253) || (g in 10..245 && green(b) !in 2..253) ||
                (bl in 10..245 && blue(b) !in 2..253)) clip++
            if (i % 56 != 0) {
                val before = lum - luma(source[i-1])
                val after = luma(b) - luma(trial[i-1])
                if (abs(before) >= 4) texture += (abs(before) - after * before.compareTo(0)).coerceAtLeast(0) *
                    (if (lum > 180) 2.0 else 1.0)
            }
        }
        val n = source.size.toDouble()
        // A visible but moderate departure from the original. Penalize blown channels,
        // colour casts and loss of local detail, particularly in bright clouds and façades.
        return (.90 - abs(change / n - 13.0) / 105 - cast/n/125 - 2.7*clip/n - texture/n/32).toFloat()
    }
}
