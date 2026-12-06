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
 * The manual palette grades the full-strength preset before the strength mix.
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
    const val FILM_RENDERER = "camera-b-rgb8-33-v1"
    val sunnyFilms = listOf(
        film(FilterPresetId.PROVIA_100F, "t3-fuji-provia-100f", "晴空", .75f, "clean"),
        film(FilterPresetId.EKTAR_100, "t3-kodak-ektar-100", "明艳", .70f, "vivid"),
        film(FilterPresetId.GOLD_200, "t3-kodak-gold-200", "金色日光", .70f, "warm"),
        film(FilterPresetId.PRO_400H, "t3-fuji-pro-400h", "日系清新", .75f, "portrait"),
        film(FilterPresetId.VELVIA_50, "t3-fuji-velvia-50", "浓彩风光", .55f, "landscape"),
        film(FilterPresetId.KODACHROME_64, "t3-kodak-kodachrome-64", "经典纪实", .65f, "street"),
    )
    private fun film(preset: FilterPresetId, id: String, name: String, strength: Float, family: String) =
        LookDefinition(id, name, family, listOf("sunlight"), "color",
            FilterRecipe(preset, strength, lutAssetPath = "camera-b/assets/luts/$id.rgb", version = RECIPE_VERSION))

    val allLooks = looks + sunnyFilms + listOf(
        LookDefinition("negative_film", "负片", "film", listOf("portrait"), "skin",
            FilterCatalog.recipe(FilterPresetId.NEGATIVE_FILM, .70f).copy(version = RECIPE_VERSION)),
        LookDefinition("muted_natural", "自然", "natural", listOf("daylight"), "color",
            FilterCatalog.recipe(FilterPresetId.MUTED_NATURAL, .70f).copy(version = RECIPE_VERSION)),
    )
    private val byPreset = allLooks.associateBy { it.presetId }
    val availablePresets = allLooks.map { it.presetId }
    val presets = looks.map { it.presetId }

    fun definition(id: FilterPresetId): LookDefinition = byPreset.getValue(id)
    fun find(lookId: String): LookDefinition? = allLooks.firstOrNull { it.lookId == lookId }

    fun recipe(id: FilterPresetId, strength: Float = definition(id).defaultStrength,
               paletteX: Float = .5f, paletteY: Float = .5f): FilterRecipe =
        definition(id).template.copy(intensity = strength, paletteX = paletteX, paletteY = paletteY)
}
