import { chooseOffset, offsetWindows } from '../composition/engine/spatialGuidance'
import { sourceAspectRatio } from '../composition/engine/algorithms/cropGenerator'
import { cropTrials, rankPhotographs } from '../composition/engine/photographicRanking'
import { validZoomCapabilities, zoomCandidates, type ZoomCandidate } from '../composition/engine/algorithms/zoomCandidates'
import { finishCrop, selectZoomSettings } from './finishedLooks'
import { isNormalizedRect } from '../composition/engine/algorithms/cropConstraint'
import { aestheticTrials } from '../color/recommendation/aestheticTrials'
import { getPhotoModels, sampleRegion, type PhotoModels } from '../image/analysis/photoModels'
import type { ZoomCapabilities } from '../shared/types/composition.types'
import type { ImageSample } from '../image/analysis/imageFeatureExtractor'
import { candidateLookId, type RecommendationOptions } from '../color/recommendation/filterRecommender'
import { selectDiverseFilterIds } from '../color/recommendation/catalogRanking'
import { recommendCatalogForSample } from '../color/recommendation/catalogTrials'
import type { BPhotoResponse, BRequest, PhotoAnalysisFailure, PhotoRecommendations, PhotoRequest, SpatialGuidance } from '../shared/types/api.types'
import type { NormalizedRect, SubjectType } from '../shared/types/image.types'

export interface AnalysisFrame {
  frameId:string
  width:number
  height:number
  orientation:string
  preview:HTMLCanvasElement
}

/** All feasible lens settings are scored. The 1× row is also the unzoomed NIMA baseline. */
async function scoreZoomCandidates(request:BRequest, source:HTMLCanvasElement, candidates:ZoomCandidate[],
  models:PhotoModels, options:AnalysisOptions) {
  const {signal} = options
  const windows = options.enableGuidance ? offsetWindows(request, options.zoomCapabilities) : []
  // Score both tracks in one frame against the same original. The 1× row is always legal.
  const box = request.subject.bbox
  const center = options.enableGuidance ? candidates.filter(({zoomRatio,crop}) => zoomRatio === 1 ||
    Math.min(box.x-crop.x,box.y-crop.y,crop.x+crop.width-box.x-box.width,crop.y+crop.height-box.y-box.height)
      >= .04*crop.width - 1e-9) : candidates
  const pool = [...center, ...windows.map((crop,i) => ({...center[0], crop,
    id: request.frameId+'/offset/'+i, zoomRatio:1/crop.width, label:'偏心取景'}))]
  const scores = await models.gaic(source,pool.map(c=>c.crop),signal)
  const trials=cropTrials(pool,scores,box,request.subject.label==='person')
  const pixels=pool.map(c=>sampleRegion(source,c.crop,224,224))
  const ratings=await models.aesthetic(pixels,signal)
  const ranked = rankPhotographs(trials,ratings,ratings[center.findIndex(c=>c.zoomRatio===1)],true)
  const centerIds = new Set(center.map(c=>c.id))
  const rankedCenters = ranked.filter(row => centerIds.has(row.id))
  return {ranked: rankedCenters, guidance: chooseOffset(rankedCenters,ranked.filter(row=>!centerIds.has(row.id)))}
}

const frameSamples = new WeakMap<AnalysisFrame, {key:string;sample:ImageSample}>()

function cropTrialInput(frame:AnalysisFrame, box:NormalizedRect, crop:NormalizedRect) {
  const key=[crop.x,crop.y,crop.width,crop.height].join('/')
  let cached=frameSamples.get(frame)
  if (cached?.key!==key) {
    const w=crop.width*frame.preview.width, h=crop.height*frame.preview.height, scale=Math.min(1,128/Math.max(w,h))
    cached={key,sample:sampleRegion(frame.preview,crop,Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)))}
    frameSamples.set(frame,cached)
  }
  const left=Math.max(0,(box.x-crop.x)/crop.width), top=Math.max(0,(box.y-crop.y)/crop.height)
  const relative={x:left,y:top,width:Math.max(0,Math.min(1,(box.x+box.width-crop.x)/crop.width)-left),
    height:Math.max(0,Math.min(1,(box.y+box.height-crop.y)/crop.height)-top)}
  return {sample:cached.sample,relative}
}

