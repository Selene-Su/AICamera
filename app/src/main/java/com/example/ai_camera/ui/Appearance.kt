package com.example.ai_camera.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import com.example.ai_camera.R

/** An install-wide preference, available before sign-in and when the team service is offline. */
object Appearance {
    enum class Mode(val label: String) {
        DARK("深色"), LIGHT("浅色"), SYSTEM("跟随系统")
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun mode(context: Context): Mode {
        val stored = preferences(context).getString("mode", null)
        return Mode.entries.firstOrNull { it.name == stored } ?: Mode.SYSTEM
    }

    fun setMode(context: Context, mode: Mode) {
        preferences(context).edit().putString("mode", mode.name).apply()
    }

    fun isDark(context: Context): Boolean = when (mode(context)) {
        Mode.DARK -> true
        Mode.LIGHT -> false
        Mode.SYSTEM -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    fun navigationColor(context: Context): Int = if (isDark(context)) 0xff101010.toInt() else Color.WHITE

    /** Call before onCreate so widgets, standard dialogs and system chrome inherit the same palette. */
    fun applyTheme(activity: Activity) {
        activity.setTheme(if (isDark(activity)) R.style.CameraAppearanceDark else R.style.CameraAppearanceLight)
    }

    fun choose(activity: Activity, changed: () -> Unit) {
        val current = mode(activity)
        val choices = Mode.entries
        AlertDialog.Builder(activity)
            .setTitle("主题外观")
            .setSingleChoiceItems(choices.map { it.label }.toTypedArray(), choices.indexOf(current)) { dialog, which ->
                dialog.dismiss()
                if (current != choices[which]) {
                    setMode(activity, choices[which])
                    changed()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
