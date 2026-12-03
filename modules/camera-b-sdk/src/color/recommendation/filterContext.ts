import type { FilterPreference, FilterScene, FilterTrialMetrics, PresetId } from '../../shared/types/filter.types'
import type { ImageFeatures } from '../../shared/types/image.types'

export const FILTER_PREFERENCES: readonly { id: FilterPreference; label: string }[] = [
  { id: 'balanced', label: '按照片挑选' }, { id: 'warm', label: '偏暖' },
  { id: 'cool', label: '偏冷' }, { id: 'vivid', label: '鲜明' },
]

const scenes: Record<FilterScene, { label: string; suitable: PresetId[] }> = {
  portrait: { label: '人像', suitable: ['standard', 'rose_gold', 'neutral'] },
  night: { label: '低照度', suitable: ['standard', 'cool', 'neutral'] },
  'warm-light': { label: '暖色画面', suitable: ['amber', 'gold', 'rose_gold'] },
  'high-contrast': { label: '高反差', suitable: ['neutral', 'standard', 'cool'] },
  landscape: { label: '风景', suitable: ['cool', 'gold', 'standard'] },
  'green-dominant': { label: '绿色主导', suitable: ['neutral', 'cool'] },
  'blue-cyan-dominant': { label: '蓝青主导', suitable: ['cool', 'neutral'] },
  everyday: { label: '日常', suitable: ['standard', 'neutral'] },
}

function dominantHue(f: ImageFeatures): 'green-dominant' | 'blue-cyan-dominant' | null {
  const c = f.hueCoverage
  if (!c) return null
  const area = Math.max(c.green, c.blueCyan)
  if (area < .40 || area < .58 * c.chromatic || Math.abs(c.green - c.blueCyan) < .15) return null
  return c.green > c.blueCyan ? 'green-dominant' : 'blue-cyan-dominant'
}

export function resolveFilterScene(f: ImageFeatures, type: string, hint: FilterScene | 'auto' = 'auto') {
  let scene: FilterScene = 'everyday'
  let sceneReason = '使用一般光照场景，已结合原图亮度和彩度'
  const hueScene = dominantHue(f)
  // Highlights near the right end can coexist with substantial contrast even when RMS is below .58.
  const highlightTail = f.luminanceHistogram.slice(-3).reduce((sum,share)=>sum+share,0)
  if (hint !== 'auto' && Object.hasOwn(scenes, hint)) {
    scene = hint
    sceneReason = '采用调用方指定的场景'
  } else if (type === 'person') {
    scene = 'portrait'
    sceneReason = '主体被标注为人物'
  } else if (f.brightness < 0.30) {
    scene = 'night'
    sceneReason = '原图平均亮度仅 ' + Math.round(f.brightness * 100) + '%'
  } else if (f.contrast > 0.58 || (f.contrast >= .49 && highlightTail >= .07)) {
    scene = 'high-contrast'
    sceneReason = '原图亮度对比度 ' + Math.round(f.contrast * 100) + '%，高亮端像素 ' + Math.round(highlightTail * 100) + '%'
  } else if (hueScene && f.hueCoverage) {
    scene = hueScene
    const area = hueScene === 'green-dominant' ? f.hueCoverage.green : f.hueCoverage.blueCyan
    sceneReason = (hueScene === 'green-dominant' ? '绿色' : '蓝青色') + '像素占全部可见面积 ' + Math.round(area * 100) + '%'
  } else if (f.warmth > 0.14) {
    scene = 'warm-light'
    sceneReason = '原图红蓝均值差为 ' + f.warmth.toFixed(2)
  }
  return { scene, sceneReason, sceneLabel: scenes[scene].label, suitable: scenes[scene].suitable }
}

export function sceneFit(context: ReturnType<typeof resolveFilterScene>, presetId: PresetId, f: ImageFeatures, trial: FilterTrialMetrics) {
  const dominant = context.scene === 'green-dominant' || context.scene === 'blue-cyan-dominant'
  if (!dominant) return { score: context.suitable.includes(presetId) ? 100 : 55, weight: .08 }
  // These views are identified by actual color coverage. Keep an unchanged look competitive,
  // and favor restrained neutral/cool treatments that preserve the dominant color family.
  const base = context.suitable.includes(presetId) ? 100 : presetId === 'standard' ? 82 : 50
  let penalty = 0
  if (f.saturation >= .50) penalty += Math.min(30, Math.max(0, trial.saturationDelta - .025) * 200)
  if (f.warmth <= -.12) penalty += Math.min(18, Math.max(0, -trial.warmthDelta - .04) * 150)
  return { score: Math.round(Math.max(0, base - penalty) * 10) / 10, weight: .15 }
}
