import type { BRequest } from '../../../shared/types/api.types'
import type { CompositionCandidate, ZoomCapabilities } from '../../../shared/types/composition.types'
import { EPSILON, MIN_CROP_SHORT_SIDE, isNormalizedRect, viewportForZoom } from './cropConstraint'
import { sourceAspectRatio } from './cropGenerator'
import { scoreComposition } from './compositionScorer'

export const DEFAULT_ZOOM_RATIOS = [1, 1.25, 1.5, 2, 3] as const

export function validZoomCapabilities({supportedZoomRatios, maxZoomRatio, continuousZoom, sourceShortSide}: ZoomCapabilities) {
  return (supportedZoomRatios === undefined || (Array.isArray(supportedZoomRatios)
    && supportedZoomRatios.every(z => Number.isFinite(z) && z > 0)))
    && (maxZoomRatio === undefined || (Number.isFinite(maxZoomRatio) && maxZoomRatio > 0))
    && (continuousZoom === undefined || typeof continuousZoom === 'boolean')
    && (sourceShortSide === undefined || (Number.isSafeInteger(sourceShortSide) && sourceShortSide > 0))
}

export interface ZoomCandidate extends CompositionCandidate {
  zoomRatio: number
}

/** Absolute lens commands. Budget pixels in the reference viewport, independently of the model sample. */
export function framingZooms(request: BRequest, caps: ZoomCapabilities): number[] {
  const base = request.image.zoomRatio
  const shortSide = caps.sourceShortSide ?? Math.min(request.image.width, request.image.height)
  const limit = Math.min(caps.maxZoomRatio ?? Infinity, base * shortSide / MIN_CROP_SHORT_SIDE)
  if (limit <= base) return [base]
  if (caps.supportedZoomRatios || !caps.continuousZoom) {
    const stops = caps.supportedZoomRatios ?? DEFAULT_ZOOM_RATIOS
    return [base, ...[...new Set(stops)].filter(z => z > base && z <= limit).sort((a,b) => a-b)]
  }

  // Explore an environmental frame and two tighter subject sizes. A small subject may
  // reach the camera/pixel limit before any target extent, so sample the interval as well.
  const box = request.subject.bbox
  const extent = Math.max(box.width, box.height)
  if (extent >= .8) return [base]
  const fills = request.subject.label === 'person' ? [.44,.59,.71] : [.42,.63,.82]
  const tight = Math.min(limit, base * fills[2] / extent)
  if (tight <= base) return [base]
  // For a small off-centre subject the first fill-based zoom can already cut it off.
  // Sample a modest enlargement and the tightest centred crop with 4% breathing room.
  const margin = Math.min(box.x, box.y, 1-box.x-box.width, 1-box.y-box.height)
  const centered = base * .46 / Math.max(.001, .5-margin)
  const commands = [Math.min(tight,base*1.25), Math.min(tight,centered),
    Math.sqrt(base*tight), ...fills.map(fill => Math.min(tight,base*fill/extent))]
  const levels = [base]
  for (const command of commands.sort((a,b) => a-b)) {
    // Round down to hundredths without exceeding the requested pixel budget or lens range.
    const value = Math.floor(command * 100 + 1e-8) / 100
    if (value / levels[levels.length-1] >= 1.06) levels.push(value)
  }
  return levels
}

export function zoomCandidates(request: BRequest, caps: ZoomCapabilities = {}): ZoomCandidate[] {
  const {width,height} = request.image
  const {bbox,label} = request.subject
  if (!isNormalizedRect(bbox) || !validZoomCapabilities(caps) || !(request.image.zoomRatio > 0)) {
    throw new Error('构图需要有效的主体框、参考帧和设备倍率。')
  }
  const aspectRatio = sourceAspectRatio(width,height)
  const levels = framingZooms(request,caps)
  const candidates: ZoomCandidate[] = []
  for (const zoomRatio of levels) {
    const crop = viewportForZoom(zoomRatio/request.image.zoomRatio)
    if (crop.x > bbox.x + EPSILON || crop.y > bbox.y + EPSILON
      || crop.x + crop.width + EPSILON < bbox.x + bbox.width
      || crop.y + crop.height + EPSILON < bbox.y + bbox.height) continue
    const {score,scoreBreakdown} = scoreComposition(crop,bbox,label)
    const title = zoomRatio + '× 中心取景'
    candidates.push({id:request.frameId+'/zoom/'+zoomRatio, zoomRatio, label:title, aspectRatio, crop,
      coordinateSpace:'normalized-source-image',sourceFrameId:request.frameId,score,scoreBreakdown,
      subjectRetention:scoreBreakdown.subjectRetention,canApply:true,
      reason:title+'，主体完整，保留原画面面积 '+Math.round(100*crop.width*crop.height)+'%。'})
  }
  return candidates
}
