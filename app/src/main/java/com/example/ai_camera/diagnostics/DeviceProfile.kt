package com.example.ai_camera.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import com.example.ai_camera.ai.YoloObjectDetector
import com.example.ai_camera.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Captures a point-in-time profile. Call off the main and camera analysis threads. */
object DeviceProfile {
    private const val UNKNOWN = "待测或不可用"

    /**
     * [session] is a caller-owned snapshot of the *bound* use cases; it is never inferred from
     * supported maxima. Include cameraId when available to query Camera2 characteristics.
     * The caller must not mutate it while this method runs.
     */
    fun write(context: Context, session: JSONObject = JSONObject()): File {
        val app = context.applicationContext
        val packageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        val memory = ActivityManager.MemoryInfo().also {
            (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
        }
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val display = @Suppress("DEPRECATION")
        (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        val sessionSnapshot = JSONObject(session.toString())
        listOf("cameraId", "previewSize", "analysisSize", "captureSize", "format", "cropRect",
            "rotation", "mirrored", "zoomRange", "previewImplementation", "mode").forEach {
            if (!sessionSnapshot.has(it)) sessionSnapshot.put(it, UNKNOWN)
        }
        val cameraId = session.optString("cameraId", "")
        val camera = cameraDetails(app, cameraId)
        val profile = JSONObject()
            .put("schemaVersion", 1)
            .put("capturedAtUtc", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.format(java.util.Date()))
            .put("device", JSONObject()
                .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                .put("socModel", if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else UNKNOWN)
                .put("androidVersion", Build.VERSION.RELEASE).put("sdkInt", Build.VERSION.SDK_INT)
                .put("firmware", Build.DISPLAY).put("abis", JSONArray(Build.SUPPORTED_ABIS.toList())))
            .put("build", JSONObject().put("applicationId", app.packageName)
                .put("versionName", packageInfo.versionName ?: UNKNOWN)
                .put("debuggable", app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
                .put("sourceRevision", UNKNOWN)
                .put("sourceSnapshotSha256", BuildConfig.SOURCE_SNAPSHOT_SHA256)
                .put("buildType", BuildConfig.BUILD_TYPE)
                .put("modelAsset", YoloObjectDetector.MODEL_ASSET)
                .put("modelSha256", assetSha256(app, YoloObjectDetector.MODEL_ASSET))
                .put("runtimeVersions", JSONObject().put("cameraX", BuildConfig.CAMERAX_VERSION)
                    .put("mediaPipeTasksVision", BuildConfig.MEDIAPIPE_VERSION)))
            .put("session", sessionSnapshot)
            .put("cameraCharacteristics", camera)
            .put("runtime", JSONObject().put("displayRefreshRateHz", display.refreshRate.toDouble())
                .put("screenBrightnessSetting", try {
                    Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
                } catch (_: Exception) { UNKNOWN })
                .put("batteryPercent", battery?.let {
                    val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) 100.0 * level / scale else UNKNOWN
                } ?: UNKNOWN)
                .put("batteryStatus", battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: UNKNOWN)
                .put("batteryPlugged", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: UNKNOWN)
                .put("batteryTemperatureTenthsC", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: UNKNOWN)
                .put("powerSaveMode", power.isPowerSaveMode)
                .put("thermalStatus", if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else UNKNOWN)
                .put("availableMemoryBytes", memory.availMem).put("totalMemoryBytes", memory.totalMem)
                .put("lowMemory", memory.lowMemory))
            .put("backend", JSONObject().put("selectedDetectorRuntime", sessionSnapshot.optString("detectorBackend", UNKNOWN))
                .put("actualPartitionsAndFallback", UNKNOWN).put("compilationCache", UNKNOWN))
        val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "diagnostics")
        check(dir.exists() || dir.mkdirs()) { "Cannot create diagnostics directory" }
        val target = File(dir, "device_profile.json")
        val temporary = File(dir, "device_profile.json.tmp")
        temporary.writeText(profile.toString(2), Charsets.UTF_8)
        check(temporary.renameTo(target)) { "Cannot publish device profile" }
        return target
    }

    private fun assetSha256(context: Context, name: String): String = try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open(name).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    } catch (_: Exception) { UNKNOWN }

    private fun cameraDetails(context: Context, cameraId: String): JSONObject {
        if (cameraId.isBlank()) return JSONObject().put("status", "cameraId 待测")
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val characteristics = manager.getCameraCharacteristics(cameraId)
            val source = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
            JSONObject().put("cameraId", cameraId)
                .put("timestampSource", when (source) {
                    CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> "REALTIME"
                    CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN -> "UNKNOWN"
                    else -> UNKNOWN
                })
                .put("physicalCameraIds", if (Build.VERSION.SDK_INT >= 28) JSONArray(characteristics.physicalCameraIds.toList()) else UNKNOWN)
                .put("sensorOrientationDegrees", characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: UNKNOWN)
                .put("hardwareLevel", characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ?: UNKNOWN)
        } catch (error: Exception) {
            JSONObject().put("status", "不可用").put("reason", error.javaClass.simpleName)
        }
    }
}
