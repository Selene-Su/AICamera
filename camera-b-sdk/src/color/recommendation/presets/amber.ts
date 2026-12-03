import { definePreset } from './definePreset';

export const amber = definePreset({
  presetId: 'amber', name: '琥珀色', englishName: 'Amber',
  description: '偏琥珀的暖影与略深的层次。',
  swatch: '#975021', swatchLight: '#efb65f',
  base: { exposureEV: -0.12, contrast: 1.11, shadowEV: -0.19, highlightEV: -0.13 },
  style: {
    shadows: [0.26, 0.24], midtones: [0.9, 0.14], highlights: [0.38, -0.15],
    saturation: 0.96, skinProtection: 0.72,
  },
  defaultFilterConfig: { presetId: 'amber', paletteX: 0.53, paletteY: 0.52, intensity: 0.87 },
  profile: [0.39,0.39,0.33,0.23,-0.02],
  subjects: ["object","animal"], recommendedScenes: ["木质静物","暖光"],
  reasonTemplate: '用琥珀色加深暖色层次',
});
