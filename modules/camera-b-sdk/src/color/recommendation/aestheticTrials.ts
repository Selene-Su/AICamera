import { gradeBytes } from '../rendering/canvas/CanvasFallbackRenderer'
import { getLut } from '../rendering/lut/LutManager'
import { sampleRegion, type PhotoModels } from '../../image/analysis/photoModels'
import type { ImageSample } from '../../image/analysis'
import type { ImageFeatures, NormalizedRect, SubjectType } from '../../shared/types/image.types'
import type { FilterCandidate, FilterPreference } from '../../shared/types/filter.types'
import { candidateLookId, rerankFilterCandidates } from './filterRecommender'
import { scoreCatalogLook, selectDiverseFilterIds } from './catalogRanking'
import { getFilterStyle } from '../library/catalog/filterCatalog'
import { measureFilterTrial } from './filterTrial'
import { resolveFilterScene } from './filterContext'

/** Change in chroma on originally near-neutral surfaces, independently of an exposure change. */
export function neutralCast(before:Uint8ClampedArray, after:Uint8ClampedArray) {
  let total=0, count=0, visible=0
  for (let i=0;i<before.length;i+=4) {
    if (before[i+3]<128) continue
    visible++
    const r=before[i],g=before[i+1],b=before[i+2], mean=(r+g+b)/3
    if (mean<40 || mean>246 || Math.max(r,g,b)-Math.min(r,g,b)>36) continue
    const dr=after[i]-r,dg=after[i+1]-g,db=after[i+2]-b
    total+=(Math.max(dr,dg,db)-Math.min(dr,dg,db))/255
    count++
  }
  return count && count>=visible*.04 ? total/count : 0
}

/** Evaluate rendered pixels of a small, style-diverse shortlist including the ungraded control. */
export async function aestheticTrials(source:HTMLCanvasElement, crop:NormalizedRect, candidates:FilterCandidate[],
  sample:ImageSample, box:NormalizedRect, type:SubjectType, features:ImageFeatures,
  models:PhotoModels, preference:FilterPreference='balanced', signal?:AbortSignal, lutBaseUrl?:string) {
  const balanced=rerankFilterCandidates(candidates)
  const ids=new Set(['standard', ...balanced.slice(0,4).map(candidateLookId), ...selectDiverseFilterIds(balanced,5)])
  for (const pref of ['warm','cool','vivid'] as const) ids.add(candidateLookId(rerankFilterCandidates(balanced,pref)[0]))
  const shortlist=balanced.filter(c=>ids.has(candidateLookId(c)))
  const plain=sampleRegion(source,crop,224,224)
  const context=resolveFilterScene(features,type,candidates[0].diagnostics?.scene)
  const variants=shortlist.flatMap(c=>{
    const id=candidateLookId(c), lut=getLut(id,lutBaseUrl)
    return (id==='standard' ? [1] : [.55,1]).map(strength=>{
      const config={...c.defaultFilterConfig,intensity:Math.round(1000*c.defaultFilterConfig.intensity*strength)/1000}
      const pixels=plain.data.slice(), trial=sample.data.slice()
      gradeBytes(pixels,lut,config)
      gradeBytes(trial,lut,config)
      const cast=neutralCast(sample.data,trial)
      const rated=scoreCatalogLook(getFilterStyle(id),features,context,measureFilterTrial(sample,trial,box,type))
      return {candidate:{...rated,defaultFilterConfig:config}, cast, pixels:{width:224,height:224,data:pixels}}
    })
  })
  const [baseline,...scores]=await models.aesthetic([plain,...variants.map(v=>v.pixels)],signal)
  const measured=variants.map(({candidate:c,cast},i)=>{
    const style=getFilterStyle(candidateLookId(c))
    const strongTone=/sepia|infrared|红外|棕褐/i.test([style.name,style.englishName,...style.tags].join(' '))
    return scoreAestheticTrial(c, cast, scores[i], baseline, features, strongTone)
  })
  const updated=new Map<string,FilterCandidate>()
  for (const c of rerankFilterCandidates(measured,preference)) {
    if (!updated.has(candidateLookId(c))) updated.set(candidateLookId(c),c)
  }
  return rerankFilterCandidates(candidates.map(c=>updated.get(candidateLookId(c)) ?? c),preference)
}

/** Quality of measured pixels, independent of the aesthetic model. */
export function passesNaturalQuality(c: FilterCandidate, cast: number) {
  const d=c.diagnostics!
  return cast<=.085 && (d.skinRisk ?? 0)<.4 && (d.riskPenalty ?? 0)<18
}

/** The same thresholds apply to the SDK's own trials and Android-rendered trials. */
export function scoreAestheticTrial(c: FilterCandidate, cast: number, score: number, baseline: number,
  features: ImageFeatures, strongTone: boolean): FilterCandidate {
  const d=c.diagnostics!
  if (!Number.isFinite(score)) throw Error('滤镜美学读数无效。')
  const delta=score-baseline
  const natural=candidateLookId(c)==='standard' || (passesNaturalQuality(c,cast) &&
    !(strongTone && (features.hueCoverage?.chromatic ?? 0)>.12))
  const castPenalty=Math.min(20,Math.max(0,cast-.032)*130)
  const baseScore=Math.max(0,Math.min(100,d.baseScore+13*Math.tanh(delta/.25)-castPenalty))
  const baseReason=d.baseReason+' 浓度 '+Math.round(100*c.defaultFilterConfig.intensity)+'%，裁后原色 '+
    baseline.toFixed(2)+'，试色 NIMA '+score.toFixed(2)+' / 10。'
  return {...c,diagnostics:{...d,aesthetic:{baseline,score,neutralCast:cast,natural},baseScore,baseReason}}
}
