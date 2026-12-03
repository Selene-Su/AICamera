import type { BRequest } from '../../../shared/types/api.types'
import type { CompositionCandidate, ZoomCapabilities } from '../../../shared/types/composition.types'
import { EPSILON, MIN_CROP_SHORT_SIDE, isNormalizedRect, viewportForZoom } from './cropConstraint'
import { sourceAspectRatio } from './cropGenerator'
import { scoreComposition } from './compositionScorer'

export const DEFAULT_ZOOM_RATIOS = [1, 1.25, 1.5, 2, 3] as const

export function validZoomCapabilities({supportedZoomRatios, maxZoomRatio}: ZoomCapabilities) {
  return (supportedZoomRatios === undefined || (Array.isArray(supportedZoomRatios)
    && supportedZoomRatios.every(z => Number.isFinite(z) && z > 0)))
    && (maxZoomRatio === undefined || (Number.isFinite(maxZoomRatio) && maxZoomRatio >= 1))
}

export interface ZoomCandidate extends CompositionCandidate {
  zoomRatio: number
}

export function zoomCandidates(request: BRequest, caps: ZoomCapabilities = {}): ZoomCandidate[] {
  const {width,height} = request.image
  const {bbox,label} = request.subject
  if (!isNormalizedRect(bbox) || !validZoomCapabilities(caps) || request.image.zoomRatio !== 1) {
    throw new Error('中心变焦需要有效的主体框、1× 原帧和设备倍率。')
  }
  const aspectRatio = sourceAspectRatio(width,height)
  const shortSide = Math.min(width,height)
  const minimum = Math.min(MIN_CROP_SHORT_SIDE,shortSide)
  const levels = new Set([1,...(caps.supportedZoomRatios ?? DEFAULT_ZOOM_RATIOS)])
  const candidates: ZoomCandidate[] = []
  for (const zoomRatio of [...levels].sort((a,b) => a-b)) {
    if (zoomRatio < 1 || zoomRatio > (caps.maxZoomRatio ?? Infinity) || shortSide / zoomRatio < minimum) continue
    const crop = viewportForZoom(zoomRatio)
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
