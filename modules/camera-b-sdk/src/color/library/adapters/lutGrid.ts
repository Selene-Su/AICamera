/** Flattened color cube. Red is the fastest axis, followed by green and blue. */
export interface LutGrid {
  size: number;
  data: Uint8Array<ArrayBuffer>;
}

export interface InputDomain {
  min: readonly number[];
  max: readonly number[];
}

const UNIT_DOMAIN: InputDomain = { min: [0,0,0], max: [1,1,1] };

export function assertGridSize(size: number, maximum = 256) {
  if (!Number.isInteger(size) || size < 2 || size > maximum) throw new RangeError('LUT 边长须为 2 至 ' + maximum + ' 的整数');
}

/** Trilinear resampling in encoded sRGB. Apply per-channel input domains before interpolation. */
export function resampleGrid(size: number, input: Float32Array | Uint8Array, outputSize: number, domain = UNIT_DOMAIN): LutGrid {
  assertGridSize(size);
  assertGridSize(outputSize, 65);
  if (input.length !== size ** 3 * 3) throw new RangeError('RGB 数据长度与 LUT 边长不符');
  if (domain.min.length !== 3 || domain.max.length !== 3 ||
      !domain.min.every((v,c) => Number.isFinite(v) && Number.isFinite(domain.max[c]) && v < domain.max[c])) {
    throw new RangeError('输入 DOMAIN 每个通道必须有有限且递增的上下界');
  }
  const output = new Uint8Array(outputSize ** 3 * 3);
  const scale = input instanceof Float32Array ? 255 : 1;
  const channelAxes = [0,1,2].map(c => Array.from({ length: outputSize }, (_,i) => {
    const unit = (i / (outputSize - 1) - domain.min[c]) / (domain.max[c] - domain.min[c]);
    const pos = Math.max(0, Math.min(1, unit)) * (size - 1);
    const low = Math.min(size - 2, Math.floor(pos));
    return { low, f: pos - low };
  }));
  const row = 3 * size, plane = row * size;
  let write = 0;
  for (const z of channelAxes[2]) for (const y of channelAxes[1]) for (const x of channelAxes[0]) {
    const begin = 3 * x.low + row * y.low + plane * z.low;
    for (let c = 0; c < 3; c++) {
      const i = begin + c;
      const front = ((1-x.f)*input[i] + x.f*input[i+3])*(1-y.f) + ((1-x.f)*input[i+row] + x.f*input[i+row+3])*y.f;
      const back = ((1-x.f)*input[i+plane] + x.f*input[i+plane+3])*(1-y.f)
        + ((1-x.f)*input[i+plane+row] + x.f*input[i+plane+row+3])*y.f;
      const value = (front + (back-front)*z.f) * scale;
      output[write++] = Math.round(Math.max(0, Math.min(255, value)));
    }
  }
  return { size: outputSize, data: output };
}

export function decodeRgb8(bytes: Uint8Array<ArrayBuffer>, size: number): LutGrid {
  assertGridSize(size, 65);
  if (bytes.length !== size ** 3 * 3) throw new RangeError('RGB8 长度应为 size³ × 3');
  return {size, data:bytes};
}
