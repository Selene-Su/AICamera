import { definePreset } from './definePreset';

export const cool = definePreset({
  presetId: 'cool', name: '冷调', englishName: 'Cool',
  description: '蓝青中间调与清晰的灰阶对比。',
  swatch: '#496c98', swatchLight: '#bbd5e6',
  base: { exposureEV: 0.01, contrast: 1.05, shadowEV: -0.06, highlightEV: -0.12 },
  style: {
    shadows: [-0.78, -0.12], midtones: [-0.63, -0.22], highlights: [-0.08, 0.11],
    saturation: 0.92, skinProtection: 0.86,
  },
  defaultFilterConfig: { presetId: 'cool', paletteX: 0.55, paletteY: 0.51, intensity: 0.83 },
  profile: [0.46,0.38,0.45,-0.26,0.04],
  subjects: ["other"], recommendedScenes: ["阴天","蓝色物体"],
  reasonTemplate: '用蓝青色延续冷色氛围',
});
