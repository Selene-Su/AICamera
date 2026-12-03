import { EPSILON, MIN_CROP_SHORT_SIDE, isNormalizedRect } from './algorithms/cropConstraint'
import { DEFAULT_ZOOM_RATIOS } from './algorithms/zoomCandidates'
import type { ZoomCandidate } from './algorithms/zoomCandidates'
import type { BRequest, SpatialGuidance } from '../../shared/types/api.types'
import type { ZoomCapabilities } from '../../shared/types/composition.types'
import type { NormalizedRect } from '../../shared/types/image.types'

/** B v2's free-window track. The whole selected subject must fit, including a safety margin. */
export function offsetWindows(request: BRequest, caps: ZoomCapabilities = {}): NormalizedRect[] {
  const box = request.subject.bbox
  const shortSide = Math.min(request.image.width, request.image.height)
  const supported = caps.supportedZoomRatios ?? DEFAULT_ZOOM_RATIOS
  const windows: NormalizedRect[] = []
  for (const zoom of [1.25, 1.5, 2]) {
    if (!supported.includes(zoom) || zoom > (caps.maxZoomRatio ?? Infinity) ||
      shortSide / zoom < MIN_CROP_SHORT_SIDE) continue
    const size = 1 / zoom
    for (const ax of [1/3, 2/3]) for (const ay of [1/3, 2/3]) {
      const x = box.x + box.width/2 - ax*size
      const y = box.y + box.height/2 - ay*size
      const crop = {x, y, width: size, height: size}
      const mx = Math.max(.04*size, .05*box.width), my = Math.max(.04*size, .05*box.height)
      if (isNormalizedRect(crop) && x <= box.x - mx + EPSILON && y <= box.y - my + EPSILON &&
          x + size >= box.x + box.width + mx - EPSILON && y + size >= box.y + box.height + my - EPSILON) windows.push(crop)
    }
  }
  return windows
}

/** Select the highest final score. Equal scores prefer the smaller camera movement. */
export function chooseOffset(centers: ZoomCandidate[], offsets: ZoomCandidate[]): SpatialGuidance | null {
  const center = Math.max(...centers.map(row => row.score))
  const movement = (crop: NormalizedRect) => Math.hypot(crop.x+crop.width/2-.5, crop.y+crop.height/2-.5)
  const winner = [...offsets].sort((a,b) => b.score-a.score || movement(a.crop)-movement(b.crop))[0]
  if (!winner || !Number.isFinite(center) || !(winner.score > center)) return null
  const {x,y,width,height} = winner.crop
  const dx = x + width/2 - .5, dy = y + height/2 - .5
  const direction = Math.abs(dx) >= Math.abs(dy) ? (dx > 0 ? 'MOVE_RIGHT' : 'MOVE_LEFT')
    : (dy > 0 ? 'MOVE_DOWN' : 'MOVE_UP')
  return {targetBox:[x,y,width,height], targetZoomRatio:winner.zoomRatio, direction,
    compositionScore:winner.score, scoreGain:Number((winner.score-center).toFixed(2))}
}
