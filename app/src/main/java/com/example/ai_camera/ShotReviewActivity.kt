package com.example.ai_camera

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.ai_camera.camera.PhotoFormat
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.PhotoStore
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.render.CameraBLook
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import com.example.ai_camera.ui.titleResource
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Review a published photo and apply the actual recipes from the shooting session. */
class ShotReviewActivity : ComponentActivity() {
    private lateinit var model: ShotReviewModel
    private lateinit var preview: ImageView
    private lateinit var save: Button
    private lateinit var resume: Button
    private lateinit var header: Button
    private lateinit var cards: LinearLayout
    private lateinit var trayScroll: HorizontalScrollView
    private lateinit var reason: TextView
    private lateinit var status: TextView
    private var collapsed = false
    private val cardViews = mutableMapOf<String, Pair<LinearLayout, ImageView>>()
    private val cardTitles = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.data == null) { finish(); return }
        model = ViewModelProvider(this)[ShotReviewModel::class.java]
        model.open(intent, savedInstanceState)
        collapsed = savedInstanceState?.getBoolean("collapsed") ?: false
        val root = vertical().apply { setBackgroundColor(0xff151515.toInt()) }
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sys = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(sys.left + dp(16), sys.top + dp(4), sys.right + dp(16), sys.bottom + dp(12))
            insets
        }
        val heading = FrameLayout(this)
        heading.addView(label("拍照 · 成片", 17), FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        heading.addView(button("‹", "返回拍摄") { leave() }.apply { textSize = 26f },
            FrameLayout.LayoutParams(dp(44), -1, Gravity.START))
        root.addView(heading, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(label(intent.getStringExtra("meta").orEmpty(), 12).apply {
            setTextColor(0xffa6a69d.toInt())
        }, LinearLayout.LayoutParams(-1, dp(26)))
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "当前成片"
            setBackgroundColor(0xff0f0f0f.toInt())
        }
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        val tray = vertical().apply {
            setPadding(dp(8), 0, dp(8), dp(8))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                0xff2d2e35.toInt(), 0xff16171d.toInt(), 0xff1b1c22.toInt())).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x29ffffff)
            }
        }
        root.addView(tray, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        header = button("AI 滤镜推荐") { collapsed = !collapsed; refresh() }
        tray.addView(header, LinearLayout.LayoutParams(-1, dp(42)))
        reason = label(model.reason, 12).apply {
            setTextColor(0xffceced1.toInt())
            setPadding(dp(4), 0, dp(4), dp(6))
        }
        tray.addView(reason)
        cards = LinearLayout(this).apply { gravity = Gravity.CENTER }
        trayScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(cards) }
        tray.addView(trayScroll)
        for (id in model.candidates) {
            val original = id == FilterPresetId.NATURAL.name
            val card = vertical().apply {
                gravity = Gravity.CENTER
                setPadding(dp(7), dp(5), dp(7), dp(5))
                isFocusable = true
                setOnClickListener { model.select(id) }
                contentDescription = model.title(id)
            }
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            if (original) card.addView(label("⊘", 26), LinearLayout.LayoutParams(-1, dp(54)))
            else card.addView(image, LinearLayout.LayoutParams(-1, dp(54)))
            val title = label(card.contentDescription.toString(), 12)
            card.addView(title)
            cardTitles[id] = title
            cards.addView(card, LinearLayout.LayoutParams(dp(if (original) 52 else 86), -2)
                .apply { marginEnd = dp(5) })
            cardViews[id] = card to image
        }
        status = label("", 12).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        root.addView(status, LinearLayout.LayoutParams(-1, dp(26)))
        val footer = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        save = button("保存副本") { model.save() }
        resume = button("继续拍摄") { leave() }.apply {
            background = shape(Color.TRANSPARENT, 22).apply { setStroke(dp(1), 0xff4d4d45.toInt()) }
        }
        footer.addView(save, LinearLayout.LayoutParams(-2, dp(44)))
        footer.addView(android.widget.Space(this), LinearLayout.LayoutParams(0, 1, 1f))
        footer.addView(resume, LinearLayout.LayoutParams(-2, dp(44)))
        root.addView(footer, LinearLayout.LayoutParams(-1, dp(48)))
        model.changed = ::refresh
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        refresh()
    }

    companion object {
        internal const val B_COMPOSITION = "camera_b_composition"

        fun attachCameraBLooks(intent: Intent, composition: JSONObject) {
            val looks = composition.optJSONArray("looks") ?: return
            intent.putExtra(B_COMPOSITION, JSONObject().put("looks", looks)
                .put("recommendedLookId", composition.optString("recommendedLookId"))
                .put("reason", composition.optString("reason")).toString())
        }
    }

    private fun leave() {
        if (model.saving) return
        model.lastCopy?.let { setResult(Activity.RESULT_OK, Intent().setData(it)) }
        finish()
    }

    private fun refresh() {
        preview.setImageBitmap(model.image)
        preview.contentDescription = if (model.selected == model.captureKey) "当前成片" else "滤镜预览 · " + model.title(model.selected)
        header.text = if (collapsed) "AI 滤镜推荐  ⌃" else "AI 滤镜推荐  ⌄"
        trayScroll.visibility = if (collapsed) View.GONE else View.VISIBLE
        reason.visibility = if (collapsed || reason.text.isEmpty()) View.GONE else View.VISIBLE
        for ((id, views) in cardViews) {
            val chosen = model.selected == id
            val original = id == FilterPresetId.NATURAL.name
            views.first.isSelected = chosen
            views.first.isEnabled = !model.saving
            val paper = when {
                original -> if (chosen) 0x19ffffff else Color.TRANSPARENT
                chosen -> 0xfffaf5e9.toInt()
                else -> 0xff49494d.toInt()
            }
            views.first.background = shape(paper, if (original) 10 else 5)
            cardTitles.getValue(id).setTextColor(when {
                original && chosen -> 0xffffcd76.toInt()
                chosen -> 0xff18191b.toInt()
                else -> 0xfff5f2ed.toInt()
            })
            views.second.setImageBitmap(model.thumbnails[id])
        }
        save.visibility = if (model.selectedIsStored) View.GONE else View.VISIBLE
        save.isEnabled = !model.saving && model.selected !in model.saved && model.ready
        save.text = when { model.saving -> "正在保存"; model.selected in model.saved -> "副本已保存"; else -> "保存副本" }
        resume.isEnabled = !model.saving
        status.text = model.message
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::model.isInitialized) model.storeState(outState)
        outState.putBoolean("collapsed", collapsed)
    }
    override fun onDestroy() {
        if (::model.isInitialized) model.changed = null
        super.onDestroy()
    }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(text: String, size: Int) = TextView(this).apply {
        this.text = text; textSize = size.toFloat(); gravity = Gravity.CENTER; setTextColor(Color.WHITE)
    }
    private fun button(text: String, description: String = text, action: () -> Unit) = Button(this).apply {
        this.text = text; contentDescription = description; isAllCaps = false; setTextColor(Color.WHITE)
        textSize = 14f; background = shape(Color.TRANSPARENT, 12); setOnClickListener { action() }
    }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}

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
    private var revision = 0
    var changed: (() -> Unit)? = null
    private val sdkLooks = mutableMapOf<String, CameraBLook>()
    private val liveRecipes = linkedMapOf<String, FilterRecipe>()
    var reason = ""
        private set
    private val originalKey = FilterPresetId.NATURAL.name
    private val styledCaptureKey = "captured_photo"
    var captureKey = originalKey
        private set
    val selectedIsStored: Boolean get() = selected == captureKey || selected == originalKey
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
    val saved = mutableSetOf<String>()
    var lastCopy: Uri? = null
        private set

    fun open(intent: Intent, restored: Bundle?) {
        if (::original.isInitialized) return
        original = checkNotNull(intent.data)
        captured = Uri.parse(intent.getStringExtra("captured") ?: original.toString())
        look = PhotoLook(intent.getBooleanExtra("classic", false), intent.getIntExtra("beauty", 0))
        watermark = intent.getBooleanExtra("watermark", false)
        format = PhotoFormat.valueOf(intent.getStringExtra("format") ?: "JPEG")
        val capturePreset = FilterPresetId.fromLegacy(intent.getStringExtra("capture_filter").orEmpty()).name
        val cloudRanks = intent.getStringArrayListExtra("cloud_ranks").orEmpty()
        val fromCloud = cloudRanks.isNotEmpty()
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
        val offered = liveRecipes[capturePreset]
        captureKey = when {
            captured == original -> originalKey
            capturePreset == originalKey || offered != null && intent.hasExtra("capture_strength") &&
                (intent.getFloatExtra("capture_strength", -1f) != offered.intensity ||
                    intent.getBooleanExtra("capture_color_matrix", false) != offered.useColorMatrix) -> styledCaptureKey
            else -> capturePreset
        }
        val b = intent.getStringExtra(ShotReviewActivity.B_COMPOSITION)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val looks = b?.optJSONArray("looks")
        if (looks != null) for (i in 0 until minOf(3, looks.length())) {
            val row = looks.optJSONObject(i) ?: continue
            val recipe = CameraBLook.fromRecommendation(row) ?: continue
            if (store.cameraB.name(recipe) != null) sdkLooks[recipe.lookId] = recipe
        }
        candidates = (listOf(originalKey) + liveRecipes.keys + captureKey + sdkLooks.keys).distinct()
        val recommended = if (fromCloud) liveRecipes.keys.firstOrNull() else b?.optString("recommendedLookId")?.takeIf { it in sdkLooks }
        selected = restored?.getString("selected")?.takeIf { it in candidates }
            ?: recommended?.takeIf { !intent.hasExtra("capture_strength") &&
                capturePreset == originalKey && !intent.getBooleanExtra("capture_filter_locked", false) } ?: captureKey
        saved += restored?.getStringArrayList("copies").orEmpty().filter { it in candidates }
        lastCopy = restored?.getString("last_copy")?.let(Uri::parse)
        reason = intent.getStringExtra("reason")?.takeIf { it.isNotBlank() }
            ?: b?.optString("reason").orEmpty()
        requestPreview()
        worker.execute {
            candidates.filter { it != FilterPresetId.NATURAL.name }.forEach { id ->
                val thumb = runCatching { variant(id, 144) }.getOrNull() ?: return@forEach
                main.post { if (!dead) { thumbnails[id] = thumb; changed?.invoke() } else thumb.recycle() }
            }
        }
    }
    fun storeState(out: Bundle) {
        out.putString("selected", selected)
        out.putStringArrayList("copies", ArrayList(saved))
        out.putString("last_copy", lastCopy?.toString())
    }
    fun title(id: String): String {
        if (id == originalKey) return "原图"
        if (id == styledCaptureKey) return "拍摄成片"
        sdkLooks[id]?.let { return store.cameraB.name(it) ?: id }
        return getApplication<Application>().getString(FilterPresetId.valueOf(id).titleResource())
    }

    fun select(id: String) {
        if (id !in candidates || saving || id == selected && ready) return
        selected = id
        requestPreview()
    }
    private fun recipe(id: String) = liveRecipes[id] ?: FilterCatalog.recipe(FilterPresetId.fromLegacy(id))

    private fun variant(id: String, max: Int): Bitmap {
        val context = getApplication<Application>()
        if (id == originalKey) return checkNotNull(loadShotThumbnail(context, original, max))
        if (id == captureKey) return checkNotNull(loadShotThumbnail(context, captured, max))
        val neutral = checkNotNull(loadShotThumbnail(context, original, max, srgb = id in sdkLooks || recipe(id).useColorMatrix))
        return store.renderReview(neutral, recipe(id), look, watermark, sdkLooks[id])
    }
    private fun requestPreview() {
        val token = ++revision
        val id = selected
        ready = false
        message = "正在载入成片"
        changed?.invoke()
        worker.execute {
            val output = runCatching { variant(id, 1024) }.getOrNull()
            main.post {
                if (dead || token != revision) { output?.recycle(); return@post }
                image = output
                ready = output != null
                message = if (output == null) "预览载入失败，点选滤镜可重试" else ""
                changed?.invoke()
            }
        }
    }
    fun save() {
        if (saving || !ready || selectedIsStored || selected in saved) return
        val id = selected
        saving = true; message = "正在保存滤镜副本"; changed?.invoke()
        worker.execute {
            val output = runCatching { store.saveReviewCopy(original, recipe(id), watermark, look, format, sdkLooks[id]) }.getOrNull()
            main.post {
                if (dead) return@post
                saving = false
                if (output != null) { lastCopy = output; saved += id }
                message = if (output != null) "滤镜副本已保存" else "副本保存失败，可以重试"
                changed?.invoke()
            }
        }
    }
    override fun onCleared() {
        dead = true
        changed = null
        worker.execute { renderer.close() }
        worker.shutdown()
    }
}
