package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import android.graphics.Paint
import android.view.View
import androidx.camera.view.PreviewView
import com.example.ai_camera.filter.FilterRecipe
import com.example.ai_camera.filter.diagnostics.FilterDiagnostics

/** Applies the recipe's sRGB color matrix to the compatible preview. */
class ColorMatrixPreviewRenderer(preview: PreviewView) : PreviewFilterRenderer {
    private var view: PreviewView? = preview
    private val paint = Paint()
    private val resolver = FilterLutResolver(LutRepository(preview.context.assets))
    private var applied: FilterRecipe? = null

    override fun apply(recipe: FilterRecipe) {
        val target = checkNotNull(view) { "Preview renderer is closed" }
        if (applied == recipe) return
        val started = System.nanoTime()
        FilterDiagnostics.event("filter_preview_apply_start", recipe, renderer = "color_matrix")
        if (recipe.isNoOp) {
            clear()
        } else if (recipe.presetId.isFilmStock && android.os.Build.VERSION.SDK_INT >= 33) {
            clear()
            target.setRenderEffect(filmEffect(resolver.resolve(recipe)))
        } else {
            if (android.os.Build.VERSION.SDK_INT >= 31) target.setRenderEffect(null)
            paint.colorFilter = SrgbMatrixFilter.colorFilter(recipe)
            target.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
            target.setLayerPaint(paint)
        }
        applied = recipe
        FilterDiagnostics.event("filter_preview_apply_end", recipe, renderer = "color_matrix",
            durationNs = System.nanoTime() - started)
    }

    override fun clear() {
        if (android.os.Build.VERSION.SDK_INT >= 31) view?.setRenderEffect(null)
        paint.colorFilter = null
        view?.setLayerType(View.LAYER_TYPE_NONE, null)
        view?.setLayerPaint(null)
        applied = null
    }

    override fun isAvailable(): Boolean = view != null

    override fun close() {
        clear()
        resolver.close()
        view = null
    }

    companion object {
        /** Two bilinear table samples interpolate B and G, then we blend adjacent R slices.
         * The buffer holds encoded sRGB nodes in exactly the CPU/Media3 cube order. */
        @androidx.annotation.RequiresApi(33)
        internal fun filmEffect(cube: LutCube): android.graphics.RenderEffect {
            val texture = Bitmap.createBitmap(cube.copyPixels(), cube.size, cube.size * cube.size, Bitmap.Config.ARGB_8888)
            val clamp = android.graphics.Shader.TileMode.CLAMP
            val table = android.graphics.BitmapShader(texture, clamp, clamp).apply {
                filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR
            }
            val shader = android.graphics.RuntimeShader("""
                uniform shader camera;
                uniform shader table;
                uniform float size;
                half4 main(float2 xy) {
                    half4 c = camera.eval(xy);
                    float3 p = clamp(float3(c.rgb) / max(float(c.a), 0.0001), 0.0, 1.0) * (size - 1.0);
                    float r = floor(p.r);
                    float2 uv = float2(p.b + 0.5, r * size + p.g + 0.5);
                    half3 lo = table.eval(uv).rgb;
                    half3 hi = table.eval(uv + float2(0.0, min(1.0, size - 1.0 - r) * size)).rgb;
                    return half4(mix(lo, hi, half(p.r - r)) * c.a, c.a);
                }
            """.trimIndent())
            shader.setFloatUniform("size", cube.size.toFloat())
            shader.setInputBuffer("table", table)
            return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "camera")
        }

        /** Same filter as the live PreviewView layer, applied to a fixed sRGB frame for preview cards. */
        fun renderOffscreen(input: Bitmap, recipe: FilterRecipe): Bitmap =
            SrgbMatrixFilter.render(input, recipe, inPlace = false)
    }
}
