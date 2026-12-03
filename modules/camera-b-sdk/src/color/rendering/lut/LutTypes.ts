import type { PresetId } from '../../../shared/types/filter.types';

export interface ColorLut {
  presetId: PresetId;
  /** Third-party tables preserve their authored output, including neutral monochrome values. */
  lookId?: string;
  size: number;
  data: Uint8Array<ArrayBuffer>;
}
