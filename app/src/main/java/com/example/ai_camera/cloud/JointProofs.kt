package com.example.ai_camera.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.filter.*
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.guidance.NormalizedBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/** Pixel comparisons are always relative to the original of the same crop. */
internal object JointProofs {
    private data class Proof(val crop: String, val recipe: FilterRecipe, val jpeg: ByteArray,
                             val risk: Float, val change: Float, val preference: Int)

    fun render(source: Bitmap, plan: JSONObject, renderer: CloudFilterTrials, look: PhotoLook,
               subject: NormalizedBox, person: Boolean): JSONArray {
        require(plan.getString("renderer_version") == LookCatalog.RENDERER_VERSION &&
            plan.getInt("recipe_version") == LookCatalog.RECIPE_VERSION)
        val rows = plan.getJSONArray("candidates")
        require(rows.length() in 1..3)
        val crops = (0 until rows.length()).associate { index ->
            val row = rows.getJSONObject(index)
            val rect = row.getJSONArray("crop_rect")
            require(rect.length() == 4)
            val box = NormalizedBox(rect.getDouble(0).toFloat(), rect.getDouble(1).toFloat(),
                rect.getDouble(2).toFloat(), rect.getDouble(3).toFloat())
            require(listOf(box.left, box.top, box.right, box.bottom).all { it in 0f..1f } &&
                box.width > 0 && abs(box.width - box.height) < .001f &&
                box.left <= subject.left + .0001f && box.right >= subject.right - .0001f &&
                box.top <= subject.top + .0001f && box.bottom >= subject.bottom - .0001f)
            row.getString("candidate_id") to box
        }
        require(crops.size == rows.length() && crops["c0"] == NormalizedBox(0f, 0f, 1f, 1f))
        val recipes = listOf(CloudFilterTrials.originalRecipe()) + CloudCameraApi.proposals(plan).take(3).map {
            LookCatalog.recipe(it.filterId).also { recipe -> require(abs(recipe.intensity - it.strength) < .00001f) }
        }
        val started = SystemClock.elapsedRealtime()
        val scale = minOf(1f, 640f / maxOf(source.width, source.height))
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        val proofs = mutableListOf<Proof>()
        for ((id, box) in crops) {
            val base = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            var original = IntArray(0)
            val protected = RectF((subject.left-box.left)/box.width, (subject.top-box.top)/box.height,
                (subject.right-box.left)/box.width, (subject.bottom-box.top)/box.height)
            try {
                val rect = Rect((box.left * source.width).toInt(), (box.top * source.height).toInt(),
                    kotlin.math.ceil(box.right * source.width).toInt(), kotlin.math.ceil(box.bottom * source.height).toInt())
                Canvas(base).drawBitmap(source, rect, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                for ((index, recipe) in recipes.withIndex()) {
                    val rendered = renderer.renderCandidate(base, recipe)
                    try {
                        val styled = look.apply(rendered)
                        try {
                            val pixels = IntArray(32 * 32) { i -> styled.getPixel((2*(i%32)+1)*width/64, (2*(i/32)+1)*height/64) }
                            if (index == 0) original = pixels
                            val (risk, change) = compare(original, pixels, recipe.presetId, protected, person)
                            if (index > 0 && (risk >= 1f || change < 1f)) continue
                            val bytes = ByteArrayOutputStream().use {
                                check(styled.compress(Bitmap.CompressFormat.JPEG, 90, it))
                                it.toByteArray()
                            }
                            proofs.add(Proof(id, recipe, bytes, risk, change, index))
                        } finally { if (styled !== rendered) styled.recycle() }
                    } finally { if (rendered !== base) rendered.recycle() }
                }
            } finally { base.recycle() }
        }
        val ranked = proofs.sortedWith(compareBy<Proof> { (it.risk * 3).toInt() }
            .thenBy { if (it.preference == 0) Int.MAX_VALUE else it.preference }.thenByDescending { it.change })
        val selected = linkedSetOf(proofs.single { it.crop == "c0" && it.preference == 0 })
        for (id in crops.keys - "c0") selected.add(ranked.first { it.crop == id })
        for (proof in ranked) {
            if (selected.map { it.recipe.presetId }.distinct().size >= 3) break
            if (selected.none { it.recipe.presetId == proof.recipe.presetId }) selected.add(proof)
        }
        ranked.firstOrNull { it.crop == "c0" && it.preference > 0 }?.let(selected::add)
        for (proof in ranked.sortedByDescending { it.change }) {
            if (selected.size >= 6) break
            selected.add(proof)
        }
        Log.i("CloudCamera", "joint rendered=${crops.size * recipes.size} eligible=${proofs.size} sent=${selected.size} renderMs=${SystemClock.elapsedRealtime()-started}")
        return JSONArray().also { array ->
            selected.forEach { proof -> array.put(JSONObject().put("crop_id", proof.crop)
                .put("filter_id", proof.recipe.presetId.name).put("strength", proof.recipe.intensity.toDouble())
                .put("image_sha256", CloudFilterTrials.sha256(proof.jpeg))
                .put("image_jpeg", Base64.encodeToString(proof.jpeg, Base64.NO_WRAP))) }
        }
    }

    private fun compare(base: IntArray, applied: IntArray, id: FilterPresetId, subject: RectF, person: Boolean): Pair<Float, Float> {
        var clip = 0
        var saturated = 0
        var neutralCount = 0
        var neutralCast = 0f
        var skinCount = 0
        var skinCast = 0f
        var difference = 0f
        for (i in base.indices) {
            val r = base[i] shr 16 and 255; val g = base[i] shr 8 and 255; val b = base[i] and 255
            val rr = applied[i] shr 16 and 255; val gg = applied[i] shr 8 and 255; val bb = applied[i] and 255
            val before = (54*r + 183*g + 19*b)/256
            val after = (54*rr + 183*gg + 19*bb)/256
            if ((after >= 250 && before < 250) || (after <= 5 && before > 5)) clip++
            val chroma = maxOf(r,g,b) - minOf(r,g,b)
            if (chroma < 235 && maxOf(rr,gg,bb)-minOf(rr,gg,bb) >= 235) saturated++
            val dr = rr-r; val dg = gg-g; val db = bb-b
            val cast = (maxOf(dr,dg,db)-minOf(dr,dg,db))/255f
            if (before in 40..246 && chroma <= 36) { neutralCount++; neutralCast += cast }
            if (person && subject.contains((i%32+.5f)/32, (i/32+.5f)/32) &&
                r > 80 && r > g && g > b && r-b > 15) { skinCount++; skinCast += cast }
            difference += (abs(dr)+abs(dg)+abs(db))/3f
        }
        var risk = maxOf(clip / (.08f * base.size), saturated / (.12f * base.size))
        if (id != FilterPresetId.MONO) {
            if (neutralCount >= base.size*.04f) risk = maxOf(risk, neutralCast / neutralCount / .085f)
            if (skinCount >= 12) risk = maxOf(risk, skinCast / skinCount / .10f)
        }
        return risk to difference/base.size
    }
}
