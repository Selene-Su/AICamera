import type { FilterConfig } from '../../shared/types/filter.types';
export const unit = (value: number, fallback = .5) => Number.isFinite(value) ? Math.max(0, Math.min(1, value)) : fallback;
export function clampFilterConfig(config: FilterConfig): FilterConfig {
  return { ...config, paletteX: unit(config.paletteX), paletteY: unit(config.paletteY), intensity: unit(config.intensity, 1) };
}
