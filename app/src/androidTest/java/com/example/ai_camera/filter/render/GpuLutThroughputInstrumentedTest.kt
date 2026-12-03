package com.example.ai_camera.filter.render

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import com.example.ai_camera.ai.runtime.RuntimeStatistics
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Actual frame-sized pixel work, separate from the 21-case precision test and all CNN tests. */
@Suppress("DEPRECATION")
@androidx.annotation.OptIn(UnstableApi::class)
class GpuLutThroughputInstrumentedTest : InstrumentationTestCase() {
    @Volatile private var checksumSink = 0

    fun testProductionRgba16fShaderAgainstCpuAtFrameSizes() {
        val context = instrumentation.targetContext
        val preferences = context.getSharedPreferences("gpu_lut_compatibility", Context.MODE_PRIVATE)
        check(preferences.edit().putBoolean("throughputPassed", false).commit())
        val before = conditions(context)
        val started = SystemClock.elapsedRealtime()
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE), 0, configs, 0, 1, count, 0))
        check(count[0] > 0)
        val config = checkNotNull(configs[0])
        val glContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, glContext))
        val report = JSONObject().put("scope", "Frame-sized pixel-kernel comparison only; not CameraX latency, FPS, camera transfer cost, JPEG cost, energy or scene quality")
            .put("gpuWork", "Production linear-BT709 to encoded-sRGB LUT to linear-BT709 shader; RGBA16F output; glFinish per sample; preuploaded texture")
            .put("cpuWork", "Canonical encoded-sRGB LutCube.sample for every pixel, checksum retained; excludes bitmap/JPEG IO and sRGB transfer conversions")
            .put("warmupRunsPerSize", 5).put("timedRunsPerSize", 30)
            .put("renderer", GLES20.glGetString(GLES20.GL_RENDERER))
            .put("glVersion", GLES20.glGetString(GLES20.GL_VERSION))
            .put("fingerprint", Build.FINGERPRINT).put("pipelineRevision", GpuLutRenderer.COLOR_PIPELINE_REVISION)
            .put("conditionsBefore", before)
        val cases = JSONArray()
        val resolver = FilterLutResolver(LutRepository(context.assets))
        var production: BaseGlShaderProgram? = null
        var peakPssKb = pssKb()
        var allFaster = true
        try {
            val lut = resolver.resolve(FilterCatalog.recipe(FilterPresetId.VIVID_LANDSCAPE, .65f))
            val effect = GpuLutRenderer().apply { setLut(lut) }
            val program = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
            production = program
            for ((width, height) in listOf(640 to 480, 1280 to 960)) {
                var input = 0; var output = 0; var fbo = 0
                try {
                    val colors = IntArray(width * height) { i ->
                        val x = i % width; val y = i / width
                        -0x1000000 or (((x * 255 / (width - 1)) and 255) shl 16) or
                            (((y * 255 / (height - 1)) and 255) shl 8) or ((x * 17 + y * 23) and 255)
                    }
                    val bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
                    try { input = GlUtil.createTexture(bitmap) } finally { bitmap.recycle() }
                    output = GlUtil.createTexture(width, height, true)
                    fbo = GlUtil.createFboForTexture(output)
                    GlUtil.focusFramebufferUsingCurrentContext(fbo, width, height)
                    assertEquals(GLES20.GL_FRAMEBUFFER_COMPLETE, GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER))
                    fun gpu(): Double {
                        val start = SystemClock.elapsedRealtimeNanos()
                        program.drawFrame(input, 0L)
                        GLES20.glFinish()
                        GlUtil.checkGlError()
                        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                    }
                    fun cpu(): Double {
                        val start = SystemClock.elapsedRealtimeNanos()
                        var checksum = 0
                        for (color in colors) checksum = checksum * 31 + lut.sample(color)
                        checksumSink = checksum
                        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                    }
                    repeat(5) { gpu(); cpu() }
                    val gpuTimes = mutableListOf<Double>()
                    val cpuTimes = mutableListOf<Double>()
                    repeat(30) { iteration ->
                        gpuTimes += gpu(); cpuTimes += cpu()
                        if (iteration % 5 == 0) peakPssKb = maxOf(peakPssKb, pssKb())
                    }
                    val gpuP50 = RuntimeStatistics.percentile(gpuTimes, .5)
                    val gpuP95 = RuntimeStatistics.percentile(gpuTimes, .95)
                    val cpuP50 = RuntimeStatistics.percentile(cpuTimes, .5)
                    val cpuP95 = RuntimeStatistics.percentile(cpuTimes, .95)
                    val faster = gpuP50 < cpuP50 * .95 && gpuP95 <= cpuP95
                    allFaster = allFaster && faster
                    cases.put(JSONObject().put("width", width).put("height", height).put("pixels", width * height)
                        .put("gpuP50Ms", gpuP50).put("gpuP95Ms", gpuP95).put("cpuP50Ms", cpuP50).put("cpuP95Ms", cpuP95)
                        .put("medianSpeedup", cpuP50 / gpuP50).put("gpuFaster", faster)
                        .put("cpuChecksum", checksumSink).put("gpuSamplesMs", JSONArray(gpuTimes)).put("cpuSamplesMs", JSONArray(cpuTimes)))
                } finally {
                    if (fbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
                    if (input != 0) GlUtil.deleteTexture(input)
                    if (output != 0) GlUtil.deleteTexture(output)
                }
            }
            report.put("cases", cases).put("gpuFasterAtBothSizes", allFaster)
                .put("sampledProcessPeakPssKb", peakPssKb).put("conditionsAfter", conditions(context))
                .put("elapsedMs", SystemClock.elapsedRealtime() - started)
        } finally {
            production?.release(); resolver.close()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, glContext); EGL14.eglTerminate(display)
        }
        report.put("completed", true)
        File(context.filesDir, "gpu-lut-throughput-v040.json").writeText(report.toString(2))
        check(preferences.edit().putBoolean("throughputPassed", allFaster)
            .putString("throughputFingerprint", Build.FINGERPRINT)
            .putString("throughputPipelineRevision", GpuLutRenderer.COLOR_PIPELINE_REVISION).commit())
        assertTrue("GPU did not beat CPU P50 by 5% and CPU P95 at both sizes; keep the base renderer", allFaster)
    }

    private fun pssKb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
    private fun conditions(context: Context): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return JSONObject().put("processPssKb", pssKb())
            .put("batteryTemperatureC", battery?.getIntExtra("temperature", 0)?.div(10f))
            .put("batteryLevel", battery?.getIntExtra("level", -1))
            .put("batteryPlugged", battery?.getIntExtra("plugged", -1))
            .put("thermalStatus", if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else JSONObject.NULL)
    }
}
