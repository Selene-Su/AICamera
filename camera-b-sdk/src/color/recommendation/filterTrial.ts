import type { FilterConfig, FilterTrialMetrics, PresetId } from '../../shared/types/filter.types'
import type { NormalizedRect } from '../../shared/types/image.types'
import { relativeLuma, hsvSaturation, type ImageSample } from '../../image/analysis'
import { FILTER_PRESETS } from './filterLibrary'

export type TrialImages = ReadonlyMap<PresetId, Uint8ClampedArray>
export type TrialMeasurements = Partial<Record<PresetId, FilterTrialMetrics>>

/** Each look starts from exactly the same pixels, with the same default config used in the editor. */
export function renderFilterTrials(source: ImageSample, apply: (data: Uint8ClampedArray, config: FilterConfig) => void): TrialImages {
  const trials = new Map<PresetId, Uint8ClampedArray>()
  for (const preset of FILTER_PRESETS) {
    const output = source.data.slice()
    apply(output, preset.defaultFilterConfig)
    trials.set(preset.presetId, output)
  }
  return trials
}

const RGB_SPAN = 255 * Math.sqrt(3)
const unit = (value: number) => Math.max(0, Math.min(1, value))
const percentChange = (v: number) => Math.round(100 * v) + '%'

function clipMask(r: number, g: number, b: number): number {
  return Number(r <= 2) | (Number(g <= 2) << 1) | (Number(b <= 2) << 2)
    | (Number(r >= 253) << 3) | (Number(g >= 253) << 4) | (Number(b >= 253) << 5)
}

function percentile(hist: Float64Array, total: number, fraction: number): number {
  let sum = 0
  for (let i = 0; i < hist.length; i++) {
    sum += hist[i]
    if (sum >= total * fraction) return i / (hist.length - 1)
  }
  return 1
}

/** A deliberately broad warm-chroma pixel proxy inside the annotated person box, not a face detector. */
function possibleSkin(r: number, g: number, b: number, y: number): boolean {
  const cb = 128 - 0.1687 * r - 0.3313 * g + 0.5 * b
  const cr = 128 + 0.5 * r - 0.4187 * g - 0.0813 * b
  return y > 0.06 && y < 0.95 && cb >= 75 && cb <= 129 && cr >= 133 && cr <= 177
}

function hex(r: number, g: number, b: number, weight: number): string {
  return '#' + [r, g, b].map(value => Math.round(value / weight).toString(16).padStart(2, '0')).join('')
}

interface ColorRegion {
  weight: number
  change: number
  r: number; g: number; b: number
  rr: number; gg: number; bb: number
}

