import type { ImageFeatures } from '../../shared/types/image.types';
import type { FilterPreset } from '../../shared/types/filter.types';

export function scoreFilter(preset: FilterPreset, features: ImageFeatures, subjectType: string): number {
  const { brightness, saturation, contrast, warmth, averageColor: { r, g, b } } = features;
  const greenBias = (g - (r + b) / 2) / 255;
  const [light, sat, depth, temperature, green] = preset.profile;
  const distance =
    .20 * Math.abs(brightness - light) +
    .25 * Math.abs(saturation - sat) +
    .20 * Math.abs(contrast - depth) +
    .27 * Math.abs(warmth - temperature) / 2 +
    .08 * Math.abs(greenBias - green) / 2;
  const subjectFit = preset.subjects.includes(subjectType) ? 4 : 0;
  return Math.max(0, Math.min(100, Math.round((96 - 100 * distance + subjectFit) * 10) / 10));
}

export function explainFilter(preset: FilterPreset, f: ImageFeatures, subjectType: string): string {
  const pct = (value: number) => Math.round(100 * value) + '%';
  const temperature = f.warmth > .04 ? '偏暖' : f.warmth < -.04 ? '偏冷' : '较均衡';
  const observations = {
    standard: '亮度 ' + pct(f.brightness) + '，彩度 ' + pct(f.saturation),
    rose_gold: (subjectType === 'person' ? '已标注人物，' : '') + '亮度 ' + pct(f.brightness) + '，色彩' + temperature,
    amber: '画面' + temperature + '，对比度 ' + pct(f.contrast),
    gold: '亮度 ' + pct(f.brightness) + '，红蓝倾向 ' + f.warmth.toFixed(2),
    cool: '红蓝倾向 ' + f.warmth.toFixed(2) + '，当前色彩' + temperature,
    neutral: '彩度 ' + pct(f.saturation) + '，对比度 ' + pct(f.contrast),
  };
  return observations[preset.presetId] + '。' + preset.reasonTemplate + '。';
}
