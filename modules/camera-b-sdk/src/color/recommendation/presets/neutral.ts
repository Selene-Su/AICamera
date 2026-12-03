import { definePreset } from './definePreset';

export const neutral = definePreset({
  presetId: 'neutral', name: '中性', englishName: 'Neutral',
  description: '压低彩度和反差，柔化鲜明的色彩。',
  swatch: '#837e86', swatchLight: '#d5cbc7',
  base: { exposureEV: -0.025, contrast: 0.87, shadowEV: 0.22, highlightEV: -0.24 },
  style: {
    shadows: [-0.11, 0.04], midtones: [-0.03, -0.035], highlights: [0.08, 0.04],
    saturation: 0.72, skinProtection: 0.56,
  },
  defaultFilterConfig: { presetId: 'neutral', paletteX: 0.46, paletteY: 0.48, intensity: 0.88 },
  profile: [0.51,0.74,0.67,0,0.05],
  subjects: ["person","animal"], recommendedScenes: ["强光","高饱和场景"],
  reasonTemplate: '柔化高彩度或强反差',
});
