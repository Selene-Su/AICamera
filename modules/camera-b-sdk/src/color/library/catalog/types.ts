import type { FilterConfig } from '../../../shared/types/filter.types';

export const FILTER_CATEGORIES = ['Film','Cinematic','Japanese','Korean','Retro','Editorial','Mood','Monochrome'] as const;
export type FilterCategory = typeof FILTER_CATEGORIES[number];
export interface AssetRecord {
  id: string;
  name: string;
  englishName?: string;
  category: FilterCategory;
  description: string;
  source: string;
  sourceName: string;
  sourceUrl: string;
  author: string;
  revision: string;
  upstreamPath: string;
  upstreamSha256: string;
  processedSha256: string;
  license: string;
  licenseFile: string;
  licenseUrl: string;
  assetFormat: 'rgb8' | 'cube' | 'hald';
  assetPath: string;
  size: number;
  defaultIntensity: number;
  tags: string[];
  recommendedScenes: string[];
  supportedColorSpaces: string[];
  previewImage: string;
}
export type FilterStyle = Omit<AssetRecord,'category'|'assetFormat'|'upstreamSha256'|'processedSha256'> & {
  category: FilterCategory;
  assetFormat: AssetRecord['assetFormat'] | 'recipe';
  upstreamSha256?: string;
  processedSha256?: string;
  englishName: string;
  swatch: string;
  swatchLight: string;
  defaultFilterConfig: FilterConfig;
};
