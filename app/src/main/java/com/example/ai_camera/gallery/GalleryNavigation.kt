package com.example.ai_camera.gallery

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import com.example.ai_camera.R
import kotlin.math.roundToInt

/** Shared icon row above system insets, including in the native viewfinder and review. */
class GalleryNavigation(context: Context, selected: String, onSelect: (String) -> Unit) : LinearLayout(context) {
    init {
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        layoutDirection = LAYOUT_DIRECTION_LTR
        orientation = HORIZONTAL
        setPadding(dp(14), dp(5), dp(14), dp(5))
        setBackgroundColor(if (dark) 0xff101010.toInt() else Color.WHITE)
        listOf(
            Triple("camera", "相机", R.drawable.ic_tab_camera),
            Triple("gallery", "广场", R.drawable.ic_tab_gallery),
            Triple("me", "我的", R.drawable.ic_tab_profile)
        ).forEach { (id, label, icon) ->
            val active = id == selected
            val fill = when {
                !active -> Color.TRANSPARENT
                dark -> 0xff292929.toInt()
                else -> 0xffededed.toInt()
            }
            val ink = if (active) {
                if (dark) Color.WHITE else Color.BLACK
            } else if (dark) 0xffa1a1aa.toInt() else 0xff666666.toInt()
            val shape = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(fill)
            }
            addView(ImageButton(context).apply {
                contentDescription = label
                isSelected = active
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                background = RippleDrawable(ColorStateList.valueOf(0x30777777), shape, null)
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(ink)
                scaleType = ImageView.ScaleType.CENTER
                setOnClickListener { onSelect(id) }
            }, LayoutParams(0, dp(48), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
