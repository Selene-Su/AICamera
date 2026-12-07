package com.example.ai_camera.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.example.ai_camera.filter.FilterPresetId
import com.example.ai_camera.filter.FilterRecipe
import kotlin.math.abs
import kotlin.math.roundToInt

/** One bottom-anchored surface for both the ranked filters and the selected recipe. */
internal class RecommendationPaletteTray(
    context: Context,
    private val rail: HorizontalScrollView,
    private val pad: ColorPalettePad,
    reset: ImageButton,
    private val landscape: Boolean,
    private val onExpand: () -> Unit,
    private val onCollapse: () -> Unit,
    onTune: () -> Unit,
    onChooseFilter: () -> Unit,
    private val onHeight: (height: Int, screenHeight: Int) -> Unit,
    onStrength: (Int) -> Unit,
) : FrameLayout(context) {
    private val controlColors = CameraControlColors(context)
    private val recommendations = FrameLayout(context)
    private val editor = FrameLayout(context)
    private val handle = FrameLayout(context)
    private val heading = label("推荐滤镜", 15).apply { setTypeface(typeface, Typeface.BOLD) }
    private val edited = label("已微调", 12)
    private val tune = action("调色", "调整当前滤镜", onTune)
    private val look = action("", "选择滤镜", onChooseFilter).apply {
        ellipsize = TextUtils.TruncateAt.END
        visibility = GONE
    }
    private val readout = label("", 13)
    private val percent = label("", 12)
    private val strength = SeekBar(context).apply {
        max = 100
        contentDescription = "滤镜强度"
        progressTintList = ColorStateList.valueOf(controlColors.ink)
        progressBackgroundTintList = ColorStateList.valueOf(controlColors.line)
        thumbTintList = ColorStateList.valueOf(controlColors.ink)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) onStrength(value)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }
    private val strengthRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        addView(label("浓度", 12))
        addView(strength, LinearLayout.LayoutParams(0, -1, 1f))
        addView(percent)
    }
    private var expanded = false
    private var canReopen = false
    private var animator: ValueAnimator? = null
    private var availableHeight = 0
    private var bottomInset = 0
    private var settledHeight = 0

    init {
        visibility = GONE
        isClickable = true
        contentDescription = "推荐与调色托盘"
        // The handle's touch target extends below its visible 34dp line. Keep the reset clear.
        handle.addView(View(context).apply {
            background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(controlColors.secondary) }
        }, box(34, 4, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(11) })
        handle.setOnClickListener { if (expanded) onCollapse() else if (canReopen) onExpand() }
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        var downX = 0f
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    downX = event.rawX
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP -> {
                    val dy = event.rawY - downY
                    val dx = abs(event.rawX - downX)
                    when {
                        dy > slop * 2 && dy > dx && expanded -> onCollapse()
                        -dy > slop * 2 && -dy > dx && !expanded && canReopen -> onExpand()
                        abs(dy) <= slop && dx <= slop -> view.performClick()
                    }
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            true
        }
        recommendations.addView(heading, box(-2, 27, Gravity.TOP or Gravity.START).apply { marginStart = dp(21) })
        recommendations.addView(edited, box(-2, 27, Gravity.TOP or Gravity.END).apply { marginEnd = dp(78) })
        editor.addView(readout, box(-1, 36, Gravity.TOP).apply { leftMargin = dp(45); rightMargin = dp(45) })
        editor.addView(reset, box(48, 48, Gravity.TOP or Gravity.END).apply { marginEnd = dp(6) })
        editor.addView(pad, box(120, 120, Gravity.CENTER))
        editor.addView(strengthRow, box(250, 42, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(recommendations, contentBox())
        addView(handle, box(96, 48, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        addView(tune, box(58, 48, Gravity.TOP or Gravity.END).apply { marginEnd = dp(10) })
        addView(look, box(-2, 44, Gravity.TOP or Gravity.START).apply { marginStart = dp(10) })
    }

    private fun contentBox() = LayoutParams(-1, -1).apply { topMargin = dp(if (landscape) 20 else 25) }

    fun mountRail() {
        if (rail.parent === recommendations) return
        (rail.parent as? ViewGroup)?.removeView(rail)
        recommendations.addView(rail, box(-1, 50, Gravity.TOP).apply {
            topMargin = dp(31); leftMargin = dp(18); rightMargin = dp(18)
        })
    }

    fun show(open: Boolean, reopen: Boolean, selectable: Boolean) {
        val wasVisible = visibility == VISIBLE
        val changed = expanded != open
        expanded = open
        canReopen = reopen
        tune.visibility = if (!open && selectable) VISIBLE else GONE
        look.visibility = if (open) VISIBLE else GONE
        handle.isEnabled = open || reopen
        handle.isFocusable = handle.isEnabled
        handle.contentDescription = when {
            open -> "收起调色"
            reopen -> "展开调色"
            else -> null
        }
        if (changed) {
            removeView(if (open) recommendations else editor)
            addView(if (open) editor else recommendations, 0, contentBox())
        }
        visibility = VISIBLE
        setTrayHeight(changed && wasVisible && isAttachedToWindow)
    }

    fun hide() {
        animator?.cancel()
        animator = null
        settledHeight = 0
        visibility = GONE
    }

    fun fit(screenHeight: Int, safeBottom: Int) {
        if (screenHeight == availableHeight && safeBottom == bottomInset) return
        availableHeight = screenHeight
        bottomInset = safeBottom
        setPadding(0, 0, 0, safeBottom)
        if (visibility == VISIBLE) setTrayHeight(false)
    }

    private fun setTrayHeight(animate: Boolean) {
        if (availableHeight == 0) return
        val usable = (availableHeight - bottomInset).coerceAtLeast(1)
        val target = bottomInset + when {
            landscape && expanded -> (usable * .58f).roundToInt().coerceIn(dp(168), dp(232))
            landscape -> dp(105)
            expanded -> (usable * .34f).roundToInt().coerceIn(dp(245), dp(286))
            else -> (usable * .17f).roundToInt().coerceIn(dp(136), dp(154))
        }.coerceAtMost((usable - dp(if (landscape) 64 else 94)).coerceAtLeast(1))
        if (settledHeight == target) {
            onHeight(layoutParams.height, usable)
            return
        }
        settledHeight = target
        animator?.cancel()
        fun applyHeight(value: Int) {
            if (layoutParams.height != value) {
                layoutParams = layoutParams.apply { height = value }
            }
            onHeight(value, usable)
        }
        val startHeight = layoutParams.height
        if (!animate || startHeight <= 0) {
            applyHeight(target)
            return
        }
        animator = ValueAnimator.ofInt(startHeight, target).apply {
            duration = 320
            interpolator = PathInterpolator(.22f, .78f, .18f, 1f)
            addUpdateListener { applyHeight(it.animatedValue as Int) }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (expanded) {
            look.maxWidth = ((MeasureSpec.getSize(widthMeasureSpec) - dp(96)) / 2 - dp(12)).coerceAtLeast(1)
            val contentHeight = MeasureSpec.getSize(heightMeasureSpec) - bottomInset - contentBox().topMargin
            val space = contentHeight - dp(84)
            val side = minOf(dp(if (landscape || availableHeight < dp(690)) 118 else 144), space, MeasureSpec.getSize(widthMeasureSpec) - dp(24)).coerceAtLeast(1)
            pad.layoutParams.width = side
            pad.layoutParams.height = side
            strengthRow.layoutParams.width = minOf(dp(250), (MeasureSpec.getSize(widthMeasureSpec) - dp(32)).coerceAtLeast(1))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun showRecipe(recipe: FilterRecipe, initialStrength: Float) {
        fun signed(value: Float): String {
            val number = (value * 100).roundToInt()
            return if (number > 0) "+$number" else number.toString()
        }
        val value = (recipe.intensity * 100).roundToInt()
        val name = context.getString(recipe.presetId.titleResource())
        look.text = "$name ▾"
        look.contentDescription = "选择滤镜，当前$name"
        readout.text = "明暗 ${signed(1f - recipe.paletteY * 2f)}    彩度 ${signed(recipe.paletteX * 2f - 1f)}    浓度 $value"
        percent.text = "$value%"
        if (strength.progress != value) strength.progress = value
        strength.isEnabled = recipe.hasPaletteAdjustment || recipe.presetId != FilterPresetId.NATURAL
        edited.visibility = if (recipe.hasPaletteAdjustment || recipe.intensity != initialStrength) VISIBLE else GONE
        pad.showPosition(recipe.paletteX, recipe.paletteY)
    }

    private fun label(value: String, size: Int) = TextView(context).apply {
        text = value; textSize = size.toFloat(); gravity = Gravity.CENTER
        setTextColor(controlColors.ink); includeFontPadding = false; maxLines = 1
    }
    private fun action(text: String, description: String, onClick: () -> Unit) = label(text, 13).apply {
        contentDescription = description
        isFocusable = true
        setPadding(dp(8), 0, dp(8), 0)
        background = RippleDrawable(ColorStateList.valueOf(controlColors.ripple), null, null)
        setOnClickListener { onClick() }
    }
    private fun dp(value: Int) = if (value < 0) value else (value * resources.displayMetrics.density).roundToInt()
    private fun box(width: Int, height: Int, gravity: Int) = LayoutParams(dp(width), dp(height), gravity)
}
