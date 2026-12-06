package com.example.ai_camera.ui

import com.example.ai_camera.R
import com.example.ai_camera.filter.FilterPresetId

/** Resource mapping stays in the UI; the rule system contains no display strings. */
internal fun FilterPresetId.titleResource(): Int = when (this) {
    FilterPresetId.PROVIA_100F -> R.string.filter_provia_100f
    FilterPresetId.EKTAR_100 -> R.string.filter_ektar_100
    FilterPresetId.GOLD_200 -> R.string.filter_gold_200
    FilterPresetId.PRO_400H -> R.string.filter_pro_400h
    FilterPresetId.VELVIA_50 -> R.string.filter_velvia_50
    FilterPresetId.KODACHROME_64 -> R.string.filter_kodachrome_64
    FilterPresetId.NATURAL -> R.string.filter_natural
    FilterPresetId.CLEAR -> R.string.filter_clear
    FilterPresetId.WARM_LIGHT -> R.string.filter_warm_light
    FilterPresetId.SOFT_PORTRAIT -> R.string.filter_soft_portrait
    FilterPresetId.VIVID_LANDSCAPE -> R.string.filter_vivid_landscape
    FilterPresetId.SOFT_FILM -> R.string.filter_soft_film
    FilterPresetId.MONO -> R.string.filter_mono
    FilterPresetId.POSITIVE_FILM -> R.string.filter_positive
    FilterPresetId.NEGATIVE_FILM -> R.string.filter_negative
    FilterPresetId.MUTED_NATURAL -> R.string.filter_muted_natural
}

internal fun filterReasonResource(code: String): Int = when (code) {
    "ADAPTIVE_LUT_PRIOR" -> R.string.filter_reason_adaptive_lut_prior
    "LOCAL_PREFERENCE" -> R.string.filter_reason_local_preference
    "PREFERENCE_WARMUP" -> R.string.filter_reason_preference_warmup
    "MODEL_UNAVAILABLE" -> R.string.filter_reason_model_unavailable
    "UNRELIABLE" -> R.string.filter_reason_unreliable
    "CLEAR_BASELINE" -> R.string.filter_reason_clear
    "COOL_LIGHT" -> R.string.filter_reason_cool
    "PORTRAIT_HIGHLIGHTS" -> R.string.filter_reason_portrait
    "LANDSCAPE_LOW_SATURATION" -> R.string.filter_reason_landscape
    "FILM_CANDIDATE" -> R.string.filter_reason_film
    "MONO_CANDIDATE" -> R.string.filter_reason_mono
    else -> R.string.filter_reason_natural
}
