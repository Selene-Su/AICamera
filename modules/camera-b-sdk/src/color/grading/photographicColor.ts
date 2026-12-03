import type { ToneParameters, PhotographicRecipe } from '../../shared/types/filter.types';
import { gamutScale, LUMA } from './colorMath';

export type RGB = readonly [number, number, number];
export const decodeSrgb = (v: number) => v <= .04045 ? v / 12.92 : ((v + .055) / 1.055) ** 2.4;
export const encodeSrgb = (v: number) => v <= .0031308 ? 12.92 * v : 1.055 * v ** (1 / 2.4) - .055;

function smooth(start: number, end: number, x: number) {
  const t = Math.min(1, Math.max(0, (x - start) / (end - start)));
  return t * t * (3 - 2 * t);
}

export function tonalWeights(lightness: number) {
  const shadows = 1 - smooth(.12, .56, lightness);
  const highlights = smooth(.48, .91, lightness);
  return { shadows, midtones: 1 - shadows - highlights, highlights };
}

/** A continuous warm-hue mask for RGB triplets, including similarly colored objects. */
export function skinWeight([r, g, b]: RGB) {
  const peak = Math.max(r, g, b), chroma = peak - Math.min(r, g, b);
  const hue = Math.atan2(Math.sqrt(3) * (g - b), 2 * r - g - b) * 180 / Math.PI;
  const hueBand = smooth(-16, 20, hue) * (1 - smooth(47, 92, hue));
  const saturation = chroma / Math.max(.001, peak);
  return hueBand * smooth(.065, .38, chroma) * (1 - smooth(.70, .98, saturation));
}

type Weights = ReturnType<typeof tonalWeights>;

/** Bounded exposure and contrast around 18.45% linear gray. Both endpoints stay fixed. */
export function correctLuminance(y: number, w: Weights, base: ToneParameters) {
  if (y <= 0 || y >= 1) return y;
  const exposure = base.exposureEV + base.shadowEV * w.shadows + base.highlightEV * w.highlights;
  const pivotOdds = .1845 / (1 - .1845);
  const odds = pivotOdds * ((y / (1 - y)) / pivotOdds) ** base.contrast * 2 ** exposure;
  return odds / (1 + odds);
}

/** Evaluate a single LUT node. Inputs and results are encoded sRGB, intermediate colors are linear. */
export function gradePresetColor(input: RGB, preset: PhotographicRecipe): RGB {
  if (preset.presetId === 'standard') return input;
  const r = decodeSrgb(input[0]), g = decodeSrgb(input[1]), b = decodeSrgb(input[2]);
  const y = r * LUMA[0] + g * LUMA[1] + b * LUMA[2];
  if (y < 1e-8 || y > 1 - 1e-8) return input;
  const lightness = encodeSrgb(y);
  const w = tonalWeights(lightness);
  const correctedY = correctLuminance(y, w, preset.base);
  // Keep the exposure curve anchored through the deepest shadows and brightest whites.
  const toneRange = smooth(.065, .22, lightness) * (1 - smooth(.82, .984, lightness));
  const target = y + (correctedY - y) * toneRange;
  const { style } = preset;
  const protection = skinWeight(input) * style.skinProtection;
  const floor = Math.min(...input), ceiling = Math.max(...input);
  const range = ceiling - floor;
  const chromaRoom = smooth(0, .18, floor) * (1 - smooth(.78, 1, ceiling));
  const saturation = 1 + (style.saturation - 1) * (1 - .72 * protection)
    * (style.saturation > 1 ? chromaRoom * (1 - .65 * range) : 1);
  // Move toward white for a lift and toward black for a cut, keeping the tone-corrected RGB in gamut.
  const toneGain = target > y ? (1 - target) / (1 - y) : target / y;
  const warmth = w.shadows * style.shadows[0] + w.midtones * style.midtones[0] + w.highlights * style.highlights[0];
  const tint = w.shadows * style.shadows[1] + w.midtones * style.midtones[1] + w.highlights * style.highlights[1];
  const fade = smooth(.045, .24, lightness) * (1 - smooth(.73, .99, lightness));
  // Broad ramps keep pale blue walls and skies continuous across neighboring LUT nodes.
  const blueCyan = smooth(-.065, .10, input[2] - input[0]) * smooth(-.17, -.01, input[2] - input[1]);
  const warmOnBlue = smooth(.02, .48, warmth) * blueCyan;
  const tintGain = fade * (1 - .90 * protection) * (1 - .63 * range) * (1 - .97 * warmOnBlue);
  const redTint = warmth + .55 * tint, greenTint = .12 * warmth - .52 * tint, blueTint = -1.1 * warmth + .40 * tint;
  const tintedR = (target + (r - y) * toneGain) * 2 ** (redTint * tintGain);
  const tintedG = (target + (g - y) * toneGain) * 2 ** (greenTint * tintGain);
  const tintedB = (target + (b - y) * toneGain) * 2 ** (blueTint * tintGain);
  const normalize = target / (tintedR * LUMA[0] + tintedG * LUMA[1] + tintedB * LUMA[2]);
  const red = (tintedR * normalize - target) * saturation;
  const green = (tintedG * normalize - target) * saturation;
  const blue = (tintedB * normalize - target) * saturation;
  const fit = gamutScale(target, Math.min(red, green, blue), Math.max(red, green, blue), .09);
  // Preserve saturated LEDs, skies and colored highlights when one input channel approaches its ceiling.
  const accentProtection = .76 * smooth(.72, .98, ceiling) * smooth(.52, .94, range);
  const encode = (start: number, delta: number) => {
    const corrected = encodeSrgb(target + fit * delta);
    return corrected + accentProtection * (start - corrected);
  };
  return [encode(input[0], red), encode(input[1], green), encode(input[2], blue)];
}
