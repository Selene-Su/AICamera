import { analyzePixels, type ImageSample } from '../../image/analysis'
import { getFilterCatalog } from '../library/catalog/filterCatalog'
import { prepareFilterLook } from '../rendering/lut/LutManager'
import { gradeBytes } from '../rendering/canvas/CanvasFallbackRenderer'
import type { FilterCandidate } from '../../shared/types/filter.types'
import type { NormalizedRect } from '../../shared/types/image.types'
import { measureFilterTrial } from './filterTrial'
import { resolveFilterScene } from './filterContext'
import { candidateLookId, rerankFilterCandidates, type RecommendationOptions } from './filterRecommender'
import { scoreCatalogLook, selectDiverseFilterIds } from './catalogRanking'

// Keyed by immutable source samples. A 128x128 frame uses at most about 3.2 MiB for 51 RGBA trials.
const frames = new WeakMap<ImageSample,Map<string,Uint8ClampedArray>>()

export async function recommendCatalogForSample(sample: ImageSample, box: NormalizedRect, type: string, options: RecommendationOptions = {}) {
  if (!Number.isSafeInteger(sample.width) || !Number.isSafeInteger(sample.height) || sample.width < 1 || sample.height < 1
      || sample.width * sample.height * 4 !== sample.data.length) throw new Error('推荐试片需要有效的 RGBA 尺寸。')
  options.signal?.throwIfAborted()
  const features = analyzePixels(sample.data)
  const context = resolveFilterScene(features,type,options.scene)
  const styles = getFilterCatalog()
  const scored: FilterCandidate[] = []
  const skippedLooks: {id:string;reason:string}[] = []
  let cache = frames.get(sample)
  if (!cache) { cache = new Map(); frames.set(sample,cache) }
  const batchSize = 4
  for (let i=0;i<styles.length;i+=batchSize) {
    options.signal?.throwIfAborted()
    const slice = styles.slice(i,i+batchSize)
    const batch = await Promise.all(slice.map(async style => {
      try {
        const key=options.lutBaseUrl ? options.lutBaseUrl+'\n'+style.id : style.id
        let out = cache.get(key)
        if (!out) {
          const lut = await prepareFilterLook(style.id,options.lutBaseUrl)
          options.signal?.throwIfAborted()
          out = sample.data.slice()
          gradeBytes(out,lut,style.defaultFilterConfig)
          cache.set(key,out)
        }
        const metrics = measureFilterTrial(sample,out,box,type)
        return {candidate:scoreCatalogLook(style,features,context,metrics)}
      } catch (error) {
        options.signal?.throwIfAborted()
        return {skipped:{id:style.id, reason:error instanceof Error ? error.message : '试渲染失败'}}
      }
    }))
    for (const row of batch) {
      if (row.candidate) scored.push(row.candidate)
      else if (row.skipped) skippedLooks.push(row.skipped)
    }
    options.onProgress?.(i+slice.length,styles.length)
    if (i+slice.length < styles.length && typeof window !== 'undefined') await new Promise(done=>setTimeout(done,0))
  }
  options.signal?.throwIfAborted()
  if (!scored.length) throw new Error('全库滤镜试片均失败，无法推荐。')
  const filterCandidates = rerankFilterCandidates(scored,options.preference)
  return {features,filterCandidates,recommendedFilterId:candidateLookId(filterCandidates[0]),
    recommendedFilterIds:selectDiverseFilterIds(filterCandidates),skippedLooks}
}