export async function recommendCropLooks(frame:AnalysisFrame, box:NormalizedRect, type:SubjectType, crop:NormalizedRect,
  models:PhotoModels|undefined, options:RecommendationOptions={}) {
  const {sample,relative}=cropTrialInput(frame,box,crop)
  const result=await recommendCatalogForSample(sample,relative,type,options)
  let filterCandidates=result.filterCandidates
  let aestheticError: string | undefined
  if (models) {
    try {
      filterCandidates=await aestheticTrials(frame.preview,crop,filterCandidates,sample,relative,type,result.features,
        models,options.preference,options.signal,options.lutBaseUrl)
    } catch (error) {
      options.signal?.throwIfAborted()
      aestheticError=error instanceof Error ? error.message : '试片美学模型不可用'
    }
  }
  return {features:result.features,filterCandidates,recommendedFilterId:candidateLookId(filterCandidates[0]),
    recommendedFilterIds:selectDiverseFilterIds(filterCandidates),skippedFilterLooks:result.skippedLooks,aestheticError}
}

export type CropLooks = Awaited<ReturnType<typeof recommendCropLooks>>

type Progress = (message: string) => void
export type AnalysisOptions = RecommendationOptions & {
  modelBaseUrl?: string
  enableGuidance?: boolean
  zoomCapabilities?: ZoomCapabilities
  subjectMetadata?: Pick<PhotoRequest['subject'], 'trackId' | 'label'>
}


export async function prepare(frame: AnalysisFrame, box: NormalizedRect, type: SubjectType, onStage?: Progress,
  options: AnalysisOptions = {}) {
  async function stage(message: string) {
    options.signal?.throwIfAborted()
    if (onStage) {
      onStage(message)
      await new Promise<void>(done=>requestAnimationFrame(()=>setTimeout(done,0)))
    }
  }
  await stage('正在读取原始 1× 画面')
  if (frame.preview.width <= 0 || frame.preview.height <= 0) throw Error('预览图片不可用。')
  const request: BRequest = {
    schemaVersion:'1.0', frameId:frame.frameId,
    image:{width:frame.width,height:frame.height,orientation:frame.orientation,zoomRatio:1,colorSpace:'sRGB'},
    subject:{trackId:'manual-subject',label:type,...options.subjectMetadata,bbox:{...box},coordinateSpace:'normalized-oriented-image'},
  }
  await stage('正在加载本地构图与美学模型')
  let modelStatus='GAIC + NIMA'
  const models=await getPhotoModels(options.modelBaseUrl).catch((error:unknown)=>{
    modelStatus='几何与试色规则 · '+(error instanceof Error ? error.message : '模型加载失败')
    return undefined
  })
  return {request, stage, models, modelStatus}
}

export async function analyzeZoomFrame(frame:AnalysisFrame, box:NormalizedRect, type:SubjectType, onStage?:Progress, options:AnalysisOptions={}) {
  const ready=await prepare(frame,box,type,onStage,options)
  const {request,stage}=ready
  let {models,modelStatus}=ready
  await stage('正在比较安全的同中心变焦倍率')
  let compositionCandidates=zoomCandidates(request,options.zoomCapabilities)
  let guidance: SpatialGuidance | null = null
  if (models) {
    try {
      const scored = await scoreZoomCandidates(request,frame.preview,compositionCandidates,models,options)
      compositionCandidates = scored.ranked
      guidance = scored.guidance
    } catch (error) {
      options.signal?.throwIfAborted()
      modelStatus='几何与试色规则 · '+(error instanceof Error ? error.message : '构图模型不可用')
      models=undefined
    }
  }
  if (options.enableGuidance && !models) compositionCandidates = compositionCandidates.filter(c => c.zoomRatio === 1)
  const framingStatus = models ? 'model' : 'geometry-fallback'
  const selections=selectZoomSettings(compositionCandidates)
  const evaluatedCrops=new Map<string,CropLooks>()
  const compositions=[]
  for (const selection of selections) {
    await stage('正在为 '+selection.zoomRatio+'× 取景比较滤镜')
    const trials=await recommendCropLooks(frame,box,type,selection.crop,models,{...options,onProgress:(done,total)=>{
      options.onProgress?.(done,total)
      onStage?.(selection.zoomRatio+'× 试色 '+done+' / '+total)
    }})
    if (trials.aestheticError) {
      modelStatus='试片美学不可用 · '+trials.aestheticError
      models=undefined
    }
    evaluatedCrops.set(selection.id,trials)
    compositions.push(finishCrop(selection,trials.filterCandidates,options.preference))
  }
  if (guidance) {
    const [x,y,width,height] = guidance.targetBox
    const crop = {x,y,width,height}
    const looks = await recommendCropLooks(frame,box,type,crop,models,options)
    guidance.composition = finishCrop({id: frame.frameId+'/offset', crop, zoomRatio: guidance.targetZoomRatio,
      compositionScore:guidance.compositionScore, reason:'移动取景以采用所选构图'},looks.filterCandidates, options.preference)
  }
  const first=compositions[0]
  const recommendations:PhotoRecommendations={
    schemaVersion:'3.0',status:'ok',sourceFrameId:frame.frameId,aspectRatio:sourceAspectRatio(frame.width,frame.height),
    recommendedCompositionId:first.id,compositions, ...(options.enableGuidance ? {guidance, framingStatus} : {}),
  }
  onStage?.('分析完成')
  return {recommendations,evaluatedCrops,features:evaluatedCrops.get(first.id)!.features,
    response:{compositionCandidates,modelStatus}}
}

