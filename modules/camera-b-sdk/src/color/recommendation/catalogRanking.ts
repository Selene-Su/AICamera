import type { FilterStyle } from '../library/catalog/types'
import type { FilterCandidate, FilterDiagnostics, FilterTrialMetrics } from '../../shared/types/filter.types'
import type { ImageFeatures } from '../../shared/types/image.types'
import { evaluateTrialQuality } from './filterTrial'
import { candidateLookId } from './filterRecommender'
import { resolveFilterScene } from './filterContext'

const unit = (n: number) => Math.min(1, Math.max(0, n))
const rounded = (n: number) => Math.round(n * 10) / 10
const pct = (n: number) => (n * 100).toFixed(1) + '%'
type Scene = ReturnType<typeof resolveFilterScene>

const relatedTags: Record<Scene['scene'], RegExp> = {
  portrait: /portrait|人像|人物|肤色/,
  night: /night|低光|夜|暗光/,
  'warm-light': /warm-light|暖|夕阳|日落|金色时刻/,
  'high-contrast': /high-contrast|高反差|高对比/,
  landscape: /landscape|风景|山水|景观/,
  'green-dominant': /green-dominant|绿|植被/,
  'blue-cyan-dominant': /blue-cyan-dominant|蓝|青|冷色/,
  everyday: /everyday|日常|通用|自然光/,
}

type ScoredStyle = Pick<FilterStyle, 'id' | 'name' | 'englishName' | 'tags' | 'recommendedScenes' | 'defaultFilterConfig'>
  & {category: string}

function fitScene(style: ScoredStyle, context: Scene, f: ImageFeatures): number {
  const tags = style.recommendedScenes.join(' ').toLowerCase()
  let score = relatedTags[context.scene].test(tags) ? 96 : 62
  if (score === 62 && (context.scene === 'green-dominant' || context.scene === 'blue-cyan-dominant') && /landscape|风景/.test(tags)) score = 80
  // Monochrome removes color information. Prefer it automatically on near-achromatic images.
  if (isSingleTone(style)) {
    const colorfulArea = f.hueCoverage?.chromatic ?? f.saturation
    score -= 38 * unit((colorfulArea - .06) / .30)
  }
  return rounded(Math.max(0, score))
}

function isSingleTone(style: ScoredStyle): boolean {
  return style.category === 'Monochrome' || /棕褐|单色|sepia/i.test(style.tags.join(' '))
}

function photographicMatch(f: ImageFeatures, trial: FilterTrialMetrics, context: Scene) {
  const night = context.scene === 'night'
  const darkMass = f.luminanceHistogram.slice(0,5).reduce((sum,n)=>sum+n,0)
  const pointLit = night && darkMass >= .45
  const expectedLight = pointLit ? .01 : Math.max(-.035, Math.min(night ? .07 : .045, (.48 - f.brightness) * (night ? .22 : .12)))
  const expectedSpan = Math.max(-.05, Math.min(.075, (.44 - f.contrast) * .34))
  const expectedSat = Math.max(-.055, Math.min(night ? .01 : .06, (.40 - f.saturation) * .25))
  const fit = (actual: number, desired: number, tolerance: number) => 1 - unit(Math.abs(actual - desired) / tolerance)
  let matchScore = 100 * (
    .42 * fit(trial.brightnessDelta ?? 0, expectedLight, .16)
    + .32 * fit(trial.luminanceSpanDelta ?? -trial.dynamicRangeLoss, expectedSpan, .32)
    + .26 * fit(trial.saturationDelta, expectedSat, .30)
  )
  // Extensive very dark areas with isolated light sources should keep a dark floor.
  // A more evenly illuminated dim street can instead benefit from a modest exposure lift.
  if (pointLit && trial.darkFloorLift != null) {
    matchScore = .60 * matchScore + 40 * fit(trial.darkFloorLift,.004,.075)
  }
  // A small but visible transformation earns credit; excessive movement is attenuated again.
  const target = context.scene === 'portrait' || f.saturation > .63 ? .045 : night ? .070 : .060
  const delta = trial.colourChange
  const visible = delta < target ? unit(delta / target) : 1 - unit((delta - target) / .20)
  const dominantPreservation = 1 - unit((trial.dominantShift - .105) / .20)
  let effect = .82 * visible + .18 * dominantPreservation
  if (context.scene === 'portrait') {
    const natural = trial.skinShift === null ? 1 - unit((trial.regionShifts.subject ?? delta) / .16)
      : 1 - unit(Math.max(0,trial.skinShift - .018) / .10)
    effect = .65 * effect + .35 * natural
  } else if (['landscape','blue-cyan-dominant','green-dominant','high-contrast'].includes(context.scene)) {
    // Midtone separation is a global tonal proxy. It measures no local sharpening or semantic detail.
    const targetMidtoneGain = f.contrast < .5 ? .045 : .012
    const layering = fit(trial.midtoneSpanDelta ?? 0,targetMidtoneGain,.16)
    effect = .68 * effect + .32 * layering
  }
  return {matchScore:rounded(matchScore), effectScore:rounded(100 * effect)}
}

