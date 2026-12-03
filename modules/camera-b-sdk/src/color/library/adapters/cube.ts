import { assertGridSize, resampleGrid, type LutGrid } from './lutGrid';

const NUMBER = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/;
function triple(tokens: string[], n: number) {
  if (tokens.length !== 3 || tokens.some(v => !NUMBER.test(v) || !Number.isFinite(Number(v)))) {
    throw new Error('CUBE 第 ' + n + ' 行需要三个有限十进制数');
  }
  return tokens.map(Number);
}

/** Read an Adobe-style 3D CUBE, with optional TITLE and per-channel DOMAIN_MIN/MAX. */
export function parseCube(text: string, outputSize?: number): LutGrid {
  if (text.length > 32 * 1024 * 1024) throw new RangeError('CUBE 超出本地导入上限 32 MiB');
  let size = 0, written = 0;
  let samples: Float32Array | undefined;
  let min = [0,0,0], max = [1,1,1];
  const seen = new Set<string>();
  const lines = text.replace(/^\uFEFF/, '').split(/\r\n?|\n/);
  for (let lineNumber = 1; lineNumber <= lines.length; lineNumber++) {
    const line = lines[lineNumber-1].trim();
    if (!line || line.startsWith('#')) continue;
    const title = /^TITLE\s+"[^"\r\n]*"\s*(?:#.*)?$/.test(line);
    const clean = line.split('#',1)[0].trim();
    const [key,...rest] = clean.split(/\s+/);
    if (/^[A-Za-z_]/.test(key)) {
      if (written || seen.has(key)) throw new Error('CUBE 第 ' + lineNumber + ' 行头部重复或出现在颜色行之后');
      seen.add(key);
      switch (key) {
        case 'TITLE': if (!title) throw new Error('CUBE TITLE 需要双引号'); break;
        case 'LUT_3D_SIZE':
          if (rest.length !== 1 || !/^\d+$/.test(rest[0])) throw new Error('CUBE LUT_3D_SIZE 需要一个正整数');
          size = Number(rest[0]); assertGridSize(size, 65); samples = new Float32Array(size ** 3 * 3);
          break;
        case 'DOMAIN_MIN': min = triple(rest,lineNumber); break;
        case 'DOMAIN_MAX': max = triple(rest,lineNumber); break;
        default: throw new Error('不支持 CUBE 指令 ' + key + '，需要单个三维 LUT');
      }
    } else {
      if (!samples) throw new Error('CUBE 颜色数据前缺少 LUT_3D_SIZE');
      if (written >= samples.length) throw new Error('CUBE 数据行数超过声明的 size³');
      const values = triple([key,...rest],lineNumber);
      if (values.some(value => !Number.isFinite(Math.fround(value)))) throw new Error('CUBE 数据超出浮点范围');
      samples.set(values, written); written += 3;
    }
  }
  if (!samples || written !== samples.length) throw new Error('CUBE 需要完整的 size³ 行颜色数据');
  return resampleGrid(size, samples, outputSize ?? size, {min,max});
}
