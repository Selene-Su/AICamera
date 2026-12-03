package com.example.ai_camera.ai.runtime

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.example.ai_camera.BuildConfig

/**
 * A temporary, camera-free foreground for device compatibility tests. HyperOS can freeze
 * even instrumentation workers after a few seconds in the background. This page is
 * unexported in Release and has no entry in the ordinary camera UI.
 */
class RuntimeBenchmarkActivity : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG && BuildConfig.BUILD_TYPE != "benchmark") { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        val padding = (resources.displayMetrics.density * 28).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(Color.rgb(18, 21, 24))
        }
        layout.addView(TextView(this).apply {
            text = "AICamera 兼容性测试"
            textSize = 23f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        layout.addView(ProgressBar(this), LinearLayout.LayoutParams(padding * 2, padding * 2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = padding
            bottomMargin = padding
        })
        layout.addView(TextView(this).apply {
            text = "正在检查设备兼容性，请保留此页。\n无需取景，结束后自动返回。"
            textSize = 15f
            setTextColor(Color.rgb(187, 195, 199))
            gravity = Gravity.CENTER
            setLineSpacing(8f, 1f)
        }, LinearLayout.LayoutParams(-1, -2))
        setContentView(layout)
    }
}
