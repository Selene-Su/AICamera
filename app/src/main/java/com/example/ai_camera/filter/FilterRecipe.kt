package com.example.ai_camera.filter

/** Immutable value: every construction and copy normalizes its public inputs. */
class FilterRecipe(
    val presetId: FilterPresetId,
    intensity: Float = 1f,
    exposure: Float = 0f,
    contrast: Float = 0f,
    saturation: Float = 0f,
    temperature: Float = 0f,
    tint: Float = 0f,
    val lutAssetPath: String? = null,
    val version: Int = 1,
    useColorMatrix: Boolean = false,
    paletteX: Float = .5f,
    paletteY: Float = .5f,
) {
    val useColorMatrix = !presetId.isFilmStock && (version == LookCatalog.RECIPE_VERSION || useColorMatrix)
    val paletteX = normalizeAxis(paletteX)
    val paletteY = normalizeAxis(paletteY)
    val hasPaletteAdjustment: Boolean get() = paletteX != .5f || paletteY != .5f
    val intensity = if (version == LookCatalog.RECIPE_VERSION && presetId == FilterPresetId.NATURAL && !hasPaletteAdjustment) 0f
        else if (intensity.isFinite()) intensity.coerceIn(0f, 1f) else 0f
    val exposure = safe(exposure, -2f, 2f)
    val contrast = safe(contrast, -1f, 1f)
    val saturation = safe(saturation, -1f, 1f)
    val temperature = safe(temperature, -1f, 1f)
    val tint = safe(tint, -1f, 1f)
    val isNoOp: Boolean get() = intensity == 0f || (presetId == FilterPresetId.NATURAL && !hasPaletteAdjustment)

    fun copy(presetId: FilterPresetId = this.presetId, intensity: Float = this.intensity,
             exposure: Float = this.exposure, contrast: Float = this.contrast,
             saturation: Float = this.saturation, temperature: Float = this.temperature,
             tint: Float = this.tint, lutAssetPath: String? = this.lutAssetPath,
             version: Int = this.version, useColorMatrix: Boolean = this.useColorMatrix,
             paletteX: Float = this.paletteX, paletteY: Float = this.paletteY) = FilterRecipe(presetId, intensity,
        exposure, contrast, saturation, temperature, tint, lutAssetPath, version, useColorMatrix, paletteX, paletteY)

    override fun equals(other: Any?) = other is FilterRecipe && presetId == other.presetId &&
        intensity == other.intensity && exposure == other.exposure && contrast == other.contrast &&
        saturation == other.saturation && temperature == other.temperature && tint == other.tint &&
        lutAssetPath == other.lutAssetPath && version == other.version && useColorMatrix == other.useColorMatrix &&
        paletteX == other.paletteX && paletteY == other.paletteY
    override fun hashCode(): Int = listOf(presetId, intensity, exposure, contrast, saturation,
        temperature, tint, lutAssetPath, version, useColorMatrix, paletteX, paletteY).hashCode()
    override fun toString() = "FilterRecipe($presetId,intensity=$intensity,version=$version)"

    companion object {
        private fun normalizeAxis(value: Float) = if (value.isFinite()) value.coerceIn(0f, 1f) else .5f
        private fun safe(value: Float, min: Float, max: Float) =
            if (value.isFinite()) value.coerceIn(min, max) else 0f
    }
}
