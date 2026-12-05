import { parseCube } from '../adapters/cube';
import { decodeHaldImage } from '../adapters/hald';
import { decodeRgb8 } from '../adapters/lutGrid';
import type { ColorLut } from '../../rendering/lut/LutTypes';
import { licenseTexts } from '../catalog/filterCatalog';
import type { AssetRecord } from '../catalog/types';
import { sha256 } from './sha256';
import { validateAssetRecord } from './validateAsset';

/** Import and verify a published asset; only the checked RGB8 output can enter the renderer. */
export async function importFilterAsset(record: unknown, bytes: Uint8Array<ArrayBuffer>, evidence: Readonly<Record<string,string>>): Promise<ColorLut> {
  const {id,assetFormat,size,processedSha256} = validateAssetRecord(record,evidence);
  // Public callers can reuse or mutate their input buffer while Web Crypto runs.
  const snapshot = new Uint8Array(bytes);
  if (await sha256(snapshot) !== processedSha256) throw new Error('滤镜文件 SHA-256 与清单不符 ' + id);
  const grid = assetFormat === 'rgb8' ? decodeRgb8(snapshot,size)
    : assetFormat === 'cube' ? parseCube(new TextDecoder('utf-8',{fatal:true}).decode(snapshot),size)
    : await decodeHaldImage(new Blob([snapshot],{type:'image/png'}),size);
  return {presetId:'standard',lookId:id,...grid};
}

export async function loadBundledAsset(row: AssetRecord, baseUrl?:string): Promise<ColorLut> {
  if (!baseUrl) throw new Error('滤镜资产不存在 ' + row.assetPath);
  const url = new URL(row.assetPath.split('/').pop()!, baseUrl);
  const response = await fetch(url.href);
  if (!response.ok) throw new Error('滤镜文件读取失败 ' + row.id + '（HTTP ' + response.status + '）');
  return importFilterAsset(row, new Uint8Array(await response.arrayBuffer()), licenseTexts);
}
