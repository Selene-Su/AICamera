import { getFilterConfig } from '../color/library/catalog/filterCatalog'
import { selectDiverseFilterIds } from '../color/recommendation/catalogRanking'
import { candidateLookId, rerankFilterCandidates } from '../color/recommendation/filterRecommender'
import { EPSILON, intersectionOverUnion } from '../composition/engine/algorithms/cropConstraint'
import type { RecommendedComposition, RecommendedLook } from '../shared/types/api.types'
import type { ZoomCandidate } from '../composition/engine/algorithms/zoomCandidates'
import type { FilterCandidate, FilterPreference } from '../shared/types/filter.types'

type FinishCrop = Pick<RecommendedComposition, 'id' | 'zoomRatio' | 'crop' | 'compositionScore' | 'reason'>

function measured(value: number | undefined, min: number, max: number): number | null {
  return value !== undefined && Number.isFinite(value) && value >= min && value <= max ? value : null
}

/** Keep the original camera setting available alongside up to two distinct scored alternatives. */
export function selectZoomSettings(candidates: readonly ZoomCandidate[]): FinishCrop[] {
  const baseline = candidates.find(c => c.crop.width === 1)
  if (!baseline) throw new Error('倍率候选缺少 参考帧的原始视野。')
  const ranked = [...candidates].sort((a,b)=>b.score-a.score)
  const selected = [baseline]
  for (const candidate of ranked) {
    if (selected.some(s=>intersectionOverUnion(s.crop,candidate.crop)>0.90+EPSILON)) continue
    selected.push(candidate)
    if (selected.length === 3) break
  }
  return ranked.filter(c=>selected.includes(c)).map(({id,zoomRatio,crop,score,reason})=>
    ({id,zoomRatio,crop,compositionScore:measured(score,0,100),reason}))
}

/** Rank only the shortlisted filters for this particular crop. Original colour is always index zero. */
export function finishCrop(selection: FinishCrop, candidates: readonly FilterCandidate[],
  preference: FilterPreference = 'balanced'): RecommendedComposition {
  return {...selection, ...selectFinishedLooks(candidates, preference)}
}

export function selectFinishedLooks(candidates: readonly FilterCandidate[], preference: FilterPreference = 'balanced') {
  const byLook = new Map<string, FilterCandidate>()
  for (const candidate of rerankFilterCandidates(candidates, preference)) {
    const id = candidateLookId(candidate)
    if (!byLook.has(id)) byLook.set(id, candidate)
  }
  const score = (candidate?: FilterCandidate) => measured(candidate?.diagnostics?.aesthetic?.score, 1, 10)
  function result(lookId: string): RecommendedLook {
    const candidate = byLook.get(lookId)
    return {lookId, role: lookId === 'standard' ? 'original' : 'filter', lookScore: score(candidate),
      config: {...(candidate?.defaultFilterConfig ?? getFilterConfig('standard'))}}
  }
  const eligible = [...byLook.values()].filter(candidate => candidateLookId(candidate) !== 'standard'
    && candidate.diagnostics?.aesthetic?.natural && score(candidate) !== null)
  const filters = selectDiverseFilterIds(eligible, 2).map(result)
    .sort((a, b) => b.lookScore! - a.lookScore!)
  const looks = [result('standard'), ...filters]
  const best = looks.reduce((leader, look) => (look.lookScore ?? -1) > (leader.lookScore ?? -1) ? look : leader)
  const original = looks[0]
  const margin = preference === 'balanced' ? .045 : 0
  const keep = original.lookScore !== null && (best.lookScore ?? 0) - original.lookScore < margin
  return {looks, recommendedLookId: keep ? original.lookId : best.lookId}
}
