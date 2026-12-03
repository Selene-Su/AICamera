import { FILTER_PRESETS } from '../../recommendation/filterLibrary';
import { getAssetRecord } from '../../library/catalog/filterCatalog';
import { loadBundledAsset } from '../../library/importer/importAsset';
import { generateLut } from './LutGenerator';
import type { ColorLut } from './LutTypes';

const cache = new Map<string,ColorLut>();
const loading = new Map<string,Promise<ColorLut>>();

/** The six originals remain synchronous; external assets are synchronous after prepareFilterLook. */
export function getLut(id: string, baseUrl?:string): ColorLut {
  const key = baseUrl && getAssetRecord(id) ? baseUrl+'\n'+id : id;
  const found = cache.get(key);
  if (found) return found;
  const original = FILTER_PRESETS.find(p=>p.presetId===id);
  if (!original) {
    if (getAssetRecord(id)) throw new Error('请先调用 prepareFilterLook 加载滤镜 ' + id);
    throw new RangeError('未知滤镜 ' + id);
  }
  const lut = generateLut(original);
  cache.set(id,lut);
  return lut;
}

export async function prepareFilterLook(id: string, baseUrl?:string): Promise<ColorLut> {
  const row = getAssetRecord(id);
  if (!row) return getLut(id);
  const key=baseUrl ? baseUrl+'\n'+id : id;
  if (cache.has(key)) return getLut(id,baseUrl);
  let request = loading.get(key);
  if (!request) {
    request = loadBundledAsset(row,baseUrl).then(lut => {
      cache.set(key,lut);
      return lut;
    }).finally(()=>loading.delete(key));
    loading.set(key,request);
  }
  return request;
}