const record = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null
const identifier = (value: unknown): value is string => typeof value === 'string' && value.trim().length > 0

function validSubjectBox(value: unknown): value is NormalizedRect {
  if (!record(value)) return false
  const {x,y,width,height} = value
  return typeof x === 'number' && typeof y === 'number' && typeof width === 'number' && typeof height === 'number'
    && isNormalizedRect({x,y,width,height})
}

export function validPhotoRequest(frame: Pick<AnalysisFrame,'frameId'|'width'|'height'>, request: unknown): request is PhotoRequest {
  if (!record(request) || !record(request.image) || !record(request.subject) || !frame) return false
  const {image, subject} = request
  return (request.enableGuidance === undefined || typeof request.enableGuidance === 'boolean')
    && request.schemaVersion === '3.0' && identifier(request.frameId) && request.frameId === frame.frameId
    && typeof request.timestampMs === 'number' && Number.isFinite(request.timestampMs) && request.timestampMs >= 0
    && Number.isSafeInteger(frame.width) && frame.width > 0 && Number.isSafeInteger(frame.height) && frame.height > 0
    && image.width === frame.width && image.height === frame.height
    && image.orientation === 'upright' && image.colorSpace === 'sRGB' && image.zoomRatio === 1 && validZoomCapabilities(image)
    && identifier(subject.trackId) && identifier(subject.label) && validSubjectBox(subject.bbox)
}

export function analysisFailure(input: unknown, status: PhotoAnalysisFailure['status'], reason: string): PhotoAnalysisFailure {
  const sourceFrameId = record(input) && identifier(input.frameId) ? input.frameId : null
  return {schemaVersion:'3.0', sourceFrameId, status, compositions:[], recommendedCompositionId:null, reason}
}

/** A applies the chosen zoom command to the same camera and uses crop only to preview the 1× frame. */
export async function analyzeFramePhoto(frame: AnalysisFrame, input: unknown,
  options: Pick<AnalysisOptions, 'signal' | 'modelBaseUrl' | 'lutBaseUrl'> = {}): Promise<BPhotoResponse> {
  if (!validPhotoRequest(frame,input) || !frame.preview || frame.preview.width < 1 || frame.preview.height < 1) {
    return analysisFailure(input,'invalid_input','3.0 分析需要同帧编号、时间戳、有效的尺寸、主体框和设备倍率，以及 1× 转正的 sRGB 画面。')
  }
  try {
    const {subject} = input
    const label = subject.label
    const type = label === 'person' || label === 'animal' || label === 'object' ? label : 'other'
    const analysis=await analyzeZoomFrame(frame,subject.bbox,type,undefined,{
      ...options,enableGuidance:input.enableGuidance,zoomCapabilities:input.image,subjectMetadata:{trackId:subject.trackId,label},
    })
    return analysis.recommendations
  } catch (error) {
    const message=error instanceof Error ? error.message : '图像分析失败。'
    return analysisFailure(input,'analysis_failed',message)
  }
}
