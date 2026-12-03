import type { NormalizedRect } from '../../shared/types/image.types';

export type RenderSource = HTMLCanvasElement | HTMLImageElement | ImageBitmap;
export interface PixelCrop { x: number; y: number; width: number; height: number }
export function sourceSize(source: RenderSource) {
  if ('naturalWidth' in source) return { width: source.naturalWidth, height: source.naturalHeight };
  return { width: source.width, height: source.height };
}

export function cropInPixels(width: number, height: number, crop: NormalizedRect): PixelCrop {
  if (!(width > 0 && height > 0 && [crop.x, crop.y, crop.width, crop.height].every(Number.isFinite)
    && crop.width > 0 && crop.height > 0 && crop.x >= -1e-6 && crop.y >= -1e-6
    && crop.x + crop.width <= 1 + 1e-6 && crop.y + crop.height <= 1 + 1e-6)) {
    throw new RangeError('裁剪框超出原图或尺寸无效');
  }
  const x = Math.max(0, Math.min(width - 1, Math.round(crop.x * width)));
  const y = Math.max(0, Math.min(height - 1, Math.round(crop.y * height)));
  const right = Math.min(width, Math.max(x + 1, Math.round((crop.x + crop.width) * width)));
  const bottom = Math.min(height, Math.max(y + 1, Math.round((crop.y + crop.height) * height)));
  return { x, y, width: right - x, height: bottom - y };
}

export function outputSize(crop: PixelCrop, maxEdge: number, maxPixels = Infinity) {
  if (!(maxEdge >= 1 && maxPixels >= 1)) throw new RangeError('输出尺寸限制无效');
  const factor = Math.min(1, maxEdge / Math.max(crop.width, crop.height), Math.sqrt(maxPixels / (crop.width * crop.height)));
  return { width: Math.max(1, Math.floor(crop.width * factor)), height: Math.max(1, Math.floor(crop.height * factor)) };
}
