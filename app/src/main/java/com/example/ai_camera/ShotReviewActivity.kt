package com.example.ai_camera

import android.app.Activity
import android.content.Intent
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
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.ViewModelProvider
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.review.ShotReviewModel
import org.json.JSONObject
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
        preview.contentDescription = if (model.selected == model.captureKey) "当前成片" else "滤镜预览 · " + model.title(model.selected)
        val heading = if (model.catalogOnly) "滤镜" else "AI 滤镜推荐"
        header.contentDescription = heading
        header.text = if (collapsed) "$heading  ⌃" else "$heading  ⌄"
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
