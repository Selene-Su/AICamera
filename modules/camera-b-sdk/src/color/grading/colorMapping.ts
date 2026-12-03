import type { FilterConfig } from '../../shared/types/filter.types';
import { clampFilterConfig } from './filterConfig';
import { gamutScale, LUMA } from './colorMath';
export { LUMA } from './colorMath';

export const MANUAL_GRADING = { vividRestraint: .40, gamutKnee: .07 } as const;

export function mapPalette(config: FilterConfig) {
  const c = clampFilterConfig(config);
  // tone is a gain offset precomputed once per edit. Zero keeps the current tone.
  return { saturation: c.paletteX * 2, tone: 2 ** ((.5 - c.paletteY) * 1.8) - 1, intensity: c.intensity };
}

/** In-place CPU equivalent of the manual stage in fragment.glsl. Channels are encoded sRGB in [0,1]. */
export function applyManualColor(color: Float64Array, saturation: number, tone: number) {
  const r = color[0], g = color[1], b = color[2];
  const y = r * LUMA[0] + g * LUMA[1] + b * LUMA[2];
  const target = y * (1 + tone) / (1 + y * tone);
  const low = Math.min(r, g, b), high = Math.max(r, g, b);
  const scale = saturation <= 1 ? saturation : 1 + (saturation - 1) * (1 - MANUAL_GRADING.vividRestraint * (high - low));
  const knee = MANUAL_GRADING.gamutKnee * Math.min(1, Math.abs(scale - 1) + Math.abs(tone));
  const fit = gamutScale(target, (low - y) * scale, (high - y) * scale, knee) * scale;
  color[0] = target + (r - y) * fit;
  color[1] = target + (g - y) * fit;
  color[2] = target + (b - y) * fit;
}
