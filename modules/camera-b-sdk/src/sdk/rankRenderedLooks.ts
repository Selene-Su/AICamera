import { neutralCast, scoreAestheticTrial } from '../color/recommendation/aestheticTrials'
import { scoreCatalogLook } from '../color/recommendation/catalogRanking'
import { resolveFilterScene } from '../color/recommendation/filterContext'
import { measureFilterTrial } from '../color/recommendation/filterTrial'
import { analyzePixels } from '../image/analysis'
import { fullImage, getPhotoModels, sampleRegion } from '../image/analysis/photoModels'
import type { NormalizedRect } from '../shared/types/image.types'
import { selectFinishedLooks } from './finishedLooks'
import { assetDirectory, snapshot } from './photoPixels'

/** Native catalog metadata and a lossless sRGB thumbnail of exactly this recipe on one crop. */
export interface RenderedLookVariant {
  recipe: {look_id: string; recipe_version: number; renderer_version: string; strength: number}
  displayName: string
  family: string
  scenes: string[]
  qualityPolicy: string
}

export async function rankRenderedLooks(variants: RenderedLookVariant[], width: number, height: number,
  rgba: Uint8ClampedArray, subjectBox: NormalizedRect, subjectType: string, signal?: AbortSignal,
  modelBaseUrl?: string | URL) {
  const stride=width*height*4
  if (!Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width<1 || height<1 ||
      !variants.length || variants[0].qualityPolicy!=='identity' || rgba.byteLength!==stride*variants.length) {
    throw Error('端侧试片批次不完整。')
  }
  const plain={width,height,data:rgba.subarray(0,stride)}
  const features=analyzePixels(plain.data)
  const context=resolveFilterScene(features,subjectType)
  const models=await getPhotoModels(assetDirectory(modelBaseUrl,'../assets/photo-models/'))
  const trials=variants.map((variant,index)=>{
    signal?.throwIfAborted()
    const pixels=rgba.subarray(index*stride,(index+1)*stride)
    const monochrome=variant.qualityPolicy==='luminance'
    const metrics=measureFilterTrial(plain,pixels,subjectBox,monochrome ? 'other' : subjectType)
    // "standard" is the internal control key for finishedLooks. Never send this scoring config to Android.
    const id=index===0 ? 'standard' : variant.recipe.look_id
    const style={id,name:variant.displayName,englishName:id,tags:[],recommendedScenes:variant.scenes,
      category:monochrome ? 'Monochrome' : variant.family,
      defaultFilterConfig:{presetId:'standard' as const,lookId:id,paletteX:.5,paletteY:.5,intensity:variant.recipe.strength}}
    const candidate=scoreCatalogLook(style,features,context,metrics)
    const canvas=snapshot({width,height,data:pixels})
    try {
      return {candidate,cast:monochrome ? 0 : neutralCast(plain.data,pixels),nima:sampleRegion(canvas,fullImage,224,224)}
    } finally { canvas.width=canvas.height=0 }
  })
  const scores=await models.aesthetic(trials.map(t=>t.nima),signal)
  const measured=trials.map(({candidate,cast},i)=>scoreAestheticTrial(candidate,cast,scores[i],scores[0],features,false))
  const selected=selectFinishedLooks(measured)
  const looks=selected.looks.map(({role,lookId,config,lookScore})=>{
    const index=role==='original' ? 0 : variants.findIndex(v=>v.recipe.look_id===lookId && v.recipe.strength===config.intensity)
    const recipe=variants[index].recipe
    return {role,lookId:recipe.look_id,recipe,lookScore}
  })
  const recommendedLookId=selected.recommendedLookId==='standard' ? looks[0].lookId : selected.recommendedLookId
  return {looks,recommendedLookId}
}
