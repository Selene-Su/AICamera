import type { PhotographicPreset, PhotographicRecipe } from '../../../shared/types/filter.types';
import { decodeSrgb, encodeSrgb } from '../../grading/photographicColor';

/** Summarize a zone's EV as a display-code shift at a representative gray, with black and white fixed. */
function zoneOffset(gray: number, ev: number) {
  const linear = decodeSrgb(gray);
  const gain = 2 ** ev;
  return encodeSrgb(linear * gain / (1 + linear * (gain - 1))) - gray;
}

export function definePreset(recipe: PhotographicRecipe): PhotographicPreset {
  const preset: PhotographicPreset = {
    ...recipe,
    base: {
      ...recipe.base,
      get temperature() { return preset.style.midtones[0]; },
      get tint() { return preset.style.midtones[1]; },
      get saturation() { return preset.style.saturation; },
      get shadows() { return zoneOffset(.25, this.shadowEV); },
      get highlights() { return zoneOffset(.75, this.highlightEV); },
    },
  };
  return preset;
}
