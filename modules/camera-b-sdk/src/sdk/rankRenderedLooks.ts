import { neutralCast, passesNaturalQuality, scoreAestheticTrial } from '../color/recommendation/aestheticTrials'
import { scoreCatalogLook } from '../color/recommendation/catalogRanking'
import { resolveFilterScene } from '../color/recommendation/filterContext'
import { measureFilterTrial } from '../color/recommendation/filterTrial'
import { analyzePixels } from '../image/analysis'
import { fullImage, getPhotoModels, sampleRegion } from '../image/analysis/photoModels'
import type { NormalizedRect } from '../shared/types/image.types'
import { selectFinishedLooks } from './finishedLooks'
import { assetDirectory, snapshot } from './photoPixels'

// Match AlignedLookTrials' channel thresholds on the supplied native trial before
// a clipped variant can displace a lighter sibling. The aligned-frame check still runs.
function newClipFraction(source: Uint8ClampedArray, trial: Uint8ClampedArray): number {
  let clipped = 0
  for (let pixel = 0; pixel < source.length; pixel += 4) {
    for (let channel = pixel; channel < pixel + 3; channel++) {
      if (source[channel] >= 8 && source[channel] <= 247 &&
          (trial[channel] <= 1 || trial[channel] >= 254)) clipped++
    }
  }
  return clipped / (source.length / 4 * 3)
}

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
  modelBaseUrl?: string | URL, trace?: (stage:string, rows:unknown)=>void) {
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
    const cast=monochrome ? 0 : neutralCast(plain.data,pixels)
    const clippedFraction = index === 0 ? 0 : newClipFraction(plain.data, pixels)
    const usable=index===0 || (passesNaturalQuality(candidate,cast) && clippedFraction <= 0.035)
    const signature=new Uint8ClampedArray(16*16*3)
    for (let y=0;y<16;y++) for (let x=0;x<16;x++) {
      const offset=4*(Math.floor((y+.5)*height/16)*width+Math.floor((x+.5)*width/16))
      signature.set(pixels.subarray(offset,offset+3),3*(16*y+x))
    }
    const reason = clippedFraction > 0.035 ? 'native-channel-clipping' : usable ? 'budget' : 'quality'
    return {candidate,cast,pixels,signature,usable,index,clippedFraction,reason}
  })
  // Reserve space for each visibly distinct style before spending a second inference on strength.
  // Compare identical pixel locations, after the actual Android matrix, in encoded 8-bit RGB.
  const chosen=[trials[0]]
  const families=new Set([variants[0].family])
  function distance(a: Uint8ClampedArray,b: Uint8ClampedArray) {
    let total=0
    for (let i=0;i<a.length;i++) total+=Math.abs(a[i]-b[i])
    return total/a.length
  }
  while (chosen.length<9) {
    let best:typeof trials[number] | undefined
    let bestNewFamily=false, bestDistance=0
    for (const row of trials) {
      if (!row.usable || chosen.includes(row)) continue
      const separation=Math.min(...chosen.map(other=>distance(row.signature,other.signature)))
      if (separation<2) { row.reason='similar-pixels'; continue }
      const newFamily=!families.has(variants[row.index].family)
      if (!best || (newFamily && !bestNewFamily) || (newFamily===bestNewFamily && separation>bestDistance)) {
        best=row; bestNewFamily=newFamily; bestDistance=separation
      }
    }
    if (!best) break
    chosen.push(best)
    families.add(variants[best.index].family)
  }
  const started=performance.now()
  const samples=chosen.map(({pixels})=>{
    const canvas=snapshot({width,height,data:pixels})
    try { return sampleRegion(canvas,fullImage,224,224) } finally { canvas.width=canvas.height=0 }
  })
  const scores=await models.aesthetic(samples,signal)
  const measured=chosen.map(({candidate,cast},i)=>scoreAestheticTrial(candidate,cast,scores[i],scores[0],features,false))
  const selected=selectFinishedLooks(measured)
  trace?.('styles', {nimaMs:performance.now()-started, rows:trials.map(row=>{
    const index=chosen.indexOf(row)
    const diag=row.candidate.diagnostics!
    return {recipe:variants[row.index].recipe,score:index>=0 ? measured[index].diagnostics?.baseScore : null,
      nima:index>=0 ? scores[index] : null,quality:diag.qualityScore,risk:diag.riskPenalty,skin:diag.skinRisk,
      highlight:diag.newHighlightClip,shadow:diag.newShadowClip,skinSamples:diag.skinSamples,
      newClipFraction:row.clippedFraction,neutralCast:row.cast,natural:row.usable,stage:index>=0 ? 'measured' : row.reason}
  })})
  const looks=selected.looks.map(({role,lookId,config,lookScore})=>{
    const index=role==='original' ? 0 : variants.findIndex(v=>v.recipe.look_id===lookId && v.recipe.strength===config.intensity)
    const recipe=variants[index].recipe
    return {role,lookId:recipe.look_id,recipe,lookScore}
  })
  const recommendedLookId=selected.recommendedLookId==='standard' ? looks[0].lookId : selected.recommendedLookId
  return {looks,recommendedLookId}
}
