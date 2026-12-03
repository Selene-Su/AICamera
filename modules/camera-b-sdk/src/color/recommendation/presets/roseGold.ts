import { definePreset } from './definePreset';

export const roseGold = definePreset({
  presetId: 'rose_gold', name: '玫瑰金', englishName: 'Rose Gold',
  description: '微暖的玫瑰色中间调，配合柔和阴影。',
  swatch: '#a2646c', swatchLight: '#edc4ac',
  base: { exposureEV: 0.09, contrast: 0.93, shadowEV: 0.26, highlightEV: -0.1 },
  style: {
    shadows: [-0.08, 0.26], midtones: [0.23, 0.64], highlights: [0.35, 0.24],
    saturation: 0.93, skinProtection: 0.8,
  },
  defaultFilterConfig: { presetId: 'rose_gold', paletteX: 0.55, paletteY: 0.47, intensity: 0.84 },
  profile: [0.59,0.29,0.39,0.05,-0.1],
  subjects: ["person"], recommendedScenes: ["柔光人像","低饱和室内"],
  reasonTemplate: '以柔和玫瑰调衔接中间色',
});
