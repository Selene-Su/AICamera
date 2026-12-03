import { resampleGrid, type LutGrid } from './lutGrid';

function haldSize(width: number, height: number) {
  const level = Math.round(Math.cbrt(width));
  if (!Number.isSafeInteger(width) || width !== height || level < 2 || level > 16 || level ** 3 !== width) {
    throw new RangeError('HaldCLUT 必须为 level³ × level³ 正方形，level 在 2 至 16 之间');
  }
  return level ** 2;
}

/** Hald scanlines concatenate directly in R-fastest cube order. Resample prior to display. */
export function decodeHaldRgba(width: number, height: number, rgba: Uint8Array | Uint8ClampedArray, outputSize?: number): LutGrid {
  const size = haldSize(width,height);
  if (rgba.length !== width * height * 4) throw new RangeError('HaldCLUT 图像像素长度不符');
  const rgb = new Uint8Array(width * height * 3);
  for (let i=0, j=0; i<rgba.length; i+=4, j+=3) {
    if (rgba[i+3] !== 255) throw new Error('HaldCLUT 需要不透明 RGB 颜色表');
    rgb[j] = rgba[i]; rgb[j+1] = rgba[i+1]; rgb[j+2] = rgba[i+2];
  }
  return resampleGrid(size, rgb, outputSize ?? Math.min(65,size));
}

/** Import an unrotated, lossless sRGB PNG in a browser. Validate dimensions before decoding. */
export async function decodeHaldImage(blob: Blob, outputSize?: number): Promise<LutGrid> {
  const head = new DataView(await blob.slice(0,24).arrayBuffer());
  if (head.byteLength < 24 || head.getUint32(0) !== 0x89504e47 || head.getUint32(4) !== 0x0d0a1a0a ||
      head.getUint32(8) !== 13 || head.getUint32(12) !== 0x49484452) throw new Error('HaldCLUT 文件需要是带有 IHDR 的 PNG');
  const width = head.getUint32(16), height = head.getUint32(20);
  haldSize(width,height);
  const image = await createImageBitmap(blob,{colorSpaceConversion:'none',premultiplyAlpha:'none',imageOrientation:'none'});
  const canvas = document.createElement('canvas');
  try {
    if (image.width !== width || image.height !== height) throw new Error('HaldCLUT 解码尺寸与文件头不符');
    canvas.width = width; canvas.height = height;
    const ctx = canvas.getContext('2d',{colorSpace:'srgb',willReadFrequently:true});
    if (!ctx) throw new Error('浏览器无法读取 HaldCLUT 像素');
    ctx.drawImage(image,0,0);
    return decodeHaldRgba(width,height,ctx.getImageData(0,0,width,height).data,outputSize);
  } finally { image.close(); canvas.width=canvas.height=0; }
}
