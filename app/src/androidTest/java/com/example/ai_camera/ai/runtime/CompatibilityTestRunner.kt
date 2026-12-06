package com.example.ai_camera.ai.runtime

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.test.InstrumentationTestRunner

/** One foreground lifetime covers every selected test class, including long fixed-input stress. */
@Suppress("DEPRECATION")
class CompatibilityTestRunner : InstrumentationTestRunner() {
    @Volatile private var foreground: Activity? = null
    @Volatile private var foregroundResumed = false
    internal val foregroundActivity: Activity get() = checkNotNull(foreground)
    internal var replayArguments = Bundle()
        private set

    override fun onCreate(arguments: Bundle?) {
        replayArguments = if (arguments == null) Bundle() else Bundle(arguments)
        super.onCreate(arguments)
    }

    override fun onStart() {
        try {
            // The host run-device-tests.sh launches the page with normal ADB shell authority.
            // Do not initialize UiAutomation here: vendor background freezing may suspend the
            // process while the accessibility connection is being established.
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (!foregroundResumed && SystemClock.uptimeMillis() < deadline) Thread.sleep(50)
            check(foregroundResumed) { "Compatibility activity did not resume; use scripts/run-device-tests.sh" }
        } catch (failure: Exception) {
            finish(Activity.RESULT_CANCELED, Bundle().apply {
                putString("shortMsg", "Compatibility foreground failed: ${failure.message}")
            })
            return
        }
        super.onStart()
    }

    override fun callActivityOnCreate(activity: Activity, icicle: Bundle?) {
        super.callActivityOnCreate(activity, icicle)
        if (activity is RuntimeBenchmarkActivity) foreground = activity
    }

    override fun callActivityOnResume(activity: Activity) {
        super.callActivityOnResume(activity)
        if (activity is RuntimeBenchmarkActivity) foregroundResumed = true
    }

    override fun finish(resultCode: Int, results: Bundle?) {
        foreground?.let { activity ->
            runOnMainSync { if (!activity.isFinishing) activity.finishAndRemoveTask() }
        }
        foreground = null
        super.finish(resultCode, results)
    }
}
