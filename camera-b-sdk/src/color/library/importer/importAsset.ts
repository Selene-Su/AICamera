import { parseCube } from '../adapters/cube';
import { decodeHaldImage } from '../adapters/hald';
import { decodeRgb8 } from '../adapters/lutGrid';
import type { ColorLut } from '../../rendering/lut/LutTypes';
import { licenseTexts } from '../catalog/filterCatalog';
import type { AssetRecord } from '../catalog/types';
import { sha256 } from './sha256';
import { validateAssetRecord } from './validateAsset';

// Browser builds contain URLs only. Vite SSR can read each asset locally without a network listener.
const publicUrls = import.meta.glob<string>('../assets/data/*.{rgb,png,cube}', {eager:true,query:'?url&no-inline',import:'default'});
const serverCubes = import.meta.env.SSR
  ? import.meta.glob<string>('../assets/data/*.cube',{query:'?raw',import:'default'}) : {};
const serverPacked = import.meta.env.SSR
  ? import.meta.glob<string>('../assets/data/*.{rgb,png}',{query:'?url&inline',import:'default'}) : {};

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
  const key = '../assets/' + row.assetPath;
  const url = baseUrl ? new URL(row.assetPath.split('/').pop()!,baseUrl).href : publicUrls[key];
  if (!url) throw new Error('滤镜资产不存在 ' + row.assetPath);
  let bytes: Uint8Array<ArrayBuffer>;
  if (baseUrl || !import.meta.env.SSR) {
    const response = await fetch(url);
    if (!response.ok) throw new Error('滤镜文件读取失败 ' + row.id + '（HTTP ' + response.status + '）');
    bytes = new Uint8Array(await response.arrayBuffer());
  } else if (row.assetFormat === 'cube') {
    bytes = new TextEncoder().encode(await serverCubes[key]());
  } else {
    const uri = await serverPacked[key]();
    const prefix = /^data:[^,]*;base64,/i.exec(uri);
    if (!prefix) throw new Error('SSR 无法解码滤镜文件 ' + row.id);
    const decoded = atob(uri.slice(prefix[0].length));
    bytes = Uint8Array.from(decoded,c=>c.charCodeAt(0));
  }
  return importFilterAsset(row,bytes,licenseTexts);
}
