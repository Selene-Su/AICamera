package com.example.ai_camera

import com.example.ai_camera.ui.ColorPalettePad
import com.example.ai_camera.ui.Appearance
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.gallery.GalleryActivity
import com.example.ai_camera.gallery.GalleryNavigation
import com.example.ai_camera.gallery.GalleryWidgets
import com.example.ai_camera.review.ShotReviewModel
import org.json.JSONObject
import kotlin.math.roundToInt

/** Review a published photo and apply the actual recipes from the shooting session. */
class ShotReviewActivity : ComponentActivity() {
    private lateinit var model: ShotReviewModel
    private lateinit var preview: ImageView
    private lateinit var save: Button
    private lateinit var submit: Button
    private val widgets by lazy { GalleryWidgets(this) }
    private val gallery = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK && it.data?.getStringExtra("tab") == "camera") leave()
        else if (it.data?.getBooleanExtra("source_unavailable", false) == true) model.sourceUnavailable()
    }
    private lateinit var resume: Button
    private lateinit var album: Button
    private lateinit var edit: Button
    private lateinit var paletteEditor: LinearLayout
    private lateinit var pad: ColorPalettePad
    private lateinit var strength: SeekBar
    private lateinit var readout: TextView
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            model.prepareAlbum(uri)
        }
    }
    private lateinit var header: Button
    private lateinit var cards: LinearLayout
    private lateinit var trayScroll: HorizontalScrollView
    private lateinit var reason: TextView
    private lateinit var status: TextView
    private var collapsed = false
    private val cardViews = mutableMapOf<String, Pair<LinearLayout, ImageView>>()
    private val cardTitles = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        Appearance.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (intent.data == null) { finish(); return }
        model = ViewModelProvider(this)[ShotReviewModel::class.java]
        model.open(intent, savedInstanceState)
        collapsed = savedInstanceState?.getBoolean("collapsed") ?: false
        val root = vertical().apply { setBackgroundColor(Appearance.navigationColor(this@ShotReviewActivity)) }
        setContentView(root)
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = widgets.background
            if (Build.VERSION.SDK_INT >= 26) window.navigationBarColor = Appearance.navigationColor(this)
        }
        WindowInsetsControllerCompat(window, root).apply {
            isAppearanceLightStatusBars = !widgets.dark
            isAppearanceLightNavigationBars = !widgets.dark
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sys = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }
        val content = vertical().apply { setBackgroundColor(widgets.background); setPadding(dp(12), 0, dp(12), dp(4)) }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        val heading = FrameLayout(this)
        heading.addView(label("成片回看", 17), FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        heading.addView(button("‹", "返回拍摄") { backFromReview() }.apply { textSize = 26f },
            FrameLayout.LayoutParams(dp(48), -1, Gravity.START))
        album = button("相册", "相册") {
            try { pickImage.launch(arrayOf("image/*")) }
            catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, "设备上没有可用的图片选择器", Toast.LENGTH_SHORT).show() }
        }
        heading.addView(album, FrameLayout.LayoutParams(-2, -1, Gravity.END))
        content.addView(heading, LinearLayout.LayoutParams(-1, dp(48)))
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val body = LinearLayout(this).apply { orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        content.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        preview = widgets.picture("当前成片", crop = false)
        body.addView(preview, if (landscape) LinearLayout.LayoutParams(0, -1, 1.2f)
            else LinearLayout.LayoutParams(-1, 0, 1f))
        val controls = vertical()
        if (landscape) {
            val scroll = ScrollView(this).apply { addView(controls); isFillViewport = true }
            body.addView(scroll, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(10) })
        } else body.addView(controls, LinearLayout.LayoutParams(-1, -2))
        intent.getStringExtra("meta")?.takeIf { it.isNotBlank() }?.let {
            controls.addView(label(it, 12).apply { setTextColor(widgets.muted) })
        }
        val tray = vertical().apply {
            setPadding(dp(8), 0, dp(8), dp(6))
            background = widgets.box(widgets.surface, 16, outline = true)
        }
        controls.addView(tray, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        header = button("AI 滤镜推荐") { collapsed = !collapsed; refresh() }
        val trayHeader = LinearLayout(this)
        trayHeader.addView(header, LinearLayout.LayoutParams(0, -1, 1f))
        edit = button("手动调色") {
            if (model.editingPalette) model.closePalette(cancel = false) else model.beginPalette()
        }
        trayHeader.addView(edit, LinearLayout.LayoutParams(-2, -1))
        tray.addView(trayHeader, LinearLayout.LayoutParams(-1, dp(42)))
        reason = label(model.reason, 12).apply {
            setTextColor(widgets.muted)
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        tray.addView(reason)
        cards = LinearLayout(this).apply { gravity = Gravity.CENTER }
        trayScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(cards) }
        tray.addView(trayScroll)
        paletteEditor = vertical()
        pad = ColorPalettePad(this) { x, y -> model.adjustPalette(x, y, model.palette.strength) }
        paletteEditor.addView(pad, LinearLayout.LayoutParams(dp(118), dp(106)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        readout = label("", 12).apply { setTextColor(widgets.muted) }
        paletteEditor.addView(readout)
        val strengthRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        strength = SeekBar(this).apply {
            max = 100
            contentDescription = "滤镜浓度"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) model.adjustPalette(model.palette.x, model.palette.y, value / 100f)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        strengthRow.addView(strength, LinearLayout.LayoutParams(0, dp(44), 1f))
        strengthRow.addView(button("重置") { model.resetPalette() })
        paletteEditor.addView(strengthRow)
        tray.addView(paletteEditor)
        status = label("", 12).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextColor(widgets.muted)
        }
        controls.addView(status)
        val footer = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        save = button("保存副本") { model.save() }
        resume = button("继续拍摄") { leave() }
        footer.addView(save, LinearLayout.LayoutParams(-2, dp(48)))
        footer.addView(android.widget.Space(this), LinearLayout.LayoutParams(0, 1, 1f))
        footer.addView(resume, LinearLayout.LayoutParams(-2, dp(48)))
        controls.addView(footer)
        submit = widgets.button("投稿到主题", primary = true) { model.save(submit = true) }
        controls.addView(submit, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(GalleryNavigation(this, "camera") { tab ->
            if (!model.saving) {
                if (tab == "camera") leave() else openGallery(tab)
            }
        }, LinearLayout.LayoutParams(-1, -2))
        model.changed = ::refresh
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = backFromReview()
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

    private fun backFromReview() {
        if (model.editingPalette) model.closePalette(cancel = true) else leave()
    }

    private fun launchPendingAlbum() {
        val next = model.takeAlbum() ?: return
        startActivity(next.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT))
        finish()
    }

    private fun leave() {
        if (model.saving) return
        model.lastCopy?.let { setResult(Activity.RESULT_OK, Intent().setData(it)) }
        finish()
    }

    private fun openGallery(tab: String, uri: Uri? = null) {
        gallery.launch(Intent(this, GalleryActivity::class.java).putExtra("tab", tab).setData(uri))
    }

    override fun onPostResume() {
        super.onPostResume()
        if (!isFinishing && widgets.dark != Appearance.isDark(this)) { recreate(); return }
        if (::model.isInitialized) {
            launchPendingAlbum()
            model.takeSubmission()?.let { openGallery("submit", it) }
        }
    }

    private fun rebuildCards() {
        cards.removeAllViews()
        cardViews.clear()
        cardTitles.clear()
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
    }

    private fun refresh() {
        if (cardViews.keys.toList() != model.candidates) rebuildCards()
        reason.text = model.reason
        preview.setImageBitmap(model.image)
        preview.contentDescription = if (model.palette.active) "手动调色预览" else if (model.selected == model.captureKey) "当前成片" else "选中版本 · " + model.title(model.selected)
        val heading = if (model.catalogOnly) "滤镜" else "AI 滤镜推荐"
        header.contentDescription = heading
        val editing = model.editingPalette
        edit.text = if (editing) "完成" else "手动调色"
        edit.contentDescription = edit.text
        edit.isEnabled = !model.saving && (editing || model.ready)
        album.isEnabled = !model.saving && !editing
        header.isEnabled = !editing && !model.saving
        header.text = if (editing) "手动调色" else if (collapsed) "$heading  ⌃" else "$heading  ⌄"
        trayScroll.visibility = if (collapsed || editing) View.GONE else View.VISIBLE
        reason.visibility = if (editing || collapsed || reason.text.isEmpty()) View.GONE else View.VISIBLE
        paletteEditor.visibility = if (editing) View.VISIBLE else View.GONE
        if (editing) {
            val current = model.palette
            pad.showPosition(current.x, current.y)
            pad.isEnabled = !model.saving
            strength.isEnabled = !model.saving
            strength.progress = (current.strength * 100).roundToInt()
            readout.text = "明暗 ${((.5f - current.y) * 200).roundToInt()}　彩度 ${((current.x - .5f) * 200).roundToInt()}　浓度 ${strength.progress}%"
        }
        for ((id, views) in cardViews) {
            val chosen = model.selected == id
            views.first.isSelected = chosen
            views.first.isEnabled = !model.saving
            views.first.background = widgets.box(if (chosen) widgets.inset else widgets.surface, 12, outline = chosen)
            cardTitles.getValue(id).setTextColor(if (chosen) widgets.ink else widgets.muted)
            views.second.setImageBitmap(model.thumbnails[id])
        }
        save.visibility = if (model.selectedIsStored) View.GONE else View.VISIBLE
        save.isEnabled = !model.saving && !model.selectedIsStored && model.ready
        save.text = if (model.saving) "正在处理" else "保存副本"
        submit.isEnabled = !model.saving && model.ready
        submit.text = if (model.selectedIsStored) "投稿到主题" else "保存并投稿"
        resume.isEnabled = !model.saving
        status.text = model.message.ifBlank { if (model.palette.active && !editing) "手动调色 · " + model.title(model.selected) else "" }
        status.visibility = if (status.text.isBlank()) View.GONE else View.VISIBLE
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            launchPendingAlbum()
            model.takeSubmission()?.let { openGallery("submit", it) }
        }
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
        this.text = text; textSize = size.toFloat(); gravity = Gravity.CENTER; setTextColor(widgets.ink)
    }
    private fun button(text: String, description: String = text, action: () -> Unit) = Button(this).apply {
        this.text = text; contentDescription = description; isAllCaps = false; setTextColor(widgets.ink)
        textSize = 14f; background = shape(Color.TRANSPARENT, 12); setOnClickListener { action() }
    }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
