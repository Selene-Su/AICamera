package com.example.ai_camera.filter.render

import android.graphics.Bitmap
import com.example.ai_camera.filter.FilterRecipe

/** Encoded-sRGB renderer shared by current-frame cards and saved derivatives. */
class CpuLutCaptureRenderer(repository: LutRepository, mixedCacheSize: Int = 8) : CaptureFilterRenderer, AutoCloseable {
    private val resolver = FilterLutResolver(repository, mixedCacheSize)
    private var rowBuffer = IntArray(0)

    @Synchronized
    override fun render(input: Bitmap, recipe: FilterRecipe): Bitmap {
        if (recipe.useColorMatrix) return SrgbMatrixFilter.render(input, recipe, inPlace = false)
        if (recipe.isNoOp) return input
        require(maxOf(input.width, input.height) <= 2560) { "LUT input exceeds capture safety bound" }
        val output = Bitmap.createBitmap(input.width, input.height, Bitmap.Config.ARGB_8888)
        try {
            renderRows(input, output, recipe)
            return output
        } catch (error: Throwable) { output.recycle(); throw error }
    }

    @Synchronized override fun renderOwned(input: Bitmap, recipe: FilterRecipe): Bitmap {
        if (recipe.useColorMatrix) return SrgbMatrixFilter.render(input, recipe, inPlace = true)
        if (recipe.isNoOp) return input
        val output = if (input.isMutable) input else checkNotNull(input.copy(Bitmap.Config.ARGB_8888, true))
        try {
            renderRows(output, output, recipe)
            return output
        } catch (error: Throwable) {
            if (output !== input) output.recycle()
            throw error
        }
    }

    private fun renderRows(input: Bitmap, output: Bitmap, recipe: FilterRecipe) {
        val lut = resolver.resolve(recipe)
        if (rowBuffer.size < input.width) rowBuffer = IntArray(input.width)
        for (y in 0 until input.height) {
            input.getPixels(rowBuffer, 0, input.width, 0, y, input.width, 1)
            for (x in 0 until input.width) rowBuffer[x] = lut.sample(rowBuffer[x])
            output.setPixels(rowBuffer, 0, input.width, 0, y, input.width, 1)
        }
    }

    @Synchronized override fun close() {
        rowBuffer = IntArray(0)
        resolver.close()
    }
}
