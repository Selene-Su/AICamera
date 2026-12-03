import { FILTER_CATEGORIES, type AssetRecord } from '../catalog/types';
import { assertGridSize } from '../adapters/lutGrid';

const licenseMarkers: Record<string, RegExp[]> = {
  MIT: [/Permission is hereby granted/i, /THE SOFTWARE IS PROVIDED/i],
  'BSD-3-Clause': [/Redistribution and use in source and binary forms/i, /neither the name/i],
  'BSD-2-Clause': [/Redistribution and use in source and binary forms/i, /THIS SOFTWARE IS PROVIDED/i],
  'Apache-2.0': [/Apache License/i, /Version 2\.0/i], 'CC0-1.0': [/CC0 1\.0 Universal/i],
  'CC-BY-4.0': [/Attribution 4\.0 International/i, /Creative Commons/i],
  'CC-BY-SA-4.0': [/Attribution-ShareAlike 4\.0 International/i, /Creative Commons/i],
  'GPL-3.0-or-later': [/GNU GENERAL PUBLIC LICENSE/i, /Version 3/i],
};
const fields = ['id','name','description','source','sourceName','sourceUrl','author','revision','upstreamPath','license',
  'licenseUrl','licenseFile','assetFormat','assetPath','category','previewImage','upstreamSha256','processedSha256'];

function safePath(path: string) {
  return /^[a-zA-Z\d_][a-zA-Z\d_./ -]*$/.test(path) && path.split('/').every(p => p !== '' && p !== '.' && p !== '..');
}

/** Require traceable review evidence before a third-party asset enters the selectable catalog. */
export function validateAssetRecord(value: unknown, licenseTexts: Readonly<Record<string,string>>): AssetRecord {
  if (!value || typeof value !== 'object') throw new TypeError('滤镜清单项必须是对象');
  const record = value as Record<string,unknown>;
  for (const key of fields) if (typeof record[key] !== 'string' || !record[key].trim()) throw new Error('滤镜记录缺少 ' + key);
  const row = value as AssetRecord;
  if (!/^[a-z0-9]+(?:[-_][a-z0-9]+)*$/.test(row.id)) throw new Error('无效的滤镜 ID ' + row.id);
  if (!FILTER_CATEGORIES.includes(row.category)) throw new Error('未知滤镜分类 ' + row.category);
  const localText = licenseTexts[row.licenseFile] ?? '';
  if (!Object.hasOwn(licenseMarkers,row.license) || !safePath(row.licenseFile) || !row.licenseFile.startsWith('licenses/') ||
      !Object.hasOwn(licenseTexts,row.licenseFile) || localText.trim().length < 200 ||
      !licenseMarkers[row.license].every(marker=>marker.test(localText))) {
    throw new Error('许可无法验证或缺少本地许可全文 ' + row.id);
  }
  for (const address of [row.sourceUrl,row.licenseUrl]) {
    let url: URL;
    try { url = new URL(address); } catch { throw new Error('授权与来源需要完整 HTTPS 地址 ' + row.id); }
    if (url.protocol !== 'https:') throw new Error('来源与许可需要 HTTPS 地址 ' + row.id);
  }
  if (![row.upstreamSha256,row.processedSha256].every(s => /^[a-f0-9]{64}$/.test(s))) throw new Error('来源或处理后文件缺少 SHA-256 ' + row.id);
  const formats = { rgb8:'.rgb', cube:'.cube', hald:'.png' } as const;
  if (!Object.hasOwn(formats,row.assetFormat) || !safePath(row.assetPath) || !row.assetPath.startsWith('data/') ||
      !row.assetPath.toLowerCase().endsWith(formats[row.assetFormat])) throw new Error('资产路径与格式不符 ' + row.id);
  assertGridSize(row.size,65);
  if (!Number.isFinite(row.defaultIntensity) || row.defaultIntensity < 0 || row.defaultIntensity > 1) throw new Error('默认强度超出 0 至 1');
  for (const items of [row.tags,row.recommendedScenes,row.supportedColorSpaces]) {
    if (!Array.isArray(items) || !items.length || !items.every(v=>typeof v==='string' && !!v.trim())) throw new Error('标签、场景和色彩空间需要非空条目');
  }
  if (!row.supportedColorSpaces.includes('sRGB')) throw new Error('当前渲染管线需要 sRGB LUT ' + row.id);
  if (row.previewImage !== 'current-frame' && row.previewImage !== '/filter-previews/' + row.id + '.webp') throw new Error('预览图路径必须与滤镜 ID 一致');
  return row;
}
