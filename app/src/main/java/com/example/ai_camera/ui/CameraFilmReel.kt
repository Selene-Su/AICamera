package com.example.ai_camera.ui

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView

/** The film under the shutter axis is applied as the reel moves. Both end cards can reach the index. */
internal class CameraFilmReel(context: Context, private val tray: FilterRecommendationTray) : HorizontalScrollView(context) {
    private var tracking = false
    private var settling = false
    private val settle = Runnable {
        if (!tracking && settling) {
            val card = nearest() ?: return@Runnable
            settling = false
            tray.selectCard(card)
            smoothScrollTo(centerOf(card), 0)
        }
    }

    init {
        isHorizontalScrollBarEnabled = false
        addView(tray)
        tray.onCardTapped = { card ->
            settling = false
            smoothScrollTo(centerOf(card), 0)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cardWidth = tray.getChildAt(0).layoutParams.width
        val side = ((width - cardWidth) / 2).coerceAtLeast(0)
        if (tray.paddingLeft != side) tray.setPadding(side, 0, side, 0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun centerSelection() {
        tracking = false
        settling = false
        post { tray.selectedCard()?.let { scrollTo(centerOf(it), 0) } }
    }

    private fun centerOf(card: View) = card.left + (card.width - width) / 2

    private fun nearest() = (0 until tray.childCount).map(tray::getChildAt)
        .filter { it.visibility == VISIBLE }
        .minByOrNull { kotlin.math.abs(centerOf(it) - scrollX) }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                settling = false
                removeCallbacks(settle)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                settling = true
                postDelayed(settle, 100)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!tracking && !settling) return
        nearest()?.let(tray::selectCard)
        if (settling) {
            removeCallbacks(settle)
            postDelayed(settle, 100)
        }
    }
}
