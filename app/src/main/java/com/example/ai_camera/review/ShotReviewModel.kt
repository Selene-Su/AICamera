package com.example.ai_camera.review

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.ai_camera.camera.ShotRecords
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import com.example.ai_camera.ShotReviewActivity
import com.example.ai_camera.camera.nativeRecipe
import com.example.ai_camera.camera.canonicalRecipe
import com.example.ai_camera.camera.toShotRecipe
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.recommendation.SunnyFilmTrials
import com.example.ai_camera.filter.render.CameraBLook
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import com.example.ai_camera.ui.titleResource
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/** The serial worker owns pixel processing and copy publication across activity recreation. */
class ShotReviewModel(app: Application) : AndroidViewModel(app) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val renderer = CpuLutCaptureRenderer(LutRepository(app.assets))
    private val store = PhotoStore(app, renderer)
    private lateinit var original: Uri
    private lateinit var captured: Uri
    private lateinit var look: PhotoLook
    private lateinit var format: PhotoFormat
    private var watermark = false
    private var dead = false
    @Volatile private var revision = 0
    internal data class Palette(val x: Float = .5f, val y: Float = .5f, val strength: Float = 1f) {
        val recipe get() = LookCatalog.recipe(FilterPresetId.NATURAL, strength, x, y)
        val active get() = !recipe.isNoOp
        fun save() = floatArrayOf(x, y, strength)
    }
    internal var palette = Palette()
        private set
    private var paletteAtEntry: Palette? = null
    val editingPalette get() = paletteAtEntry != null
    private val previewLoad = Runnable { loadPreview(revision) }
    private var paletteBase: Bitmap? = null // accessed only by the serial worker
    private var paletteBaseKey: Triple<String, Uri?, Boolean>? = null
    var changed: (() -> Unit)? = null
    private val sdkLooks = mutableMapOf<String, CameraBLook>()
    private val liveRecipes = linkedMapOf<String, FilterRecipe>()
    var catalogOnly = false
        private set
    var reason = ""
        private set
    private val originalKey = FilterPresetId.NATURAL.name
    private val styledCaptureKey = "captured_photo"
    private var capturedTitle = "拍摄成片"
    var captureKey = originalKey
        private set
    private lateinit var versionIndex: ReviewVersions
    private var versions = emptyList<ReviewVersions.Version>()
    private val savedVersions = mutableMapOf<String, ReviewVersions.Version>()
    val selectedUri: Uri? get() = if (palette.active) versions.firstOrNull { it.recipeKey == paletteKey() }?.uri else storedUri(selected)
    val selectedIsStored: Boolean get() = selectedUri != null
    private var submitUri: Uri? = null
    private var pendingAlbum: Intent? = null
    var selected = FilterPresetId.NATURAL.name
        private set
    var candidates = emptyList<String>()
        private set
    var image: Bitmap? = null
        private set
    var ready = false
        private set
    var saving = false
        private set
    var message = ""
        private set
    val thumbnails = mutableMapOf<String, Bitmap>()
    var lastCopy: Uri? = null
        private set

    fun open(intent: Intent, restored: Bundle?) {
        if (::original.isInitialized) return
        original = checkNotNull(intent.data)
        versionIndex = ReviewVersions(getApplication(), original)
        captured = Uri.parse(intent.getStringExtra("captured") ?: original.toString())
        val record = intent.getStringExtra("stored_record")?.let(::JSONObject)
        catalogOnly = record != null
        if (record?.has("review_palette") == true) capturedTitle = "手动调色副本"
        look = PhotoLook(record?.getBoolean("classic") ?: intent.getBooleanExtra("classic", false),
            record?.getInt("beauty") ?: intent.getIntExtra("beauty", 0))
        watermark = record?.getBoolean("watermark") ?: intent.getBooleanExtra("watermark", false)
        format = PhotoFormat.valueOf(record?.getString("format") ?: intent.getStringExtra("format") ?: "JPEG")
        val frozen = record?.getJSONObject("recipe") ?: intent.getStringExtra("capture_recipe")?.let(::JSONObject)
        val cloudRanks = intent.getStringArrayListExtra("cloud_ranks").orEmpty()
        val fromCloud = cloudRanks.isNotEmpty()
        val ranked = intent.getStringExtra("rank_recipes")?.let(::JSONArray)
        if (catalogOnly) {
            LookCatalog.allLooks.forEach { addRecipe(LookCatalog.recipe(it.presetId)) }
        } else if (ranked != null) {
            for (index in 0 until ranked.length()) ranked.optJSONObject(index)?.nativeRecipe()?.let(::addRecipe)
        } else {
            val ranks = if (fromCloud) cloudRanks else intent.getStringArrayListExtra("ranks").orEmpty()
            val strengths = intent.getFloatArrayExtra(if (fromCloud) "cloud_strengths" else "rank_strengths")
            val useMatrices = intent.getBooleanArrayExtra("rank_color_matrices")
            for ((index, name) in ranks.withIndex()) {
                val id = FilterPresetId.entries.firstOrNull { it.name == name }
                    ?: if (fromCloud) continue else FilterPresetId.fromLegacy(name)
                val strength = strengths?.getOrNull(index) ?: if (fromCloud) continue else 1f
                if (strength in 0f..1f) liveRecipes[id.name] = FilterCatalog.recipe(id, strength).copy(
                    useColorMatrix = fromCloud || useMatrices?.getOrNull(index) == true)
            }
        }
        val offeredFilms = if (catalogOnly) emptyMap() else liveRecipes.filterValues { it.presetId.isFilmStock }
        val b = intent.getStringExtra(ShotReviewActivity.B_COMPOSITION)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val looks = b?.optJSONArray("looks")
        if (looks != null) for (i in 0 until minOf(3, looks.length())) {
            val row = looks.optJSONObject(i) ?: continue
            if (row.has("recipe")) {
                val json = row.optJSONObject("recipe") ?: continue
                if (json.optString("look_id") == row.optString("lookId")) json.canonicalRecipe()?.let(::addRecipe)
            } else {
                val recipe = CameraBLook.fromRecommendation(row) ?: continue
                if (store.cameraB.name(recipe) != null) sdkLooks[recipe.lookId] = recipe
            }
        }
        val capturePreset = FilterPresetId.fromLegacy(intent.getStringExtra("capture_filter").orEmpty()).name
        val offered = liveRecipes[capturePreset]
        val capturedRecipe = frozen?.nativeRecipe()
        captureKey = when {
            captured == original -> originalKey
            record?.has("review_palette") == true -> styledCaptureKey
            capturedRecipe != null && !capturedRecipe.isNoOp -> addRecipe(capturedRecipe)
            frozen != null || capturePreset == originalKey -> styledCaptureKey
            offered != null && intent.hasExtra("capture_strength") &&
                (intent.getFloatExtra("capture_strength", -1f) != offered.intensity ||
                    intent.getBooleanExtra("capture_color_matrix", false) != offered.useColorMatrix) -> styledCaptureKey
            else -> capturePreset
        }
        val recommended = if (fromCloud) liveRecipes.keys.firstOrNull() else b?.optString("recommendedLookId")?.takeIf { it in sdkLooks }
        if (!catalogOnly && sdkLooks.isEmpty() && liveRecipes.keys.none { it != originalKey }) {
            catalogOnly = true
            LookCatalog.allLooks.forEach { addRecipe(LookCatalog.recipe(it.presetId)) }
        }
        if (captured != original) {
            versionIndex.remember(ReviewVersions.Version(captured, title(captureKey), versionKey(captureKey)))
        }
        versions = versionIndex.read()
        updateCandidates(listOf(originalKey) + liveRecipes.keys + captureKey + sdkLooks.keys)
        selected = restoredSelection(restored)
            ?: recommended?.takeIf { frozen == null && !intent.hasExtra("capture_strength") &&
                capturePreset == originalKey && !intent.getBooleanExtra("capture_filter_locked", false) } ?: captureKey
        fun readPalette(key: String) = restored?.getFloatArray(key)?.takeIf { it.size == 3 }?.let { Palette(it[0], it[1], it[2]) }
        palette = readPalette("review_palette") ?: Palette()
        paletteAtEntry = readPalette("palette_at_entry")
        lastCopy = (restored?.getString("last_copy") ?: intent.getStringExtra("last_copy"))?.let(Uri::parse)
        submitUri = restored?.getString("submit_uri")?.let(Uri::parse)
        reason = intent.getStringExtra("reason")?.takeIf { it.isNotBlank() }
            ?: b?.optString("reason").orEmpty()
        requestPreview()
        val needsTrials = offeredFilms.size < LookCatalog.sunnyFilms.size
        if (needsTrials) worker.execute {
            val offers = runCatching {
                val sample = loadShotThumbnail(getApplication(), original, 192, srgb = true) ?: return@runCatching emptyList()
                try { SunnyFilmTrials.rank(sample, look, renderer, 0L, intent.getBooleanExtra("portrait_subject", false)) }
                finally { sample.recycle() }
            }.getOrDefault(emptyList())
            main.post {
                if (!dead) {
                    if (offers.isNotEmpty()) {
                        val existing = offeredFilms.values.map { it.presetId }.toSet()
                        val choices = offeredFilms.keys + offers.filter { it.presetId !in existing }.map {
                            addRecipe(LookCatalog.recipe(it.presetId, checkNotNull(it.strength)))
                        }
                        updateCandidates(listOf(originalKey) + choices + captureKey + selected)
                        catalogOnly = false
                        if (offeredFilms.isEmpty() || reason.isBlank()) reason = "晴天试片首选「${title(choices.first())}」"
                        if (revision == 1) restoredSelection(restored)?.takeIf { it != selected }?.let(::select)
                        changed?.invoke()
                    }
                    loadThumbnails()
                }
            }
        } else loadThumbnails()
    }

    private fun loadThumbnails() {
        val pending = candidates.associateWith(::storedUri)
        worker.execute {
            pending.filterKeys { it != FilterPresetId.NATURAL.name }.forEach { (id, file) ->
                val thumb = runCatching { variant(id, 144, file) }.getOrNull() ?: return@forEach
                main.post { if (!dead) { thumbnails[id] = thumb; changed?.invoke() } else thumb.recycle() }
            }
        }
    }
    fun storeState(out: Bundle) {
        out.putString("selected", selected)
        out.putString("selected_uri", storedUri(selected)?.toString())
        out.putFloatArray("review_palette", palette.save())
        paletteAtEntry?.let { out.putFloatArray("palette_at_entry", it.save()) }
        out.putString("last_copy", lastCopy?.toString())
        out.putString("submit_uri", submitUri?.toString())
    }

    private fun restoredSelection(state: Bundle?): String? {
        val uri = state?.getString("selected_uri")?.let(Uri::parse)
        return uri?.let { candidates.firstOrNull { id -> storedUri(id) == uri } }
            ?: state?.getString("selected")?.takeIf { it in candidates }
    }

    private fun versionKey(id: String): String {
        if (id == styledCaptureKey) return captured.toString()
        val style = sdkLooks[id]?.let {
            JSONArray().put(it.presetId).put(it.lookId).put(it.paletteX).put(it.paletteY).put(it.intensity)
        } ?: recipe(id).toShotRecipe()
        return JSONArray().put(style).put(look.classic).put(look.beauty).put(watermark).put(format.name).toString()
    }

    private fun updateCandidates(offers: List<String>) {
        val selectedFile = storedUri(selected)
        val available = offers.distinct().filterNot { it.startsWith("saved:") }
        val byRecipe = available.filter { it != captureKey && it != originalKey }.associateBy(::versionKey)
        savedVersions.clear()
        for (v in versions) {
            if (v.uri == captured) continue
            val matching = byRecipe[v.recipeKey]?.takeUnless { it in savedVersions }
            savedVersions[matching ?: "saved:${v.uri}"] = v
        }
        candidates = (available + savedVersions.keys).distinct()
        if (selectedFile != null) candidates.firstOrNull { storedUri(it) == selectedFile }?.let { selected = it }
    }

    private fun storedUri(id: String): Uri? = when (id) {
        originalKey -> original
        captureKey -> captured
        else -> savedVersions[id]?.uri
    }
    private fun addRecipe(recipe: FilterRecipe): String {
        if (recipe.presetId == FilterPresetId.NATURAL && !recipe.hasPaletteAdjustment) return originalKey
        val id = if (recipe.version == LookCatalog.RECIPE_VERSION) LookCatalog.definition(recipe.presetId).lookId
            else recipe.presetId.name
        val existing = liveRecipes[id]
        val key = when {
            recipe.hasPaletteAdjustment -> "$id/${recipe.intensity}/${recipe.paletteX}/${recipe.paletteY}"
            existing == null || existing == recipe -> id
            else -> "$id/${recipe.intensity}"
        }
        liveRecipes[key] = recipe
        return key
    }

    fun title(id: String): String {
        savedVersions[id]?.let { return it.title }
        if (id == originalKey) return "原图"
        if (id == styledCaptureKey) return capturedTitle
        sdkLooks[id]?.let { return store.cameraB.name(it) ?: id }
        liveRecipes[id]?.takeIf { it.hasPaletteAdjustment }?.let { recipe ->
            return getApplication<Application>().getString(recipe.presetId.titleResource()) + " · 手动调色"
        }
        liveRecipes[id]?.takeIf { it.version == LookCatalog.RECIPE_VERSION }?.let { recipe ->
            val name = LookCatalog.definition(recipe.presetId).displayName
            return if (liveRecipes.values.count { it.presetId == recipe.presetId } > 1)
                "$name ${kotlin.math.round(recipe.intensity * 100).toInt()}%" else name
        }
        val preset = liveRecipes[id]?.presetId ?: FilterPresetId.valueOf(id)
        return getApplication<Application>().getString(preset.titleResource())
    }

    fun beginPalette() {
        if (saving || !ready || editingPalette) return
        paletteAtEntry = palette
        message = ""
        changed?.invoke()
    }

    fun adjustPalette(x: Float, y: Float, strength: Float) {
        if (!editingPalette || saving || !x.isFinite() || !y.isFinite() || !strength.isFinite()) return
        val next = Palette(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), strength.coerceIn(0f, 1f))
        if (palette == next) return
        palette = next
        requestPreview(keepImage = true)
    }

    fun resetPalette() {
        val entry = paletteAtEntry ?: return
        adjustPalette(entry.x, entry.y, entry.strength)
    }

    fun closePalette(cancel: Boolean) {
        if (saving || !editingPalette) return
        val initial = checkNotNull(paletteAtEntry)
        paletteAtEntry = null
        if (cancel && palette != initial) {
            palette = initial
            requestPreview(keepImage = true)
        } else changed?.invoke()
    }

    private fun paletteKey(): String = JSONArray().put("review-palette-v1")
        .put(storedUri(selected)?.toString() ?: versionKey(selected)).put(palette.recipe.toShotRecipe()).toString()

    fun select(id: String) {
        if (id !in candidates || saving) return
        val savedRecipe = savedVersions[id]?.takeIf { id in liveRecipes || id in sdkLooks }
        if (id == selected && ready && !palette.active && savedRecipe == null) return
        palette = Palette()
        paletteAtEntry = null
        selected = id
        requestPreview(checkCopy = savedRecipe?.uri)
    }
    private fun recipe(id: String) = liveRecipes[id] ?: FilterCatalog.recipe(FilterPresetId.fromLegacy(id))

    private fun variant(id: String, max: Int, file: Uri?, srgb: Boolean = false): Bitmap {
        val context = getApplication<Application>()
        if (file != null) return checkNotNull(loadShotThumbnail(context, file, max, srgb))
        val neutral = checkNotNull(loadShotThumbnail(context, original, max, srgb = true))
        return store.renderReview(neutral, recipe(id), look, watermark, sdkLooks[id])
    }
    private fun requestPreview(keepImage: Boolean = false, checkCopy: Uri? = null) {
        revision++
        main.removeCallbacks(previewLoad)
        ready = false
        if (!keepImage) image = null
        message = if (keepImage) "" else "正在载入成片"
        changed?.invoke()
        if (keepImage) main.postDelayed(previewLoad, 36L) else loadPreview(revision, checkCopy)
    }

    private fun loadPreview(token: Int, checkCopy: Uri? = null) {
        val id = selected
        val file = storedUri(id)
        val adjustment = palette.takeIf { it.active }?.recipe
        val reusableCopy = if (adjustment != null) selectedUri else checkCopy
        worker.execute {
            if (token != revision) return@execute
            if (reusableCopy != null && versionIndex.forgetIfMissing(reusableCopy)) {
                main.post {
                    if (dead || token != revision) return@post
                    versions = versions.filterNot { it.uri == reusableCopy }
                    updateCandidates(candidates)
                    requestPreview(checkCopy = savedVersions[id]?.uri)
                }
                return@execute
            }
            val output = runCatching {
                // Full-resolution copies are rendered in sRGB. Preserve the source gamut for unedited review.
                val srgb = adjustment != null
                val key = Triple(id, file, srgb)
                if (paletteBaseKey != key || paletteBase == null) {
                    paletteBase?.recycle()
                    paletteBase = null
                    paletteBase = variant(id, 1024, file, srgb)
                    paletteBaseKey = key
                }
                val base = checkNotNull(paletteBase)
                val copy = checkNotNull(base.copy(Bitmap.Config.ARGB_8888, true))
                if (adjustment == null) copy else store.renderReview(copy, adjustment, PhotoLook(), false)
            }.getOrNull()
            main.post {
                if (dead || token != revision) { output?.recycle(); return@post }
                image = output
                ready = output != null
                message = when {
                    output != null -> ""
                    file != null -> "所选成片已不可读，请重新选择"
                    else -> "预览载入失败，点选滤镜可重试"
                }
                changed?.invoke()
            }
        }
    }

    fun save(submit: Boolean = false) {
        if (saving || !ready || !submit && selectedIsStored) return
        val id = selected
        val existing = selectedUri
        val adjustment = palette.takeIf { it.active }?.recipe
        val displayedFile = storedUri(id).takeIf { adjustment != null }
        val selectedRecipe = recipe(id)
        val selectedSdkLook = sdkLooks[id]
        val name = title(id) + if (adjustment != null) " · 手动调色" else ""
        val fingerprint = if (adjustment != null) paletteKey() else if (existing == null) versionKey(id) else ""
        saving = true
        message = if (existing == null) "正在保存滤镜副本" else "正在读取所选成片"
        changed?.invoke()
        worker.execute {
            val output = existing ?: runCatching {
                store.saveReviewCopy(original, selectedRecipe, watermark, look, format, selectedSdkLook, adjustment, displayedFile)
            }.getOrNull()
            val version = if (output != null && existing == null) {
                ReviewVersions.Version(output, name, fingerprint).also(versionIndex::remember)
            } else null
            val readable = submit && output != null && runCatching {
                getApplication<Application>().contentResolver.openInputStream(output)?.use { it.read() != -1 } == true
            }.getOrDefault(false)
            main.post {
                if (dead) return@post
                saving = false
                if (version != null) {
                    lastCopy = version.uri
                    versions = versions + version
                    updateCandidates(candidates + id)
                }
                if (output != null && adjustment != null) {
                    // The saved candidate is now the exact file that will be used for submission and reopening.
                    candidates.firstOrNull { storedUri(it) == output }?.let { selected = it }
                    palette = Palette()
                    paletteAtEntry = null
                }
                if (readable) submitUri = output
                message = when {
                    output == null -> "副本保存失败，请重新选择或重试"
                    submit && !readable -> "所选成片已不可读，请重新选择"
                    version != null -> "滤镜副本已保存"
                    else -> ""
                }
                changed?.invoke()
            }
        }
    }

    fun prepareAlbum(uri: Uri) {
        if (saving) return
        val context = getApplication<Application>()
        saving = true
        message = "正在打开所选照片"
        changed?.invoke()
        worker.execute {
            val next = runCatching {
                checkNotNull(loadShotThumbnail(context, uri, 80)).recycle()
                val records = ShotRecords(context)
                val mediaUri = if (Build.VERSION.SDK_INT >= 29 && DocumentsContract.isDocumentUri(context, uri))
                    runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull() else null
                val record = records.read(uri) ?: mediaUri?.let(records::read)
                val root = record?.optString("original_uri")?.takeIf { it.isNotBlank() }?.let(Uri::parse)
                val canReadRoot = root != null && runCatching {
                    context.contentResolver.openInputStream(root)?.use { it.read() >= 0 } == true
                }.getOrDefault(false)
                Intent(context, ShotReviewActivity::class.java).apply {
                    data = if (canReadRoot) root else uri
                    // Replacing the review activity must preserve the most recent save for the camera thumbnail.
                    putExtra("last_copy", lastCopy?.toString())
                    if (canReadRoot) {
                        putExtra("captured", (mediaUri ?: uri).toString())
                        putExtra("stored_record", record.toString())
                    }
                }
            }.getOrNull()
            main.post {
                if (!dead) {
                    saving = false
                    pendingAlbum = next
                    message = if (next == null) "所选照片无法读取，请从相册重新选择" else ""
                    changed?.invoke()
                }
            }
        }
    }

    internal fun takeAlbum(): Intent? = pendingAlbum.also { pendingAlbum = null }

    fun takeSubmission(): Uri? = submitUri.also { submitUri = null }

    fun sourceUnavailable() {
        message = "所选成片已不可读，请重新选择"
        changed?.invoke()
    }
    override fun onCleared() {
        dead = true
        changed = null
        main.removeCallbacks(previewLoad)
        revision++
        worker.execute { paletteBase?.recycle(); renderer.close() }
        worker.shutdown()
    }
}
