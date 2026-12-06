package com.example.ai_camera.filter

enum class FilterPresetId {
    // The on-device preference head stores these indexes. Append new looks.
    NATURAL, CLEAR, WARM_LIGHT, SOFT_PORTRAIT, VIVID_LANDSCAPE, SOFT_FILM, MONO,
    POSITIVE_FILM, NEGATIVE_FILM, MUTED_NATURAL,
    PROVIA_100F, EKTAR_100, GOLD_200, PRO_400H, VELVIA_50, KODACHROME_64;

    val isFilmStock get() = ordinal > MUTED_NATURAL.ordinal

    companion object {
        fun fromLegacy(value: String): FilterPresetId = when (value) {
            "NONE" -> NATURAL
            "WARM" -> WARM_LIGHT
            else -> entries.firstOrNull { it.name == value } ?: NATURAL
        }
    }
}
