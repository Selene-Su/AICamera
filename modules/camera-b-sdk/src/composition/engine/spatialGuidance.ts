import { EPSILON } from './algorithms/cropConstraint'
import { framingZooms, type ZoomCandidate } from './algorithms/zoomCandidates'
import type { BRequest, SpatialGuidance } from '../../shared/types/api.types'
import type { ZoomCapabilities } from '../../shared/types/composition.types'
import type { NormalizedRect } from '../../shared/types/image.types'

/** Place the subject within the destination photograph while keeping all visible edges and margins. */
export function offsetWindows(request: BRequest, caps: ZoomCapabilities = {}, trace?: (stage:string, row:unknown)=>void): NormalizedRect[] {
  const box = request.subject.bbox
  const cx = box.x + box.width/2, cy = box.y + box.height/2
  const windows: NormalizedRect[] = []
  for (const zoom of framingZooms(request,caps)) {
    if (zoom === request.image.zoomRatio) continue
    const size = request.image.zoomRatio / zoom
    const mx = Math.max(.04*size, .05*box.width), my = Math.max(.04*size, .05*box.height)
    const left = Math.max(0,box.x + box.width + mx - size), right = Math.min(1-size,box.x-mx)
    const top = Math.max(0,box.y + box.height + my - size), bottom = Math.min(1-size,box.y-my)
    if (left > right + EPSILON || top > bottom + EPSILON) {
      trace?.('rejected', {zoom, reason:'subject-margin', left, right, top, bottom})
      continue
    }
    const placements = [[.5,.5],[1/3,1/3],[2/3,1/3],[1/3,2/3],[2/3,2/3]]
    // Also keep the existing left/right and vertical relationship to the surroundings.
    placements.push([cx,cy])
    for (const [ax,ay] of placements) {
      const x = Math.min(right, Math.max(left, cx - ax*size))
      const y = Math.min(bottom, Math.max(top, cy - ay*size))
      if (Math.hypot(x+size/2-.5,y+size/2-.5) < .015*size ||
          windows.some(r => r.width === size && Math.hypot(r.x-x,r.y-y) < .025*size)) {
        trace?.('rejected', {crop:{x,y,width:size,height:size}, zoom, reason:'center-or-duplicate'})
        continue
      }
      windows.push({x,y,width:size,height:size})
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
