package com.example.ai_camera.gallery

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal class GalleryWidgets(val context: Context) {
    val dark = context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val background = if (dark) 0xff080808.toInt() else 0xfff5f5f5.toInt()
    val surface = if (dark) 0xff171717.toInt() else -1
    val inset = if (dark) 0xff292929.toInt() else 0xffebebeb.toInt()
    val ink = if (dark) 0xfff5f5f5.toInt() else 0xff111111.toInt()
    val muted = if (dark) 0xffa1a1aa.toInt() else 0xff666666.toInt()
    val line = if (dark) 0xff343434.toInt() else 0xffdcdcdc.toInt()

    fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()
    fun box(color: Int, radius: Int = 16, outline: Boolean = false) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (outline) setStroke(dp(1), line)
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    fun card() = column().apply { background = box(surface, 20, true); clipToOutline = true }
    fun text(value: String, size: Int = 15, bold: Boolean = false, color: Int = ink) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }

    fun button(title: String, primary: Boolean = false, action: () -> Unit) = Button(context).apply {
        text = title
        textSize = 14f
        isAllCaps = false
        minHeight = dp(48)
        minimumHeight = dp(48)
        minWidth = 0
        minimumWidth = 0
        stateListAnimator = null
        background = box(if (primary) ink else surface, 18, !primary)
        setTextColor(if (primary) backgroundColorForInk() else ink)
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { action() }
    }

    private fun backgroundColorForInk() = if (dark) 0xff101010.toInt() else -1

    fun field(label: String, initial: String = "") = EditText(context).apply {
        hint = label
        contentDescription = label
        isSingleLine = true
        textSize = 15f
        setTextColor(ink)
        setHintTextColor(muted)
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(48)
        background = box(surface, 13, true)
        setText(initial)
    }

    fun picture(description: String, crop: Boolean) = ImageView(context).apply {
        contentDescription = description
        scaleType = if (crop) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        background = box(inset, 14)
        clipToOutline = crop
    }

    fun add(parent: LinearLayout, child: View, height: Int = -2, top: Int = 10) {
        parent.addView(child, LinearLayout.LayoutParams(-1, if (height < 0) height else dp(height)).apply {
            topMargin = dp(top)
        })
    }

    fun flex(parent: LinearLayout, child: View, gap: Int = 0) {
        parent.addView(child, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(gap) })
    }

    fun heading(parent: LinearLayout, title: String, subtitle: String? = null) {
        add(parent, text(title, 27, bold = true), top = 12)
        if (!subtitle.isNullOrBlank()) add(parent, text(subtitle, 14, color = muted), top = 5)
    }
}