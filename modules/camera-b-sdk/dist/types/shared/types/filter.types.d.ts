export type PresetId = 'standard' | 'rose_gold' | 'amber' | 'gold' | 'cool' | 'neutral';
export interface FilterConfig {
    presetId: PresetId;
    /** Optional reviewed library asset. When absent, use the original six-preset contract. */
    lookId?: string;
    paletteX: number;
    paletteY: number;
    intensity: number;
}
export interface FilterCandidate {
    presetId: PresetId;
    /** Catalog identity, including external LUTs. presetId remains the compatible recipe base. */
    lookId?: string;
    score: number;
    reason: string;
    defaultFilterConfig: FilterConfig;
    diagnostics?: FilterDiagnostics;
}
export type FilterPreference = 'balanced' | 'warm' | 'cool' | 'vivid';
export type FilterScene = 'portrait' | 'night' | 'warm-light' | 'high-contrast' | 'landscape' | 'everyday' | 'green-dominant' | 'blue-cyan-dominant';
/** Rates are alpha-weighted fractions of visible pixels. Colour distances are normalized to [0,1]. */
export interface FilterTrialMetrics {
    highlightClip: number;
    shadowClip: number;
    channelClip: number;
    oversaturation: number;
    newHighlightClip: number;
    newShadowClip: number;
    newChannelClip: number;
    newOversaturation: number;
    dynamicRangeLoss: number;
    brightnessDelta?: number;
    luminanceSpanDelta?: number;
    midtoneSpanDelta?: number;
    darkFloorLift?: number | null;
    darkLowChromaArea?: number;
    darkLowChromaCastGain?: number | null;
    colourChange: number;
    warmthDelta: number;
    saturationDelta: number;
    dominantShift: number;
    dominantColorShifts: {
        sourceColor: string;
        outputColor: string;
        share: number;
        shift: number;
    }[];
    regionShifts: {
        subject: number | null;
        background: number | null;
    };
    skinStatus: 'measured' | 'insufficient' | 'not-applicable';
    skinSamples: number;
    skinShift: number | null;
    skinRisk: number | null;
}
export interface FilterDiagnostics extends FilterTrialMetrics {
    scene: FilterScene;
    sceneLabel: string;
    sceneReason: string;
    matchScore: number;
    sceneScore: number;
    qualityScore: number;
    qualityLabel: string;
    baseScore: number;
    preference: FilterPreference;
    preferenceAdjustment: number;
    baseReason: string;
    effectScore?: number;
    styleCategory?: string;
    riskPenalty?: number;
    aesthetic?: {
        score: number;
        baseline: number;
        neutralCast: number;
        natural: boolean;
    };
}
/** Original single-zone preset contract. Custom presets using this shape keep their encoded-sRGB transform. */
export interface BaseColorParameters {
    temperature: number;
    tint: number;
    contrast: number;
    saturation: number;
    shadows: number;
    highlights: number;
}
export interface ToneParameters {
    exposureEV: number;
    contrast: number;
    shadowEV: number;
    highlightEV: number;
}
export interface FilterPreset {
    presetId: PresetId;
    name: string;
    englishName: string;
    description: string;
    swatch: string;
    swatchLight: string;
    base: BaseColorParameters;
    defaultFilterConfig: FilterConfig;
    /** Authored matching profile in feature order: brightness, saturation, contrast, warmth (signed), green bias (signed). */
    profile: [number, number, number, number, number];
    subjects: string[];
    recommendedScenes: string[];
    reasonTemplate: string;
}
/** Authoring inputs for the photographic engine. No manually duplicated single-zone settings. */
export interface PhotographicRecipe extends Omit<FilterPreset, 'base'> {
    base: ToneParameters;
    style: {
        /** [warmth, magenta tint] corrections, interpolated across luminance zones. */
        shadows: readonly [number, number];
        midtones: readonly [number, number];
        highlights: readonly [number, number];
        saturation: number;
        skinProtection: number;
    };
}
export interface PhotographicPreset extends PhotographicRecipe {
    base: ToneParameters & BaseColorParameters;
}
