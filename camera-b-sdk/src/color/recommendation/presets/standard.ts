import { definePreset } from './definePreset';

export const standard = definePreset({
  presetId: 'standard', name: '标准', englishName: 'Standard',
  description: '忠实保留画面的固有色与明暗层次。',
  swatch: '#738b88', swatchLight: '#cfdfd5',
  base: { exposureEV: 0, contrast: 1, shadowEV: 0, highlightEV: 0 },
  style: {
    shadows: [0, 0], midtones: [0, 0], highlights: [0, 0],
    saturation: 1, skinProtection: 0,
  },
  defaultFilterConfig: { presetId: 'standard', paletteX: 0.5, paletteY: 0.5, intensity: 1 },
  profile: [0.53,0.4,0.42,0,0],
  subjects: ["other"], recommendedScenes: ["日常记录","光线均衡"],
  reasonTemplate: '保留当前明暗和色彩',
});
