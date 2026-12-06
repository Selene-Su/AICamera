package com.example.ai_camera.filter.render

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.util.concurrent.atomic.AtomicReference

/**
 * Media3 supplies linear BT.709 SDR textures. Convert to encoded sRGB for the canonical LUT,
 * then decode the result back to linear BT.709. HDR is explicitly rejected before any drawing.
 * The 3D lookup is trilinear, exactly matching LutCube's B + N*(G + N*R) indexing.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class GpuLutRenderer : GlEffect {
    private val current = AtomicReference(LutCube.identity(16))
    fun setLut(lut: LutCube) { current.set(lut) }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        require(!useHdr) { "LUT preview supports SDR BT.709/sRGB only" }
        return Program(current, false)
    }

    /** Runs the same LUT kernel on encoded textures for device golden tests. */
    internal fun encodedTestProgram(): BaseGlShaderProgram = Program(current, true)

    private class Program(private val current: AtomicReference<LutCube>, private val encodedTest: Boolean) : BaseGlShaderProgram(true, 1) {
        private val program = try { GlProgram(VERTEX, FRAGMENT) }
            catch (error: GlUtil.GlException) { throw VideoFrameProcessingException(error) }
        private var textureId = 0
        private var uploaded: LutCube? = null
        private var drewFirstFrame = false
        init {
            program.setBufferAttribute("aPosition", GlUtil.getNormalizedCoordinateBounds(), 4)
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val lut = current.get()
                if (uploaded !== lut) {
                    if (textureId == 0) {
                        val names = IntArray(1)
                        GLES20.glGenTextures(1, names, 0)
                        textureId = names[0]
                        check(textureId != 0) { "LUT texture allocation failed" }
                    }
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                    val bitmap = Bitmap.createBitmap(lut.copyPixels(), lut.size, lut.size * lut.size, Bitmap.Config.ARGB_8888)
                    try { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0) } finally { bitmap.recycle() }
                    GlUtil.checkGlError()
                    uploaded = lut
                }
                program.use()
                program.setSamplerTexIdUniform("uFrame", inputTexId, 0)
                program.setSamplerTexIdUniform("uLut", textureId, 1)
                program.setFloatUniform("uSize", lut.size.toFloat())
                program.setFloatUniform("uEncoded", if (encodedTest) 1f else 0f)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
                if (!drewFirstFrame) {
                    drewFirstFrame = true
                    com.example.ai_camera.diagnostics.PipelineDiagnostics.event("gpu_lut_first_draw",
                        "renderer=${GLES20.glGetString(GLES20.GL_RENDERER)};pipeline=$COLOR_PIPELINE_REVISION;encodedTest=$encodedTest")
                }
                com.example.ai_camera.diagnostics.PipelineDiagnostics.count("gpu_lut_draws")
            } catch (error: Exception) { throw VideoFrameProcessingException(error) }
        }

        override fun release() {
            try {
                if (textureId != 0) { GlUtil.deleteTexture(textureId); textureId = 0 }
                program.delete()
            } catch (error: GlUtil.GlException) { throw VideoFrameProcessingException(error) }
            finally { super.release() }
        }
    }

    companion object {
        const val COLOR_PIPELINE_REVISION = "encoded-srgb-v1"
        private const val VERTEX = """
            attribute vec4 aPosition;
            varying vec2 vUv;
            void main() {
                gl_Position = aPosition;
                vUv = aPosition.xy * 0.5 + 0.5;
            }
        """
        private const val FRAGMENT = """
            precision highp float;
            uniform sampler2D uFrame;
            uniform sampler2D uLut;
            uniform float uSize;
            uniform float uEncoded;
            varying vec2 vUv;
            vec3 encodeSrgb(vec3 linearRgb) {
                vec3 x = clamp(linearRgb, 0.0, 1.0);
                return mix(12.92 * x, 1.055 * pow(x, vec3(1.0 / 2.4)) - 0.055,
                    step(vec3(0.0031308), x));
            }
            vec3 decodeSrgb(vec3 encodedRgb) {
                vec3 x = clamp(encodedRgb, 0.0, 1.0);
                return mix(x / 12.92, pow((x + 0.055) / 1.055, vec3(2.4)),
                    step(vec3(0.04045), x));
            }
            vec3 node(vec3 p) {
                return texture2D(uLut, vec2((p.b + 0.5) / uSize,
                    (p.r * uSize + p.g + 0.5) / (uSize * uSize))).rgb;
            }
            vec3 lookup(vec3 encodedRgb) {
                vec3 p = clamp(encodedRgb, 0.0, 1.0) * (uSize - 1.0);
                vec3 lo = floor(p);
                vec3 hi = min(lo + 1.0, vec3(uSize - 1.0));
                vec3 f = p - lo;
                vec3 a = mix(node(lo), node(vec3(lo.r, lo.g, hi.b)), f.b);
                vec3 b = mix(node(vec3(lo.r, hi.g, lo.b)), node(vec3(lo.r, hi.g, hi.b)), f.b);
                vec3 c = mix(node(vec3(hi.r, lo.g, lo.b)), node(vec3(hi.r, lo.g, hi.b)), f.b);
                vec3 d = mix(node(vec3(hi.r, hi.g, lo.b)), node(hi), f.b);
                return mix(mix(a, b, f.g), mix(c, d, f.g), f.r);
            }
            void main() {
                vec4 source = texture2D(uFrame, vUv);
                vec3 encoded = uEncoded > 0.5 ? source.rgb : encodeSrgb(source.rgb);
                // Film assets and the capture bitmap use RGB8 at both sides of the cube.
                // Match those boundaries when Media3 supplies a floating-point linear frame.
                bool film = uSize == 33.0 && uEncoded < 0.5;
                if (film) encoded = floor(encoded * 255.0 + 0.5) / 255.0;
                vec3 filtered = lookup(encoded);
                if (film) filtered = floor(filtered * 255.0 + 0.5) / 255.0;
                gl_FragColor = vec4(uEncoded > 0.5 ? filtered : decodeSrgb(filtered), source.a);
            }
        """
    }
}
