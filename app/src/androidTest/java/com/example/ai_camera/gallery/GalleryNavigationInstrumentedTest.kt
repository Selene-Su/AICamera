package com.example.ai_camera.gallery

import android.test.InstrumentationTestCase
import android.view.View
import android.widget.ImageButton
import kotlin.math.roundToInt

@Suppress("DEPRECATION")
class GalleryNavigationInstrumentedTest : InstrumentationTestCase() {
    fun testNamesSelectionTargetsAndActionsInBothOrientations() {
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val density = context.resources.displayMetrics.density
            val ids = listOf("camera", "gallery", "me")
            val labels = listOf("相机", "广场", "我的")
            for (width in listOf(320, 640)) {
                for (active in ids) {
                    val clicks = mutableListOf<String>()
                    val bar = GalleryNavigation(context, active) { clicks.add(it) }
                    val px = (width * density).roundToInt()
                    bar.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    bar.layout(0, 0, px, bar.measuredHeight)
                    assertEquals(3, bar.childCount)
                    var previousRight = 0
                    ids.forEachIndexed { index, id ->
                        val button = bar.getChildAt(index) as ImageButton
                        assertEquals(labels[index], button.contentDescription)
                        assertEquals(id == active, button.isSelected)
                        assertTrue(button.left >= previousRight)
                        previousRight = button.right
                        assertTrue(button.width >= (48 * density).roundToInt())
                        assertTrue(button.height >= (48 * density).roundToInt())
                        assertTrue(button.performClick())
                    }
                    assertEquals(ids, clicks)
                }
            }
        }
    }
}
