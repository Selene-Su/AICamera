import type { FilterConfig } from '../../../shared/types/filter.types';
import { applyManualColor, mapPalette } from '../../grading/colorMapping';
import { protectOutputChannel } from '../../grading/colorMath';
import type { ColorLut } from '../lut/LutTypes';
import type { PixelCrop, RenderSource } from '../CropRenderer';

/** Interpolates the same RGB8 3-D texture as the GPU, without allocating per pixel. */
export function gradeBytes(rgba: Uint8ClampedArray, lut: ColorLut, config: FilterConfig): void {
  const { saturation, tone, intensity } = mapPalette(config);
  if (intensity === 0) return;
  const { size, data } = lut, row = size * 3, plane = row * size;
  const bins = new Uint8Array(256), fractions = new Float64Array(256);
  for (let i = 0; i < 256; i++) {
    const p = i * (size - 1) / 255;
    bins[i] = Math.min(size - 2, Math.floor(p));
    fractions[i] = p - bins[i];
  }
  const looked = new Float64Array(3);
  for (let i = 0; i < rgba.length; i += 4) {
    const r = rgba[i], g = rgba[i + 1], b = rgba[i + 2];
    const base = bins[r] * 3 + bins[g] * row + bins[b] * plane;
    const fx = fractions[r], fy = fractions[g], fz = fractions[b], ix = 1 - fx, iy = 1 - fy;
    for (let c = 0; c < 3; c++) {
      const o = base + c;
      const low = (data[o] * ix + data[o + 3] * fx) * iy + (data[o + row] * ix + data[o + row + 3] * fx) * fy;
      const high = (data[o + plane] * ix + data[o + plane + 3] * fx) * iy +
        (data[o + plane + row] * ix + data[o + plane + row + 3] * fx) * fy;
      looked[c] = (low + (high - low) * fz) / 255;
    }
    applyManualColor(looked, saturation, tone);
    for (let c = 0; c < 3; c++) {
      const original = rgba[i + c] / 255;
      const edited = lut.lookId ? looked[c] : protectOutputChannel(original, looked[c]);
      rgba[i + c] = Math.round(255 * (original + (edited - original) * intensity));
    }
  }
}

export function drawFallback(
  ctx: CanvasRenderingContext2D, source: RenderSource, crop: PixelCrop,
  width: number, height: number, config: FilterConfig, lut: ColorLut,
) {
  ctx.clearRect(0, 0, width, height);
  ctx.drawImage(source, crop.x, crop.y, crop.width, crop.height, 0, 0, width, height);
  if (config.intensity === 0) return;
  for (let y = 0; y < height; y += 256) {
    const block = ctx.getImageData(0, y, width, Math.min(256, height - y));
    gradeBytes(block.data, lut, config);
    ctx.putImageData(block, 0, y);
  }
}
