import type { NormalizedRect } from '../../../shared/types/image.types'
import { clamp } from '../../../shared/math/clamp'

export const EPSILON = 1e-9
export const MIN_CROP_SHORT_SIDE = 480
export { clamp }

export function isNormalizedRect(rect: NormalizedRect): boolean {
  return !!rect && [rect.x, rect.y, rect.width, rect.height].every(Number.isFinite)
    && rect.x >= 0 && rect.y >= 0 && rect.width > 0 && rect.height > 0
    && rect.x + rect.width <= 1 + EPSILON && rect.y + rect.height <= 1 + EPSILON
}

function overlapArea(a: NormalizedRect, b: NormalizedRect): number {
  const w = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x)
  const h = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y)
  return Math.max(0, w) * Math.max(0, h)
}

export function subjectRetention(crop: NormalizedRect, subject: NormalizedRect): number {
  return clamp(overlapArea(crop, subject) / (subject.width * subject.height))
}

export function intersectionOverUnion(a: NormalizedRect, b: NormalizedRect): number {
  const overlap = overlapArea(a, b)
  return overlap / (a.width * a.height + b.width * b.height - overlap)
}

/** Smallest axis-aligned box that contains all supplied crops. */
export function coverageRect(crops: readonly NormalizedRect[]): NormalizedRect | null {
  if (crops.length === 0) return null
  const left = Math.min(...crops.map(c => c.x)), top = Math.min(...crops.map(c => c.y))
  const right = Math.max(...crops.map(c => c.x + c.width)), bottom = Math.max(...crops.map(c => c.y + c.height))
  return { x: left, y: top, width: right - left, height: bottom - top }
}

export function viewportForZoom(zoom: number): NormalizedRect {
  if (!Number.isFinite(zoom) || zoom < 1) throw new Error('变焦倍率必须为至少 1 的有限数值。')
  const size = 1 / zoom
  return { x: (1 - size) / 2, y: (1 - size) / 2, width: size, height: size }
}

/** Downward rounding keeps the exported two-decimal recommendation inside the safe viewport. */
export function safeCenterZoom(rect: NormalizedRect): number {
  const radius = Math.max(0.5 - rect.x, rect.x + rect.width - 0.5, 0.5 - rect.y, rect.y + rect.height - 0.5)
  return Math.floor(clamp(1 / (2 * radius), 1, 2) * 100 + 1e-9) / 100
}
