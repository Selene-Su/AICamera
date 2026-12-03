import type { PhotographicPreset, PresetId } from '../../shared/types/filter.types';
import { standard } from './presets/standard';
import { roseGold } from './presets/roseGold';
import { amber } from './presets/amber';
import { gold } from './presets/gold';
import { cool } from './presets/cool';
import { neutral } from './presets/neutral';

export const FILTER_PRESETS: readonly PhotographicPreset[] = [standard, roseGold, amber, gold, cool, neutral];
const byId = new Map(FILTER_PRESETS.map(p => [p.presetId, p]));
export function getPreset(id: PresetId): PhotographicPreset {
  const preset = byId.get(id);
  if (!preset) throw new RangeError('未知滤镜 ' + id);
  return preset;
}
