package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.ai_camera.R
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.filter.LookCatalog
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.FilterUiState
import com.example.ai_camera.filter.render.ColorMatrixPreviewRenderer
import com.example.ai_camera.filter.render.CpuLutCaptureRenderer
import com.example.ai_camera.filter.render.LutRepository
import kotlin.math.roundToInt
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Renders the film reel and ranked suggestions from the same immutable current frame. */
class FilterRecommendationTray(context: Context, private val live: Boolean = false, private val onSelect: (FilterPresetId) -> Unit) : LinearLayout(context), AutoCloseable {
    private val controlColors = CameraControlColors(context)
    private data class Work(val frame: Bitmap, val timestampMs: Long, val recipes: List<FilterRecipe>, val revision: Long)
    var onCardTapped: ((android.view.View) -> Unit)? = null
    fun selectedCard(): android.view.View? = cards.firstOrNull { it.visibility == VISIBLE && it.isSelected }
    fun selectCard(card: android.view.View) {
        if (!selectionEnabled || card.visibility != VISIBLE) return
        val id = candidates.getOrNull(cards.indexOfFirst { it === card }) ?: return
        if (!matchesActive(cardRecipe(id))) onSelect(id)
    }
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "filter-thumbnails").apply { isDaemon = true } }
    private val renderer = CpuLutCaptureRenderer(LutRepository(context.assets))
    private val lock = Any()
    private val cards = List(LookCatalog.availablePresets.size) { Card(context) }
    private var state = FilterUiState()
    private var candidates = listOf(FilterPresetId.CLEAR, FilterPresetId.SOFT_FILM, FilterPresetId.WARM_LIGHT)
    private var frame: Bitmap? = null
    private var timestampMs = 0L
    private var revision = 0L
    private var pending: Work? = null
    private var draining = false
    @Volatile private var closed = false
    private val shown = mutableListOf<Bitmap>()
    private var shownTimestampMs = -1L
    private var active = false
    private var selectionEnabled = true
    var onComparisonFrames: ((Bitmap?, Bitmap?) -> Unit)? = null
    private val expireFrame = Runnable {
        if (frame != null && SystemClock.uptimeMillis() - timestampMs >= 2500L) clearFrames()
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        cards.forEachIndexed { index, card ->
            card.setOnClickListener {
                if (selectionEnabled && card.visibility == VISIBLE) candidates.getOrNull(index)?.let { id ->
                    onSelect(id)
                    onCardTapped?.invoke(card)
                }
            }
            val params = if (live) LayoutParams(-2, dp(44)) else LayoutParams(dp(60), -2).apply {
                if (index > 0) marginStart = dp(10)
            }
            addView(card, params)
        }
        update(state, false)
    }

    fun setPhotoLook(look: PhotoLook) {
        val finishing = if (look.isOriginal) null else look.colorFilter()
        cards.forEach { it.image.colorFilter = finishing }
    }

    fun setSelectionEnabled(value: Boolean) {
        if (selectionEnabled == value) return
        selectionEnabled = value
        cards.forEach { card ->
            if (!value) { card.cancelPendingInputEvents(); card.isPressed = false }
            card.isEnabled = value
            card.isClickable = value
            card.isFocusable = value
        }
    }

    /** Main thread. Copies a small, common crop before returning; caller retains input ownership. */
    fun submitFrame(input: Bitmap, capturedAtMs: Long) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed || input.isRecycled || capturedAtMs < 0L ||
            SystemClock.uptimeMillis() - capturedAtMs !in 0L..2500L) return
        val scale = minOf(1f, 256f / input.width, 512f / input.height)
        val width = (input.width * scale).roundToInt().coerceAtLeast(1)
        val height = (input.height * scale).roundToInt().coerceAtLeast(1)
        val source = Bitmap.createScaledBitmap(input, width, height, true)
        // createScaledBitmap returns input itself when dimensions match.
        val owned = if (source === input) checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false)) else source
        frame?.recycle()
        frame = owned
        timestampMs = capturedAtMs
        main.removeCallbacks(expireFrame)
        main.postDelayed(expireFrame, (capturedAtMs + 2501L - SystemClock.uptimeMillis()).coerceAtLeast(1L))
        if (active) requestRender()
    }

    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        if (active) requestRender() else {
            revision++
            synchronized(lock) { pending?.frame?.recycle(); pending = null }
        }
    }

    fun update(value: FilterUiState, analysisAvailable: Boolean, showAll: Boolean = false, includeOriginal: Boolean = false) {
        if (closed) return
        val oldRecipes = recipes()
        state = value
        val recommendations = if (analysisAvailable) value.recommendations.distinctBy { it.presetId }.take(3) else emptyList()
        val ranked = recommendations.map { it.presetId }
        candidates = when {
            showAll -> if (state.canPreviewFilm) LookCatalog.availablePresets else LookCatalog.presets
            includeOriginal -> value.liveFilmChoices
            ranked.isNotEmpty() -> ranked
            else -> listOf(FilterPresetId.CLEAR, FilterPresetId.SOFT_FILM, FilterPresetId.WARM_LIGHT)
        }
        cards.forEachIndexed { index, card ->
            val id = candidates.getOrNull(index)
            card.visibility = if (id == null) GONE else VISIBLE
            if (id != null) {
                val selected = matchesActive(cardRecipe(id))
                val title = context.getString(id.titleResource())
                val label = when {
                    selected -> context.getString(R.string.filter_selected, title)
                    recommendations.firstOrNull()?.let { it.presetId == id && it.confidence >= .5f } == true -> context.getString(R.string.filter_recommended, title)
                    else -> title
                }
                card.title.text = title
                card.title.setTextColor(controlColors.ink)
                card.bindFamily(id)
                card.contentDescription = label
                card.isSelected = selected
                card.background = null
                card.imageSlot.background = GradientDrawable().apply {
                    setColor(controlColors.inset); cornerRadius = dp(12).toFloat()
                }
                card.imageSlot.foreground = if (selected) GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); cornerRadius = dp(12).toFloat(); setStroke(dp(2), controlColors.ink)
                } else null
                if (live) card.bindLiveLook(id, selected)
            }
        }
        if (oldRecipes != recipes()) {
            revision++
            clearShown()
            if (active) requestRender()
        } else publishComparison()
    }

    /** Invalidates in-flight results and clears all camera pixels, including on pause/lens switch. */
    fun clearFrames() {
        main.removeCallbacks(expireFrame)
        revision++
        frame?.recycle(); frame = null
        synchronized(lock) { pending?.frame?.recycle(); pending = null }
        clearShown()
    }

    private fun recipes(): List<FilterRecipe> {
        val cards = candidates.map(::cardRecipe)
        // The original card can itself carry palette edits. Keep a neutral sample for the split view.
        return if (onComparisonFrames != null && cards.any { it.presetId == FilterPresetId.NATURAL && !it.isNoOp })
            cards + LookCatalog.recipe(FilterPresetId.NATURAL)
        else cards
    }

    private fun matchesActive(recipe: FilterRecipe) = recipe == state.recipe ||
        recipe.presetId == FilterPresetId.NATURAL && state.recipe.presetId == FilterPresetId.NATURAL

    private fun cardRecipe(id: FilterPresetId): FilterRecipe = state.selectionRecipe(id)

    private fun requestRender() {
        val current = frame ?: return
        if (SystemClock.uptimeMillis() - timestampMs !in 0L..2500L) { clearFrames(); return }
        val work = Work(checkNotNull(current.copy(Bitmap.Config.ARGB_8888, false)), timestampMs, recipes(), revision)
        synchronized(lock) {
            pending?.frame?.recycle(); pending = work
            if (draining) return
            draining = true
        }
        try { executor.execute { drain() } }
        catch (_: RejectedExecutionException) {
            synchronized(lock) { pending?.frame?.recycle(); pending = null; draining = false }
        }
    }

    private fun drain() {
        while (true) {
            val work = synchronized(lock) {
                pending.also { pending = null; if (it == null) draining = false }
            } ?: return
            val rendered = mutableListOf<Bitmap>()
            try {
                work.recipes.forEach { recipe ->
                    val output = if (recipe.useColorMatrix) ColorMatrixPreviewRenderer.renderOffscreen(work.frame, recipe)
                        else renderer.render(work.frame, recipe)
                    rendered += if (output === work.frame) checkNotNull(output.copy(Bitmap.Config.ARGB_8888, false)) else output
                }
                main.post {
                    if (closed || !active || revision != work.revision || work.timestampMs < shownTimestampMs ||
                        SystemClock.uptimeMillis() - work.timestampMs !in 0L..2500L) {
                        rendered.forEach { it.recycle() }
                    } else {
                        clearShown()
                        cards.forEachIndexed { index, card ->
                            card.image.setImageBitmap(rendered.getOrNull(index))
                            card.placeholder.visibility = if (index < rendered.size) GONE else VISIBLE
                        }
                        shownTimestampMs = work.timestampMs
                        shown.addAll(rendered)
                        publishComparison()
                    }
                }
            } catch (_: RuntimeException) { rendered.forEach { it.recycle() } }
            catch (_: OutOfMemoryError) { rendered.forEach { it.recycle() } }
            finally { work.frame.recycle() }
        }
    }

    private fun publishComparison() {
        val original = shown.getOrNull(candidates.size) ?: shown.getOrNull(candidates.indexOf(FilterPresetId.NATURAL))
        onComparisonFrames?.invoke(original,
            shown.getOrNull(candidates.indexOf(state.recipe.presetId)))
    }

    private fun clearShown() {
        onComparisonFrames?.invoke(null, null)
        shownTimestampMs = -1L
        cards.forEach { it.image.setImageDrawable(null); it.placeholder.visibility = VISIBLE }
        shown.forEach { it.recycle() }; shown.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        clearFrames()
        // Close on the same serial worker, after any current render, to preserve ownership.
        try { executor.execute { renderer.close() } } catch (_: RejectedExecutionException) { }
        executor.shutdown()
    }

    private inner class Card(context: Context) : LinearLayout(context) {
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val placeholder = TextView(context).apply {
            text = "等待取景"; textSize = 10f; setTextColor(controlColors.secondary); gravity = Gravity.CENTER
        }
        val imageSlot = android.widget.FrameLayout(context).apply { clipToOutline = true }
        private val ribbon = TextView(context).apply {
            textSize = 8f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        fun bindFamily(id: FilterPresetId) {
            val name = when (id) {
                FilterPresetId.POSITIVE_FILM, FilterPresetId.NEGATIVE_FILM, FilterPresetId.SOFT_FILM -> "FILM"
                FilterPresetId.VIVID_LANDSCAPE -> "VIVID"
                FilterPresetId.MONO -> "MONO"
                else -> ""
            }
            ribbon.visibility = if (name.isEmpty()) GONE else VISIBLE
            ribbon.text = name
            ribbon.setBackgroundColor(when (name) {
                "VIVID" -> Color.rgb(165, 18, 23)
                "MONO" -> Color.DKGRAY
                else -> Color.rgb(164, 69, 10)
            })
        }
        val title = TextView(context).apply {
            textSize = 11f; maxLines = 1; gravity = Gravity.CENTER
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(typeface, Typeface.NORMAL)
        }
        private val original = TextView(context).apply {
            text = "⊘"
            gravity = Gravity.CENTER
            textSize = 18f
            visibility = GONE
        }
        fun bindLiveLook(id: FilterPresetId, selected: Boolean) {
            val natural = id == FilterPresetId.NATURAL
            val foreground = if (selected) controlColors.assist else controlColors.ink
            title.setTextColor(foreground)
            original.setTextColor(foreground)
            if (natural) title.text = "原图"
            original.visibility = if (natural) VISIBLE else GONE
            imageSlot.visibility = if (natural) GONE else VISIBLE
            ribbon.visibility = GONE
            val note = when (id) {
                FilterPresetId.CLEAR -> "明亮轻盈"
                FilterPresetId.WARM_LIGHT -> "温暖光线"
                FilterPresetId.SOFT_PORTRAIT -> "柔和肤色"
                FilterPresetId.VIVID_LANDSCAPE -> "浓郁高对比"
                FilterPresetId.SOFT_FILM -> "暖调复古"
                FilterPresetId.MONO -> "黑白光影"
                FilterPresetId.POSITIVE_FILM -> "鲜明色彩"
                FilterPresetId.NEGATIVE_FILM -> "柔暖低反差"
                FilterPresetId.MUTED_NATURAL -> "自然色调"
                FilterPresetId.NATURAL -> ""
                else -> LookCatalog.definition(id).lookId.removePrefix("t3-").replace('-', ' ')
            }
            background = if (selected) GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if (controlColors.dark) intArrayOf(0x38bdeef4, 0x29b3cefa, 0x2eeed1dd)
                else intArrayOf(0xdfddf0f2.toInt(), 0xdfdde8fa.toInt(), 0xdff1e4ed.toInt())).apply {
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), controlColors.assist)
                } else null
            imageSlot.background = GradientDrawable().apply {
                cornerRadius = dp(5).toFloat()
                setColor(controlColors.inset)
            }
            imageSlot.foreground = GradientDrawable().apply {
                cornerRadius = dp(5).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), controlColors.line)
            }
            title.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
            contentDescription = if (natural) "原图" else "${title.text}，$note"
        }
        init {
            orientation = if (live) HORIZONTAL else VERTICAL
            gravity = Gravity.CENTER
            isFocusable = true; isClickable = true
            setPadding(dp(3), dp(3), dp(3), dp(3))
            imageSlot.addView(image, android.widget.FrameLayout.LayoutParams(-1, -1))
            imageSlot.addView(placeholder, android.widget.FrameLayout.LayoutParams(-1, -1))
            imageSlot.addView(ribbon, android.widget.FrameLayout.LayoutParams(-1, dp(12), Gravity.BOTTOM))
            if (live) {
                setPadding(dp(6), 0, dp(6), 0)
                placeholder.text = ""
                title.textSize = 12f
                addView(imageSlot, LayoutParams(dp(22), dp(22)))
                addView(original, LayoutParams(dp(17), -1))
                addView(title, LayoutParams(-2, -1).apply { marginStart = dp(4) })
            } else {
                addView(imageSlot, LayoutParams(-1, dp(54)))
                addView(title, LayoutParams(-1, dp(28)))
            }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
