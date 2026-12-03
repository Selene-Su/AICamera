import type { AspectRatio } from '../../../shared/types/composition.types'
import type { NormalizedRect } from '../../../shared/types/image.types'
import { clamp, EPSILON, isNormalizedRect, subjectRetention } from './cropConstraint'

export const ASPECT_RATIOS: readonly AspectRatio[] = ['1:1', '4:5', '5:4', '16:9', '4:3']
const SCALES = [1, 0.92, 0.82, 0.7, 0.58, 0.46]
const HORIZONTAL_ANCHORS = [0.5, 1 / 3, 2 / 3, 0.25, 0.75]
const VERTICAL_ANCHORS = [0.5, 1 / 3, 2 / 3]

/** Use the decoded photo's exact ratio, including portrait and nonstandard sensors or exports. */
export function sourceAspectRatio(width: number, height: number): AspectRatio {
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width < 1 || height < 1) {
    throw new RangeError('需要有效的原图像素尺寸。')
  }
  let divisor = width, remainder = height
  while (remainder > 0) {
    const next = divisor % remainder
    divisor = remainder
    remainder = next
  }
  return `${width / divisor}:${height / divisor}`
}

export function supportsCropRatio(width: number, height: number, ratio: AspectRatio) {
  return ASPECT_RATIOS.includes(ratio) || ratio === sourceAspectRatio(width, height)
}

/** Position on the pixel grid when possible. Preserve a complete subject on each feasible axis. */
function startOfCrop(frame: number, length: number, left: number, right: number, anchor: number): number {
  const lo = Math.max(0, Math.ceil(right - length - EPSILON))
  const hi = Math.min(frame - length, Math.floor(left + EPSILON))
  const ideal = Math.round((left + right) / 2 - anchor * length)
  return lo <= hi ? clamp(ideal, lo, hi) : clamp(ideal, 0, frame - length)
}

export function generateCrops(width: number, height: number, subject: NormalizedRect, ratio: AspectRatio): NormalizedRect[] {
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width < 1 || height < 1 || !isNormalizedRect(subject)) {
    throw new Error('输入需要正整数图像尺寸和有效的归一化主体框。')
  }
  if (!supportsCropRatio(width, height, ratio)) throw new Error('暂不支持这个构图比例。')
  const [a, b] = ratio.split(':').map(Number)
  const largestUnit = Math.floor(Math.min(width / a, height / b))
  if (largestUnit < 1) return []
  const subjectWidth = subject.width * width, subjectHeight = subject.height * height
  const smallestSafeUnit = Math.ceil(Math.max(subjectWidth / a, subjectHeight / b) - EPSILON)
  const units = new Set(SCALES.map(scale => Math.max(1, Math.round(largestUnit * scale))))
  if (smallestSafeUnit <= largestUnit) units.add(smallestSafeUnit)
  const rects = new Map<string, NormalizedRect>()
  function add(x: number, y: number, w: number, h: number) {
    const key = [x, y, w, h].join(',')
    rects.set(key, { x: x / width, y: y / height, width: w / width, height: h / height })
  }
  for (const unit of units) {
    const w = a * unit, h = b * unit
    for (const ax of HORIZONTAL_ANCHORS) {
      const x = startOfCrop(width, w, subject.x * width, subject.x * width + subjectWidth, ax)
      for (const ay of VERTICAL_ANCHORS) {
        const y = startOfCrop(height, h, subject.y * height, subject.y * height + subjectHeight, ay)
        add(x, y, w, h)
      }
    }
  }
  // Near a frame edge, several ideal anchors can coincide. Probe adjacent integer placements
  // and sizes when there are still unused complete crops that the artistic anchors missed.
  if ([...rects.values()].filter(r => subjectRetention(r, subject) >= 1 - EPSILON).length < 3) {
    for (let unit = largestUnit; unit >= Math.max(1, smallestSafeUnit, largestUnit - 2); unit--) {
      const w = a * unit, h = b * unit
      const left = Math.max(0, Math.ceil((subject.x + subject.width) * width - w - EPSILON))
      const top = Math.max(0, Math.ceil((subject.y + subject.height) * height - h - EPSILON))
      const right = Math.min(width - w, Math.floor(subject.x * width + EPSILON))
      const bottom = Math.min(height - h, Math.floor(subject.y * height + EPSILON))
      if (left > right || top > bottom) continue
      for (const x of new Set([left, Math.min(left + 1, right), right])) {
        for (const y of new Set([top, Math.min(top + 1, bottom), bottom])) add(x, y, w, h)
      }
    }
  }
  return [...rects.values()]
}
