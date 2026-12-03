package com.example.ai_camera.filter

/** A catalog entry describes one executable SDR look. The template freezes all five matrix parameters. */
data class LookDefinition(
    val lookId: String,
    val displayName: String,
    val family: String,
    val scenes: List<String>,
    val qualityPolicy: String,
    internal val template: FilterRecipe,
) {
    val presetId get() = template.presetId
    val defaultStrength get() = template.intensity
}

/** Version 2 always executes a single Android ColorMatrix in encoded sRGB.
 * Strength interpolates identity and the full affine matrix, then RGB is clipped once to [0,255].
 * A strength of zero and the original look bypass the operation.
 */
object LookCatalog {
    const val RECIPE_VERSION = 2
    const val RENDERER_VERSION = "android-srgb-matrix-v2"

    val looks = listOf(
        LookDefinition("original", "原色", "original", listOf("all"), "identity",
            FilterRecipe(FilterPresetId.NATURAL, 0f, version = RECIPE_VERSION)),
        LookDefinition("natural_clean", "自然清透", "clean", listOf("daylight", "architecture"), "color",
            FilterRecipe(FilterPresetId.CLEAR, .70f, contrast = .08f, saturation = .08f, version = RECIPE_VERSION)),
        LookDefinition("warm_soft", "暖调柔和", "warm", listOf("indoor", "food"), "color",
            FilterRecipe(FilterPresetId.WARM_LIGHT, .70f, contrast = -.06f, saturation = -.03f, temperature = .24f, version = RECIPE_VERSION)),
        LookDefinition("soft_portrait", "柔光人像", "portrait", listOf("portrait"), "skin",
            FilterRecipe(FilterPresetId.SOFT_PORTRAIT, .70f, exposure = .10f, contrast = -.13f, saturation = -.06f, temperature = .04f, version = RECIPE_VERSION)),
        LookDefinition("soft_film", "柔和胶片", "film", listOf("street", "daylight"), "color",
            FilterRecipe(FilterPresetId.SOFT_FILM, .80f, contrast = -.19f, saturation = -.22f, temperature = .05f, tint = .015f, version = RECIPE_VERSION)),
        LookDefinition("vivid_landscape", "鲜明风景", "vivid", listOf("landscape"), "color",
            FilterRecipe(FilterPresetId.VIVID_LANDSCAPE, .72f, contrast = .12f, saturation = .22f, version = RECIPE_VERSION)),
        LookDefinition("mono_classic", "层次黑白", "mono", listOf("street", "night", "portrait"), "luminance",
            FilterRecipe(FilterPresetId.MONO, 1f, contrast = .04f, saturation = -1f, version = RECIPE_VERSION)),
    )
    private val byPreset = looks.associateBy { it.presetId }
    val presets = looks.map { it.presetId }

    fun definition(id: FilterPresetId): LookDefinition = byPreset.getValue(id)
    fun find(lookId: String): LookDefinition? = looks.firstOrNull { it.lookId == lookId }

    fun recipe(id: FilterPresetId, strength: Float = definition(id).defaultStrength): FilterRecipe =
        definition(id).template.copy(intensity = if (id == FilterPresetId.NATURAL) 0f else strength)
}
