import { definePreset } from './definePreset';

export const gold = definePreset({
  presetId: 'gold', name: '金色', englishName: 'Gold',
  description: '金黄高光、轻亮暗部与鲜明色彩。',
  swatch: '#a78524', swatchLight: '#f4db77',
  base: { exposureEV: 0.13, contrast: 1.01, shadowEV: 0.08, highlightEV: -0.13 },
  style: {
    shadows: [-0.12, -0.10], midtones: [0.44, -0.27], highlights: [0.88, -0.16],
    saturation: 1.14, skinProtection: 0.74,
  },
  defaultFilterConfig: { presetId: 'gold', paletteX: 0.53, paletteY: 0.45, intensity: 0.83 },
  profile: [0.63,0.35,0.49,0.32,0.06],
  subjects: ["object"], recommendedScenes: ["日照静物","金色时刻"],
  reasonTemplate: '以金黄和较高明度突出暖色',
});
