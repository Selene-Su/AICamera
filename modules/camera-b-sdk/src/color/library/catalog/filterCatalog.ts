import type { FilterConfig } from '../../../shared/types/filter.types';
import { FILTER_PRESETS } from '../../recommendation/filterLibrary';
import { validateAssetRecord } from '../importer/validateAsset';
import type { AssetRecord, FilterCategory, FilterStyle } from './types';

// Only metadata and licence evidence are read with the catalog. LUT payloads are lazy assets.
const manifests = import.meta.glob<unknown>(['../assets/manifest.json','../assets/gpuimage.json'], { eager:true, import:'default' });
const bundledLicenses = import.meta.glob<string>(['../assets/licenses/*.{txt,md}','/public/licenses/*.{txt,md}'], { eager:true, query:'?raw', import:'default' });
const localLicenseUrls = import.meta.glob<string>('../assets/licenses/*.{txt,md}', {eager:true,query:'?url&no-inline',import:'default'});
export const licenseTexts: Record<string,string> = {};
for (const [file,content] of Object.entries(bundledLicenses)) {
  const path = 'licenses/' + file.slice(file.lastIndexOf('/') + 1);
  if (Object.hasOwn(licenseTexts,path) && content !== licenseTexts[path]) throw new Error('许可文件名称冲突 ' + path);
  licenseTexts[path] = content;
}

const localCategories: Record<FilterConfig['presetId'],FilterCategory> = {
  standard:'Editorial', neutral:'Editorial', rose_gold:'Korean', amber:'Retro', gold:'Film', cool:'Cinematic',
};
const recipeFilename = (id: FilterConfig['presetId']) => (id === 'rose_gold' ? 'roseGold' : id) + '.ts';
const originals: FilterStyle[] = FILTER_PRESETS.map(p => ({
  id:p.presetId, name:p.name, englishName:p.englishName, category:localCategories[p.presetId], description:p.description,
  source:'AI Camera B 本地仓库', sourceName:p.englishName, author:'Selene / AI Camera B', sourceUrl:'',
  revision:'478a3a0cc2fa1585c49c0ecbb4c79f03ccd92732', upstreamPath:'b-module-web-mvp/src/modules/filter-recommendation/presets/' + recipeFilename(p.presetId),
  license:'项目原创（未声明对外分发许可）', licenseFile:'', licenseUrl:'', assetFormat:'recipe', assetPath:'src/color/recommendation/presets/' + recipeFilename(p.presetId), size:17,
  defaultIntensity:p.defaultFilterConfig.intensity, tags:[p.name], recommendedScenes:p.recommendedScenes,
  supportedColorSpaces:['sRGB'], previewImage:'/filter-previews/' + p.presetId + '.webp',
  swatch:p.swatch, swatchLight:p.swatchLight, defaultFilterConfig:p.defaultFilterConfig,
}));

const categorySwatches = {
  Film:['#8d755a','#d2c4a8'], Cinematic:['#546b6d','#bdc6b8'], Japanese:['#8a9583','#d4ddc5'],
  Korean:['#9e8992','#e8d8d5'], Retro:['#9f7358','#d9baa0'], Editorial:['#707789','#c0c5d0'],
  Mood:['#655d78','#ada3bb'], Monochrome:['#656565','#d2d2d2'],
} as const;
const records = new Map<string,AssetRecord>();
const external: FilterStyle[] = [];
for (const [file, rows] of Object.entries(manifests)) {
  if (!Array.isArray(rows)) throw new Error('滤镜清单必须是数组 ' + file);
  for (const value of rows) {
    const row = validateAssetRecord(value,licenseTexts);
    if (records.has(row.id) || originals.some(p=>p.id===row.id)) throw new Error('重复的滤镜 ID ' + row.id);
    records.set(row.id,row);
    const [swatch,swatchLight] = categorySwatches[row.category];
    external.push({ ...row, englishName:row.englishName ?? row.name, previewImage:'/filter-previews/' + row.id + '.webp', swatch,swatchLight,
      defaultFilterConfig:{presetId:'standard', lookId:row.id, paletteX:.5, paletteY:.5, intensity:row.defaultIntensity} });
  }
}
const catalog = [...originals,...external];
const byId = new Map(catalog.map(p=>[p.id,p]));
export const getFilterCatalog = (): readonly FilterStyle[] => catalog;
export const getLicensedStyles = (): readonly FilterStyle[] => external;
export const getAssetRecord = (id: string) => records.get(id);
export const activeLookId = (config: FilterConfig) => config.lookId ?? config.presetId;
export function getFilterStyle(id: string): FilterStyle {
  const entry = byId.get(id);
  if (!entry) throw new RangeError('未知滤镜 ' + id);
  return entry;
}
export function getFilterLicenseUrl(id: string) {
  const file = getFilterStyle(id).licenseFile;
  if (!file) return '';
  return localLicenseUrls['../assets/' + file] ?? import.meta.env.BASE_URL + file;
}
export const getFilterDisplay = getFilterStyle;
export const getFilterConfig = (id: string): FilterConfig => ({ ...getFilterStyle(id).defaultFilterConfig });