export function measureFilterTrial(sample: ImageSample, output: Uint8ClampedArray, box: NormalizedRect, type: string): FilterTrialMetrics {
  const source = sample.data
  if (sample.width * sample.height * 4 !== source.length || output.length !== source.length) {
    throw new Error('试渲染必须与原图缩略图逐像素对齐。')
  }
  const fromHist = new Float64Array(256), toHist = new Float64Array(256)
  const colors = new Map<number, ColorRegion>()
  let weightSum = 0, change = 0, warmthDelta = 0, satDelta = 0, brightnessChange = 0
  let highlights = 0, shadows = 0, channels = 0, saturated = 0
  let newHighlights = 0, newShadows = 0, newChannels = 0, newSat = 0
  let subjectWeight = 0, subjectChange = 0, skinWeight = 0, skinChange = 0, skinSamples = 0
  let floorWeight = 0, floorShift = 0
  let quietDarkWeight = 0, quietDarkCastGain = 0
  const left = box.x * sample.width, top = box.y * sample.height
  const right = (box.x + box.width) * sample.width, bottom = (box.y + box.height) * sample.height
  for (let i = 0; i < source.length; i += 4) {
    const w = source[i + 3] / 255
    if (!w) continue
    const r = source[i], g = source[i + 1], b = source[i + 2]
    const rr = output[i], gg = output[i + 1], bb = output[i + 2]
    const dr = rr - r, dg = gg - g, db = bb - b
    const distance = Math.hypot(dr, dg, db) / RGB_SPAN
    const y = relativeLuma(r, g, b), yy = relativeLuma(rr, gg, bb)
    const sat = hsvSaturation(r, g, b), ss = hsvSaturation(rr, gg, bb)
    const mask = clipMask(r, g, b), newMask = clipMask(rr, gg, bb)
    weightSum += w
    change += w * distance
    warmthDelta += w * (dr - db) / 255
    satDelta += w * (ss - sat)
    brightnessChange += w * (yy - y)
    if (y <= .045) { floorWeight += w; floorShift += w * (yy - y) }
    // Use absolute chroma in shadows. HSV saturation becomes unstable near the black point.
    if (y <= .28 && Math.max(r,g,b) - Math.min(r,g,b) <= 32 + 40 * y) {
      const before = Math.hypot(r-g,b-g), after = Math.hypot(rr-gg,bb-gg)
      const shift = Math.hypot(dr-dg,db-dg)
      // Ignore a straight reduction of an existing cast; a new tint or hue reversal still counts.
      quietDarkCastGain += w * Math.max(0,shift - Math.max(0,before-after)) / (255 * Math.SQRT2)
      quietDarkWeight += w
    }
    fromHist[Math.round(y * 255)] += w
    toHist[Math.round(yy * 255)] += w
    if (yy >= 0.98) { highlights += w; if (y < 0.98) newHighlights += w }
    if (yy <= 0.02) { shadows += w; if (y > 0.02) newShadows += w }
    if (newMask) channels += w
    if (newMask & ~mask) newChannels += w
    if (ss >= 0.94) { saturated += w; if (sat < 0.94) newSat += w }

    // Bins are defined on source colors once conceptually: follow the *same locations* in this output.
    const key = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5)
    let group = colors.get(key)
    if (!group) { group = { weight: 0, change: 0, r: 0, g: 0, b: 0, rr: 0, gg: 0, bb: 0 }; colors.set(key, group) }
    group.weight += w; group.change += w * distance
    group.r += w * r; group.g += w * g; group.b += w * b
    group.rr += w * rr; group.gg += w * gg; group.bb += w * bb

    const px = (i / 4) % sample.width + 0.5, py = Math.floor(i / 4 / sample.width) + 0.5
    if (px >= left && px < right && py >= top && py < bottom) {
      subjectWeight += w
      subjectChange += w * distance
      if (type === 'person' && possibleSkin(r, g, b, y)) {
        skinSamples++
        skinWeight += w
        // Separating chroma from brightness avoids counting a simple exposure change as a hue rotation.
        const chromaShift = Math.hypot(dr - dg, db - dg) / (255 * Math.SQRT2)
        skinChange += w * (0.75 * chromaShift + 0.25 * Math.abs(yy - y))
      }
    }
  }
  if (!weightSum) throw new Error('不能评估完全透明的试片。')
  const dominant = [...colors.values()].sort((a, b) => b.weight - a.weight).slice(0, 5)
  const dominantColorShifts = dominant.map(c => ({
    sourceColor: hex(c.r, c.g, c.b, c.weight), outputColor: hex(c.rr, c.gg, c.bb, c.weight),
    share: c.weight / weightSum, shift: c.change / c.weight,
  }))
  const dominantWeight = dominant.reduce((sum, c) => sum + c.weight, 0)
  const span = (hist: Float64Array) => percentile(hist, weightSum, 0.95) - percentile(hist, weightSum, 0.05)
  const hasSkin = skinWeight >= 12 && skinWeight >= subjectWeight * 0.025
  const skinShift = hasSkin ? skinChange / skinWeight : null
  const backgroundWeight = Math.max(0, weightSum - subjectWeight)
  const luminanceSpanDelta = span(toHist) - span(fromHist)
  const midSpan = (hist: Float64Array) => percentile(hist, weightSum, .75) - percentile(hist, weightSum, .25)
  return {
    highlightClip: highlights / weightSum, shadowClip: shadows / weightSum, channelClip: channels / weightSum,
    oversaturation: saturated / weightSum, newHighlightClip: newHighlights / weightSum,
    newShadowClip: newShadows / weightSum, newChannelClip: newChannels / weightSum, newOversaturation: newSat / weightSum,
    dynamicRangeLoss: Math.max(0, -luminanceSpanDelta), colourChange: change / weightSum,
    brightnessDelta: brightnessChange / weightSum, luminanceSpanDelta, midtoneSpanDelta: midSpan(toHist) - midSpan(fromHist),
    darkFloorLift: floorWeight >= 8 ? floorShift / floorWeight : null,
    darkLowChromaArea:quietDarkWeight / weightSum, darkLowChromaCastGain:quietDarkWeight >= 8 ? quietDarkCastGain / quietDarkWeight : null,
    warmthDelta: warmthDelta / weightSum, saturationDelta: satDelta / weightSum,
    dominantColorShifts, dominantShift: dominant.reduce((sum, c) => sum + c.change, 0) / dominantWeight,
    regionShifts: {
      subject: subjectWeight > 0 ? subjectChange / subjectWeight : null,
      background: backgroundWeight > 1e-9 ? Math.max(0, change - subjectChange) / backgroundWeight : null,
    },
    skinStatus: type !== 'person' ? 'not-applicable' : hasSkin ? 'measured' : 'insufficient',
    skinSamples, skinShift, skinRisk: skinShift === null ? null : unit((skinShift - 0.035) / 0.14),
  }
}

export function evaluateTrialQuality(m: FilterTrialMetrics) {
  const penalties: [string, number][] = [
    ['新增亮部剪切 ' + percentChange(m.newHighlightClip), 22 * unit(m.newHighlightClip / .12)],
    ['新增暗部剪切 ' + percentChange(m.newShadowClip), 18 * unit(m.newShadowClip / .12)],
    ['新增通道触边 ' + percentChange(m.newChannelClip), 16 * unit(m.newChannelClip / .30)],
    ['新增高饱和像素 ' + percentChange(m.newOversaturation), 10 * unit(m.newOversaturation / .35)],
    ['亮度跨度收窄 ' + percentChange(m.dynamicRangeLoss), 16 * unit(m.dynamicRangeLoss / .35)],
    ['人物框内近肤色样本偏移', 18 * (m.skinRisk ?? 0)],
  ]
  const qualityScore = Math.round((100 - penalties.reduce((sum, [, n]) => sum + n, 0)) * 10) / 10
  const primary = penalties.reduce((best, item) => item[1] > best[1] ? item : best)
  const qualityLabel = primary[1] >= 2 ? primary[0] : '新增剪切与色彩风险较低'
  return { qualityScore, qualityLabel }
}
