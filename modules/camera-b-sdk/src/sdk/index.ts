import { MAX_IMAGE_PIXELS } from '../shared/constants/imageLimits'
import type { BPhotoResponse, PhotoRequest } from '../shared/types/api.types'
import { analysisFailure, analyzeFramePhoto, validPhotoRequest } from './zoomAnalysis'

import { assetDirectory, isCanvas, snapshot, validRgba, type PhotoPixels } from './photoPixels'

export type { PhotoPixels, RgbaPixels } from './photoPixels'
export { rankRenderedLooks, type RenderedLookVariant } from './rankRenderedLooks'
export { renderLook, type RenderLookOptions } from './renderLook'
export type { BPhotoResponse, PhotoAnalysisFailure, PhotoRecommendations, PhotoRequest,
  RecommendedComposition, RecommendedLook, SpatialGuidance } from '../shared/types/api.types'
export type { ZoomCapabilities } from '../shared/types/composition.types'
export type { FilterConfig } from '../shared/types/filter.types'
export type { NormalizedRect } from '../shared/types/image.types'

export interface AnalyzePhotoOptions {
  /** Stop after geometry when the host will score its own rendered pixels. */
  framingOnly?: boolean
  trace?: (stage: string, rows: unknown) => void
  /** ONNX weights, availability.json and ORT WASM/MJS directory. Relative overrides use the host document URL. */
  modelBaseUrl?: string | URL
  /** Verified external LUT files, under their original basenames. */
  lutBaseUrl?: string | URL
  signal?: AbortSignal
}

/** Analyze one upright reference frame and return the serializable 3.0 command and look groups. */
export async function analyzePhoto(pixels:PhotoPixels, request:PhotoRequest,
  options:AnalyzePhotoOptions={}):Promise<BPhotoResponse> {
  const frame={frameId:request?.frameId,width:pixels?.width,height:pixels?.height}
  if (!validPhotoRequest(frame,request) || frame.width*frame.height>MAX_IMAGE_PIXELS
    || (!isCanvas(pixels) && !validRgba(pixels))) {
    return analysisFailure(request,'invalid_input','请提供与 3.0 元数据尺寸一致的转正参考画面、有效主体框与 sRGB RGBA 像素。')
  }
  const metadata:PhotoRequest={...request,
    image:{...request.image,supportedZoomRatios:request.image.supportedZoomRatios?.slice()},
    subject:{...request.subject,bbox:{...request.subject.bbox}},
  }
  let preview:HTMLCanvasElement | undefined
  try {
    options.signal?.throwIfAborted()
    const modelBaseUrl=assetDirectory(options.modelBaseUrl,'../assets/photo-models/')
    const lutBaseUrl=assetDirectory(options.lutBaseUrl,'../assets/luts/')
    preview=snapshot(pixels)
    return await analyzeFramePhoto({...frame,preview,orientation:'upright'},metadata,{modelBaseUrl,lutBaseUrl,signal:options.signal,framingOnly:options.framingOnly,trace:options.trace})
  } catch (error) {
    return analysisFailure(metadata,'analysis_failed',error instanceof Error ? error.message : '图像分析失败。')
  } finally {
    if (preview) preview.width=preview.height=0
  }
}
