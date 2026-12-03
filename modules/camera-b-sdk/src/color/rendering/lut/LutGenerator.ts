import type { BaseColorParameters, FilterPreset, PhotographicRecipe } from '../../../shared/types/filter.types';
import { gradePresetColor, type RGB } from '../../grading/photographicColor';
import { LUMA } from '../../grading/colorMath';
import type { ColorLut } from './LutTypes';

/** Evaluate the original single-zone preset formula in its original encoded-sRGB space. */
function legacyColor([r, g, b]: RGB, p: BaseColorParameters): RGB {
  const y = r * LUMA[0] + g * LUMA[1] + b * LUMA[2];
  const mid = 4 * y * (1 - y);
  const zone = p.shadows * (1 - y) ** 2 + p.highlights * y ** 2;
  const tone = (y - .5) * p.contrast + .5 + zone;
  const chroma = p.saturation * p.contrast;
  return [tone + (r - y) * chroma + mid * (.102 * p.temperature + .046 * p.tint),
          tone + (g - y) * chroma + mid * (.018 * p.temperature - .076 * p.tint),
          tone + (b - y) * chroma + mid * (-.118 * p.temperature + .052 * p.tint)];
}

function isPhotographic(preset: FilterPreset | PhotographicRecipe): preset is PhotographicRecipe {
  return 'style' in preset && 'exposureEV' in preset.base;
}

/** R is the fastest-moving grid dimension, followed by G and B, matching WebGL's texture x/y/z. */
export function generateLut(preset: FilterPreset | PhotographicRecipe, size = 17): ColorLut {
  if (!Number.isInteger(size) || size < 2 || size > 65) throw new RangeError('LUT 边长需要在 2 至 65 之间');
  const transform = isPhotographic(preset)
    ? (rgb: RGB) => gradePresetColor(rgb, preset)
    : (rgb: RGB) => legacyColor(rgb, preset.base);
  const data = new Uint8Array(size ** 3 * 3);
  const last = size - 1;
  for (let b = 0; b < size; b++) {
    for (let g = 0; g < size; g++) {
      for (let r = 0; r < size; r++) {
        const color = transform([r / last, g / last, b / last]);
        const index = 3 * (r + size * (g + size * b));
        for (let c = 0; c < 3; c++) data[index + c] = Math.round(Math.max(0, Math.min(1, color[c])) * 255);
      }
    }
  }
  return { presetId: preset.presetId, size, data };
}