function protection(style: ScoredStyle, m: FilterTrialMetrics, f: ImageFeatures, context: Scene) {
  const night = context.scene === 'night'
  const darkArea = m.darkLowChromaArea ?? 0, newCast = m.darkLowChromaCastGain ?? 0
  const severity: [number,string][] = [
    [unit((m.newHighlightClip - .028) / .16), '新增近白像素 ' + pct(m.newHighlightClip)],
    [unit((m.newShadowClip - (night ? .018 : .04)) / (night ? .12 : .2)), '新增近黑像素 ' + pct(m.newShadowClip)],
    [unit((m.newOversaturation - .12) / .35), '新增高饱和像素 ' + pct(m.newOversaturation)],
    [unit(((m.skinRisk ?? 0) - .20) / .55), '人物框近肤色偏移 ' + (m.skinRisk ?? 0).toFixed(2)],
    [unit((newCast - .022) / .105) * unit(darkArea / .5),
      '原图低彩暗部占 ' + pct(darkArea) + '，其新增色偏幅度 ' + pct(newCast)],
  ]
  const [risk, label] = severity.reduce((best, item) => item[0] > best[0] ? item : best)
  // Intentional effects remain available in the full list. They need stronger evidence before auto-application.
  const infrared = /红外|infrared|\binfra\b/i.test([style.englishName,style.name,...style.tags].join(' '))
  const colorImportance = unit(((f.hueCoverage?.chromatic ?? f.saturation) - .05) / .35)
  const intentPenalty = infrared ? 24 : isSingleTone(style) ? 12 * colorImportance : 0
  const unsupportedSkin = m.skinStatus === 'insufficient' ? 6 * unit((m.regionShifts.subject ?? m.colourChange) / .14) : 0
  return {
    riskPenalty:rounded(30 * risk + intentPenalty + unsupportedSkin),
    caution: risk > .08 ? label : infrared ? '红外风格色调变化较强'
      : isSingleTone(style) && colorImportance > .5 ? '单色处理会舍去原有主色' : '',
  }
}

export function scoreCatalogLook(style: ScoredStyle, features: ImageFeatures, context: Scene, trial: FilterTrialMetrics): FilterCandidate {
  const {qualityScore,qualityLabel} = evaluateTrialQuality(trial)
  const {matchScore,effectScore} = photographicMatch(features,trial,context)
  const sceneScore = fitScene(style,context,features)
  const {riskPenalty,caution} = protection(style,trial,features,context)
  const baseScore = rounded(Math.max(0, .32 * qualityScore + .28 * matchScore + .25 * effectScore + .15 * sceneScore - riskPenalty))
  const effect = trial.colourChange < .015 ? '接近原色' : '全图色彩变化 ' + pct(trial.colourChange)
  const light = trial.brightnessDelta ?? 0
  const exposure = Math.abs(light) < .015 ? '整体亮度接近原图' : (light > 0 ? '整体提亮 ' : '整体压暗 ') + pct(Math.abs(light))
  const landscape = ['landscape','blue-cyan-dominant','green-dominant'].includes(context.scene)
  const midtones = trial.midtoneSpanDelta ?? 0
  const intent = context.scene === 'portrait'
    ? (trial.skinStatus === 'measured' ? '人物框近肤色色差 ' + pct(trial.skinShift ?? 0) : '近肤色样本不足，参照主体区域变化')
    : landscape ? '中间调亮度跨度' + (midtones < 0 ? '收窄 ' : '扩大 ') + pct(Math.abs(midtones)) : exposure
  const baseReason = context.sceneLabel + '，' + effect + '，' + intent + '。' + (caution || qualityLabel) + '。'
  const diagnostics: FilterDiagnostics = {
    ...trial,scene:context.scene,sceneReason:context.sceneReason,sceneLabel:context.sceneLabel,
    matchScore,effectScore,sceneScore,qualityScore,qualityLabel,riskPenalty,styleCategory:style.category,
    baseScore,baseReason,preference:'balanced',preferenceAdjustment:0,
  }
  return { lookId:style.id,presetId:style.defaultFilterConfig.presetId,score:baseScore,reason:baseReason,
    defaultFilterConfig:{...style.defaultFilterConfig},diagnostics }
}

function meanRgbDistance(a: string, b: string): number {
  const av = Number.parseInt(a.slice(1),16), bv = Number.parseInt(b.slice(1),16)
  return Math.hypot((av >> 16)-(bv >> 16), ((av >> 8)&255)-((bv >> 8)&255), (av&255)-(bv&255)) / (Math.sqrt(3)*255)
}

/** Compare the output RGB of the same five source color regions to suppress near-identical variants. */
function similarityPenalty(a: FilterCandidate, b: FilterCandidate) {
  const x = a.diagnostics, y = b.diagnostics
  if (!x || !y) return 0
  let difference = 0, area = 0
  for (const group of x.dominantColorShifts) {
    const pair = y.dominantColorShifts.find(other=>other.sourceColor === group.sourceColor)
    if (pair) { difference += group.share * meanRgbDistance(group.outputColor,pair.outputColor); area += group.share }
  }
  if (!area) return 0
  const sameCategory = x.styleCategory && x.styleCategory === y.styleCategory
  return 16 * (1 - unit((difference / area) / .07)) + (sameCategory ? 2 : 0)
}

/** Full ranking stays in score order. The three suggested alternatives are selected separately. */
export function selectDiverseFilterIds(ranked: readonly FilterCandidate[], limit=3): string[] {
  if (!ranked.length || limit <= 0) return []
  const chosen = [ranked[0]]
  const measured = ranked[0].diagnostics?.aesthetic !== undefined
  const remaining = ranked.slice(1).filter(c=>!measured || c.diagnostics?.aesthetic !== undefined)
  while (chosen.length < limit && remaining.length) {
    let best = 0, bestValue = -Infinity
    for (let i=0;i<remaining.length;i++) {
      const candidate = remaining[i]
      const value = candidate.score - Math.max(...chosen.map(item=>similarityPenalty(item,candidate)))
      if (value > bestValue) { best=i;bestValue=value }
    }
    chosen.push(remaining.splice(best,1)[0])
  }
  return chosen.map(candidateLookId)
}
