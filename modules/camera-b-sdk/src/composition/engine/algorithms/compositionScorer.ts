import type { ScoreBreakdown } from '../../../shared/types/composition.types'
import type { NormalizedRect } from '../../../shared/types/image.types'
import { clamp, subjectRetention } from './cropConstraint'

export const SCORE_WEIGHTS: Readonly<ScoreBreakdown> = {
  subjectRetention: 0.34, ruleOfThirds: 0.13, subjectOccupancy: 0.20,
  headroom: 0.12, visualBalance: 0.09, cropQuality: 0.12,
}

function relativeCenter(crop: NormalizedRect, box: NormalizedRect): [number, number] {
  return [(box.x + box.width / 2 - crop.x) / crop.width, (box.y + box.height / 2 - crop.y) / crop.height]
}

export function scoreRetention(crop: NormalizedRect, box: NormalizedRect): number {
  return subjectRetention(crop, box)
}

export function scoreThirds(crop: NormalizedRect, box: NormalizedRect): number {
  const [x, y] = relativeCenter(crop, box)
  const dx = Math.min(Math.abs(x - 1 / 3), Math.abs(x - 2 / 3))
  const dy = Math.min(Math.abs(y - 1 / 3), Math.abs(y - 2 / 3))
  return clamp(1 - Math.hypot(dx, dy) / 0.47)
}

export function scoreOccupancy(crop: NormalizedRect, box: NormalizedRect, label: string): number {
  const extent = label === 'person' ? box.height / crop.height : Math.max(box.width / crop.width, box.height / crop.height)
  const target = label === 'person' ? 0.66 : label === 'animal' ? 0.60 : 0.53
  return clamp(1 - Math.abs(extent - target) / target)
}

export function scoreHeadroom(crop: NormalizedRect, box: NormalizedRect, label: string): number {
  const spaceAbove = (box.y - crop.y) / crop.height
  return clamp(1 - Math.abs(spaceAbove - (label === 'person' ? 0.12 : 0.2)) / 0.36)
}

export function scoreBalance(crop: NormalizedRect, box: NormalizedRect): number {
  const [x, y] = relativeCenter(crop, box)
  return clamp(1 - Math.hypot(x - 0.5, y - 0.48) / 0.7)
}

export function scoreQuality(crop: NormalizedRect): number {
  return Math.sqrt(crop.width * crop.height)
}

export function scoreComposition(crop: NormalizedRect, box: NormalizedRect, label: string) {
  const scoreBreakdown: ScoreBreakdown = {
    subjectRetention: scoreRetention(crop, box), ruleOfThirds: scoreThirds(crop, box),
    subjectOccupancy: scoreOccupancy(crop, box, label), headroom: scoreHeadroom(crop, box, label),
    visualBalance: scoreBalance(crop, box), cropQuality: scoreQuality(crop),
  }
  const total = (Object.keys(SCORE_WEIGHTS) as (keyof ScoreBreakdown)[]).reduce(
    (sum, key) => sum + scoreBreakdown[key] * SCORE_WEIGHTS[key], 0)
  return { scoreBreakdown, score: Math.round(total * 1000) / 10 }
}
