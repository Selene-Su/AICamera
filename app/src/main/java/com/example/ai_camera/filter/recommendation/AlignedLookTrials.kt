package com.example.ai_camera.filter.recommendation

import android.graphics.Bitmap
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.canonicalRecipe
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.render.ColorMatrixPreviewRenderer
import org.json.JSONObject
import kotlin.math.abs

/** Recheck the ranked recipes on one small post-alignment frame, including the camera colour style. */
internal object AlignedLookTrials {
    fun fromComposition(group: JSONObject): List<FilterRecommendation> {
        if (group.has("lookError")) return emptyList()
        val rows = group.optJSONArray("looks") ?: return emptyList()
        val best = group.optString("recommendedLookId")
        val offers = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val json = row.optJSONObject("recipe") ?: return@mapNotNull null
            if (json.optString("look_id") != row.optString("lookId")) return@mapNotNull null
            val recipe = json.canonicalRecipe() ?: return@mapNotNull null
            val score = row.optDouble("lookScore").takeIf { it in 1.0..10.0 }?.div(10)?.toFloat() ?: 0f
            FilterRecommendation(recipe.presetId, score, if (row.optString("lookId") == best) 1f else .5f,
                "DEVICE_TRIAL", "已在当前取景比较实际试片", 0L, recipe.intensity)
        }
        val winner = offers.firstOrNull { LookCatalog.definition(it.presetId).lookId == best } ?: return emptyList()
        return listOf(winner) + offers.filter { it !== winner }
    }

    fun compare(frame: Bitmap, style: PhotoLook, ranked: List<FilterRecommendation>, at: Long): List<FilterRecommendation> {
        if (ranked.isEmpty()) return emptyList()
        // Scaling once makes every trial comparable and keeps the per-second ingress work bounded.
        val sample = Bitmap.createScaledBitmap(frame, 40, 40, true)
        fun pixels(id: FilterPresetId, strength: Float): IntArray {
            val film = ColorMatrixPreviewRenderer.renderOffscreen(sample, LookCatalog.recipe(id, strength))
            try {
                val output = style.apply(film)
                try { return IntArray(1600).also { output.getPixels(it, 0, 40, 0, 0, 40, 40) } }
                finally { if (output !== film) output.recycle() }
            } finally { if (film !== sample) film.recycle() }
        }
        try {
            val original = ranked.firstOrNull { it.presetId == FilterPresetId.NATURAL }
                ?: FilterRecommendation(FilterPresetId.NATURAL, 1f, 1f, "NATURAL_BASELINE", createdAtMs = at)
            val source = pixels(FilterPresetId.NATURAL, 0f)
            val trials = mutableListOf<Pair<FilterRecommendation, IntArray>>()
            for (offer in ranked.filter { it.presetId != FilterPresetId.NATURAL }.distinctBy { it.presetId }.take(3)) {
                val strength = offer.strength ?: LookCatalog.definition(offer.presetId).defaultStrength
                val rendered = pixels(offer.presetId, strength)
                if (difference(source, rendered) < MIN_COLOUR_DIFFERENCE || addsClipping(source, rendered)) continue
                trials += offer.copy(strength = strength, createdAtMs = at) to rendered
            }
            val baseline = original.copy(createdAtMs = at, strength = 0f)
            // If the selected trial fails verification, keep the original and offer the qualified alternatives by hand.
            val winning = trials.firstOrNull { it.first.presetId == ranked.first().presetId }
            val firstFilm = winning ?: trials.firstOrNull()
            if (firstFilm == null) return listOf(baseline)
            val other = trials.filter { it !== firstFilm }
                .map { it to difference(firstFilm.second, it.second) }
                .filter { it.second >= MIN_ALTERNATIVE_DIFFERENCE }
                .maxByOrNull { it.second.coerceAtMost(18f) }?.first
            return listOfNotNull(winning?.first ?: baseline, if (winning == null) firstFilm.first else baseline, other?.first)
        } finally { if (sample !== frame) sample.recycle() }
    }

    private fun difference(a: IntArray, b: IntArray): Float {
        var total = 0
        for (i in a.indices) for (shift in 0..16 step 8)
            total += abs((a[i] ushr shift and 255) - (b[i] ushr shift and 255))
        return total / (3f * a.size)
    }

    private fun addsClipping(a: IntArray, b: IntArray): Boolean {
        var crushed = 0
        for (i in a.indices) for (shift in 0..16 step 8) {
            val before = a[i] ushr shift and 255
            val after = b[i] ushr shift and 255
            if (before in 8..247 && (after <= 1 || after >= 254)) crushed++
        }
        return crushed > .035f * 3 * a.size
    }

    private const val MIN_COLOUR_DIFFERENCE = 2f
    private const val MIN_ALTERNATIVE_DIFFERENCE = 4f
}
