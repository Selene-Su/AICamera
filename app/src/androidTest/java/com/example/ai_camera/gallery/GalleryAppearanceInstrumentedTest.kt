package com.example.ai_camera.gallery

import android.content.Context
import android.content.Intent
import android.test.InstrumentationTestCase
import android.view.ViewGroup
import android.widget.Button
import androidx.core.view.descendants
import com.example.ai_camera.ui.Appearance

@Suppress("DEPRECATION")
class GalleryAppearanceInstrumentedTest : InstrumentationTestCase() {
    fun testSettingsPersistsSelectionEvenWhenDisplayedPaletteDoesNotChange() {
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val original = prefs.getString("mode", null)
        var opened: GalleryActivity? = null
        try {
            Appearance.setMode(context, Appearance.Mode.SYSTEM)
            val intent = Intent(context, GalleryActivity::class.java).putExtra("tab", "me")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            val activity = instrumentation.startActivitySync(intent) as GalleryActivity
            opened = activity
            runTestOnUiThread {
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                fun button(label: String) = content.descendants.filterIsInstance<Button>()
                    .firstOrNull { it.text.toString() == label }

                // My can restore a work detail or the submission list from an earlier visit.
                repeat(2) {
                    if (button("外观设置") == null && button("跟随系统") == null) {
                        activity.onBackPressedDispatcher.onBackPressed()
                    }
                }
                if (button("跟随系统") != null) activity.onBackPressedDispatcher.onBackPressed()
                assertTrue("My must expose local settings before or after sign-in", button("外观设置")?.performClick() == true)
                assertTrue(button("跟随系统")?.isSelected == true)

                val initiallyDark = Appearance.isDark(activity)
                val matching = if (initiallyDark) Appearance.Mode.DARK else Appearance.Mode.LIGHT
                for (expected in listOf(matching, Appearance.Mode.SYSTEM)) {
                    assertTrue(button(expected.label)?.performClick() == true)
                    assertEquals("The next screen must read the new mode", expected, Appearance.mode(context))
                    assertEquals(initiallyDark, Appearance.isDark(activity))
                    for (candidate in Appearance.Mode.entries) {
                        assertEquals(candidate.label, expected == candidate, button(candidate.label)?.isSelected)
                    }
                }
                activity.onBackPressedDispatcher.onBackPressed()
                assertNotNull(button("外观设置"))
            }
        } finally {
            // putString(null) also restores a fresh installation's previously absent key.
            prefs.edit().putString("mode", original).commit()
            instrumentation.runOnMainSync { opened?.finishAndRemoveTask() }
            instrumentation.waitForIdleSync()
        }
    }
}
