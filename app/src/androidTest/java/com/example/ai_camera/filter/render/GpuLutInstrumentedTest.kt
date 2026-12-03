package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.SystemClock
import android.os.Build
import android.test.InstrumentationTestCase
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import com.example.ai_camera.filter.FilterCatalog
import com.example.ai_camera.filter.FilterPresetId
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Offscreen real-device GPU checks; no camera, screen unlock, or scene staging is needed. */
@Suppress("DEPRECATION")
@androidx.annotation.OptIn(UnstableApi::class)
class GpuLutInstrumentedTest : InstrumentationTestCase() {
    fun testCanonicalLutAndSrgbTransferExecuteOnGpu() {
        val context = instrumentation.targetContext
        val compatibility = context.getSharedPreferences("gpu_lut_compatibility", 0)
        check(compatibility.edit().putBoolean("passed", false).remove("verifiedFingerprint").commit())
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE), 0, configs, 0, 1, count, 0))
        check(count[0] > 0)
        val config = checkNotNull(configs[0])
        val eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, config,
            intArrayOf(EGL14.EGL_WIDTH, 64, EGL14.EGL_HEIGHT, 64, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, eglContext))
        val report = JSONObject().put("test", "offscreen LUT and sRGB transfer")
            .put("renderer", GLES20.glGetString(GLES20.GL_RENDERER))
            .put("vendor", GLES20.glGetString(GLES20.GL_VENDOR))
            .put("glVersion", GLES20.glGetString(GLES20.GL_VERSION))
            .put("fingerprint", Build.FINGERPRINT)
            .put("pipelineRevision", GpuLutRenderer.COLOR_PIPELINE_REVISION)
            .put("scope", "64x64 deterministic color chart; synchronized GPU draw, not camera FPS or scene quality")
        val started = SystemClock.elapsedRealtime()
        val resolver = FilterLutResolver(LutRepository(context.assets))
        var inputTexture = 0
        var outputTexture = 0
        var fbo = 0
        var floatTexture = 0
        var floatFbo = 0
        var verifiedManifestHash: String? = null
        var encoded: BaseGlShaderProgram? = null
        var linear: BaseGlShaderProgram? = null
        try {
            val colors = IntArray(64 * 64) { i ->
                if (i < 256) -0x1000000 or (i shl 16) or (i shl 8) or i
                else -0x1000000 or (((i * 47) and 255) shl 16) or (((i * 23 + i / 7) and 255) shl 8) or ((i * 17 + i / 13) and 255)
            }
            val bitmap = Bitmap.createBitmap(colors, 64, 64, Bitmap.Config.ARGB_8888)
            try { inputTexture = GlUtil.createTexture(bitmap) } finally { bitmap.recycle() }
            outputTexture = GlUtil.createTexture(64, 64, false)
            fbo = GlUtil.createFboForTexture(outputTexture)
            val effect = GpuLutRenderer()
            encoded = effect.encodedTestProgram()
            linear = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
            // Verify the production shader can draw into its real RGBA16F intermediate target.
            floatTexture = GlUtil.createTexture(64, 64, true)
            floatFbo = GlUtil.createFboForTexture(floatTexture)
            GlUtil.focusFramebufferUsingCurrentContext(floatFbo, 64, 64)
            assertEquals(GLES20.GL_FRAMEBUFFER_COMPLETE, GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER))
            linear.drawFrame(inputTexture, 0L)
            GLES20.glFinish()
            GlUtil.checkGlError()
            report.put("productionFloat16FramebufferComplete", true)
            val cases = JSONArray()
            val bytes = ByteBuffer.allocateDirect(64 * 64 * 4)
            var overallEncodedError = 0
            var overallLinearError = 0
            val gpuDurations = mutableListOf<Double>()
            val cpuDurations = mutableListOf<Double>()
            for (preset in FilterPresetId.entries) for (intensity in listOf(0f, .65f, 1f)) {
                val lut = resolver.resolve(FilterCatalog.recipe(preset, intensity))
                effect.setLut(lut)
                GlUtil.focusFramebufferUsingCurrentContext(fbo, 64, 64)
                encoded.drawFrame(inputTexture, 0L)
                GLES20.glFinish()
                bytes.rewind()
                GLES20.glReadPixels(0, 0, 64, 64, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
                GlUtil.checkGlError()
                var encodedError = 0
                for (i in colors.indices) {
                    val expected = lut.sample(colors[i])
                    for (channel in 0..2) encodedError = maxOf(encodedError,
                        abs((bytes.get(i * 4 + channel).toInt() and 255) - ((expected ushr (16 - channel * 8)) and 255)))
                }
                GlUtil.focusFramebufferUsingCurrentContext(fbo, 64, 64)
                linear.drawFrame(inputTexture, 0L)
                GLES20.glFinish()
                bytes.rewind()
                GLES20.glReadPixels(0, 0, 64, 64, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
                GlUtil.checkGlError()
                var linearError = 0
                for (i in colors.indices) {
                    var encodedColor = -0x1000000
                    for (channel in 0..2) {
                        val raw = (colors[i] ushr (16 - channel * 8)) and 255
                        encodedColor = encodedColor or ((encode(raw / 255.0) * 255.0).roundToInt().coerceIn(0,255) shl (16 - channel * 8))
                    }
                    val filtered = lut.sample(encodedColor)
                    for (channel in 0..2) {
                        val expected = (decode(((filtered ushr (16 - channel * 8)) and 255) / 255.0) * 255.0).roundToInt()
                        linearError = maxOf(linearError, abs((bytes.get(i * 4 + channel).toInt() and 255) - expected))
                    }
                }
                cases.put(JSONObject().put("preset", preset.name).put("intensity", intensity)
                    .put("maxEncodedChannelError", encodedError).put("maxLinearChannelError", linearError))
                overallEncodedError = maxOf(overallEncodedError, encodedError)
                overallLinearError = maxOf(overallLinearError, linearError)
                repeat(6) { iteration ->
                    val gpuStart = System.nanoTime()
                    encoded.drawFrame(inputTexture, iteration.toLong())
                    GLES20.glFinish()
                    if (iteration > 0) gpuDurations += (System.nanoTime() - gpuStart) / 1_000_000.0
                    val cpuStart = System.nanoTime()
                    var checksum = 0
                    colors.forEach { checksum = checksum xor lut.sample(it) }
                    if (iteration > 0) cpuDurations += (System.nanoTime() - cpuStart) / 1_000_000.0
                    report.put("cpuChecksum", checksum)
                }
            }
            report.put("cases", cases).put("maxEncodedChannelError", overallEncodedError)
                .put("maxLinearChannelError", overallLinearError)
                .put("gpuSynchronizedP50Ms", percentile(gpuDurations, .5))
                .put("gpuSynchronizedP95Ms", percentile(gpuDurations, .95))
                .put("cpuP50Ms", percentile(cpuDurations, .5)).put("cpuP95Ms", percentile(cpuDurations, .95))
                .put("elapsedMs", SystemClock.elapsedRealtime() - started)
                .put("passed", overallEncodedError <= 2 && overallLinearError <= 4)
            File(context.filesDir, "gpu-lut-compatibility.json").writeText(report.toString(2))
            android.util.Log.i("GpuLutEvidence", report.toString())
            assertTrue("GPU LUT parity exceeds 2/255: $overallEncodedError", overallEncodedError <= 2)
            assertTrue("Linear/encoded transfer exceeds 4/255: $overallLinearError", overallLinearError <= 4)
            try { effect.toGlShaderProgram(context, true); fail("HDR must be rejected") } catch (_: IllegalArgumentException) { }
            verifiedManifestHash = java.security.MessageDigest.getInstance("SHA-256").digest(
                context.assets.open("filters/filter_catalog.json").use { it.readBytes() })
                .joinToString("") { "%02x".format(it.toInt() and 255) }

        } finally {
            encoded?.release(); linear?.release()
            resolver.close()
            if (floatFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(floatFbo), 0)
            if (floatTexture != 0) GlUtil.deleteTexture(floatTexture)
            if (fbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            if (inputTexture != 0) GlUtil.deleteTexture(inputTexture)
            if (outputTexture != 0) GlUtil.deleteTexture(outputTexture)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglTerminate(display)
        }
        // Only commit after GL/resource cleanup also succeeded: any failed test leaves passed=false.
        check(compatibility.edit().putString("verifiedFingerprint", Build.FINGERPRINT)
            .putString("pipelineRevision", GpuLutRenderer.COLOR_PIPELINE_REVISION)
            .putString("lutCatalogSha256", checkNotNull(verifiedManifestHash)).putBoolean("passed", true).commit())
    }

    private fun encode(x: Double) = if (x <= .0031308) x * 12.92 else 1.055 * x.pow(1.0 / 2.4) - .055
    private fun decode(x: Double) = if (x <= .04045) x / 12.92 else ((x + .055) / 1.055).pow(2.4)
    private fun percentile(values: List<Double>, q: Double): Double = values.sorted()[(values.size * q).toInt().coerceAtMost(values.lastIndex)]
}
