import type { CompositionCandidate } from '../../shared/types/composition.types'
import type { NormalizedRect } from '../../shared/types/image.types'
import { intersectionOverUnion, MIN_CROP_SHORT_SIDE } from './algorithms/cropConstraint'

const unit = (n: number) => Math.min(1, Math.max(0, n))
const area = (c: NormalizedRect) => c.width * c.height

/** Distance to the nearest source edge that could actually have had more breathing room. */
function breathing(c: NormalizedRect, b: NormalizedRect) {
  const original = [b.x, b.y, 1 - b.x - b.width, 1 - b.y - b.height]
  const gaps = [(b.x-c.x)/c.width, (b.y-c.y)/c.height,
    (c.x+c.width-b.x-b.width)/c.width, (c.y+c.height-b.y-b.height)/c.height]
  return Math.min(...gaps.map((gap, i) => original[i] < .008 ? 1 : unit(gap / Math.min(.055, original[i]))))
}

export function framing(c: NormalizedRect, b: NormalizedRect, person: boolean, maxArea: number, protect: boolean) {
  const extent = Math.max(b.width / c.width, b.height / c.height)
  const margin = breathing(c, b)
  if (protect) return .78 * unit(area(c) / maxArea) + .22 * margin
  const target = person ? .71 : .84
  const fit = Math.exp(-.5 * ((extent - target) / .145) ** 2)
  const resolution = unit(Math.sqrt(area(c) / maxArea) / .47)
  return .73 * fit + .18 * margin + .09 * resolution
}

function separated<T extends { candidate: CompositionCandidate }>(ordered: T[], limit: number, maxOverlap: number) {
  const result: T[] = []
  for (const row of ordered) {
    if (result.every(other => intersectionOverUnion(row.candidate.crop, other.candidate.crop) < maxOverlap)) result.push(row)
    if (result.length >= limit) break
  }
  return result
}

export interface CropTrial {
  candidate: CompositionCandidate
  gaic: number
  learned: number
  intent: number
  protect: boolean
  prior: number
}

/** Combine raw GAIC readings and subject framing for candidates of the same aspect ratio. */
export function cropTrials<T extends CompositionCandidate>(pool: T[], scores: number[], box: NormalizedRect, person: boolean, localSelection=false) {
  if (!pool.length || scores.length !== pool.length || scores.some(s => !Number.isFinite(s))) throw Error('构图模型候选分数无效。')
  const widest = pool.reduce((a, c) => area(c.crop) > area(a.crop) ? c : a)
  const baseExtent = Math.max(box.width / widest.crop.width, box.height / widest.crop.height)
  const frameEdges=[box.x,box.y,1-box.x-box.width,1-box.y-box.height]
  const protect = baseExtent >= .80 || frameEdges.filter(gap=>gap<=.002).length>=2
  // A confirmed local tap describes detail, even when the full subject fills the surroundings.
  // Measure achievable subject size in this legal pool. A tiny remaining zoom interval
  // should not amplify an imperceptible move into strong evidence for a crop.
  const maxExtent=Math.max(...pool.map(c=>Math.max(box.width/c.crop.width,box.height/c.crop.height)))
  const targetExtent=Math.min(person ? .71 : .84,maxExtent)
  const localGain=targetExtent-baseExtent
  const top = Math.max(...scores), low = Math.min(...scores)
  return pool.map((candidate, i) => {
    // Limit amplification of a tiny raw difference. GAIC scores are local to one photograph.
    const learned = 1 - (top - scores[i]) / Math.max(.65, top - low)
    let intent = framing(candidate.crop, box, person, area(widest.crop), protect)
    if (localSelection && !protect && localGain >= .08) {
      const extent=Math.max(box.width/candidate.crop.width,box.height/candidate.crop.height)
      const detail=unit((extent-baseExtent)/localGain)
      intent=.65*detail+.20*breathing(candidate.crop,box)+.15*intent
    }
    const prior = (protect ? .84 : .69) * intent + (protect ? .16 : .31) * learned
    return { candidate, gaic:scores[i], learned, intent, protect, prior }
  })
}

/** Shortlist within one ratio. Keep a wide alternative as well as the model's own first choice. */
export function shortlist(pool: CompositionCandidate[], scores: number[], box: NormalizedRect, person: boolean,
  source:{width:number;height:number}) {
  const trials = cropTrials(pool,scores,box,person)
  const widest = pool.reduce((a, c) => area(c.crop) > area(a.crop) ? c : a)
  // Preserve usable native pixels on close-ups. Smaller originals keep the best size their ratio allows.
  const shortSide=(c:NormalizedRect)=>Math.round(Math.min(c.width*source.width,c.height*source.height))
  const minimum=Math.min(MIN_CROP_SHORT_SIDE,shortSide(widest.crop))
  const printable=trials.filter(t=>shortSide(t.candidate.crop)>=minimum)
  const ordered = printable.slice().sort((a,b) => b.prior-a.prior)
  const picks = separated(ordered, 4, .83)
  const bestWide = ordered.find(t => area(t.candidate.crop) >= .985 * area(widest.crop))!
  const bestGaic = printable.reduce((a,b) => a.gaic >= b.gaic ? a : b)
  // Check the intermediate shot size as well. The extremes can miss a view
  // that removes distractions while keeping the setting legible.
  const middleArea = Math.sqrt(area(ordered[0].candidate.crop) * area(widest.crop))
  const distance = (trial: CropTrial) => Math.abs(Math.log(area(trial.candidate.crop) / middleArea))
  const middle = ordered.reduce((best, trial) => distance(trial) < distance(best) ? trial : best)
  return [...new Set([...picks, bestWide, bestGaic, middle])]
}

export function rankPhotographs<T extends CompositionCandidate>(trials: (CropTrial & {candidate:T})[], aesthetics: number[],
  original: number, keepAll=false) {
  if (!Number.isFinite(original) || aesthetics.length !== trials.length || aesthetics.some(s=>!Number.isFinite(s))) {
    throw Error('美学模型返回了无效分数。')
  }
  const ranked = trials.map((trial, i) => {
    const {candidate, gaic, intent, protect, prior} = trial
    const aesthetic = aesthetics[i], delta = aesthetic - original
    const score = 100 * unit(.80 * prior + .20 * (.5 + .5 * Math.tanh(delta / .40)))
    const coverage = Math.round(100 * area(candidate.crop))
    const label = protect ? '保留环境 · ' + candidate.label
      : coverage <= 52 ? '突出主体 · ' + candidate.label : candidate.label
    return { ...candidate, label, score:Math.round(score*100)/100,
      modelScores:{gaic, aesthetic, originalAesthetic:original, framing:intent},
      reason:label + '，主体完整，保留原图面积 ' + coverage + '%。' }
  })
  if (!ranked.length) return []
  const initialLeader = ranked.reduce((best, row) => row.score > best.score ? row : best)
  let preferContext = false
  if (!trials[0].protect) {
    // Evaluate wider frames first so a chain of preferences cannot reverse itself.
    const byArea = ranked.slice().sort((a,b) => area(b.crop) - area(a.crop))
    const widestArea = area(byArea[0].crop)
    const sizes = new Map<number, typeof ranked>()
    for (const row of byArea) {
      const size = area(row.crop)
      const group = sizes.get(size)
      if (group) group.push(row)
      else sizes.set(size,[row])
    }
    for (const [closeArea, positions] of sizes) {
      const close = positions.reduce((best,row)=>row.score>best.score?row:best)
      // A close crop that already improves on the uncut photograph is a supported
      // subject-first choice. Require an actual loss before overriding that intent.
      if (close.modelScores.aesthetic >= original - .08) continue
      const strongCrop = closeArea <= widestArea * .36
      const alternatives = byArea.filter(wide =>
        area(wide.crop) >= 1.5 * closeArea &&
        (strongCrop || wide.modelScores.framing >= close.modelScores.framing - .10) &&
        wide.modelScores.gaic >= close.modelScores.gaic + .35 &&
        wide.modelScores.aesthetic >= close.modelScores.aesthetic + .12)
      if (!alternatives.length) continue
      const ceiling = Math.max(0, Math.max(...alternatives.map(wide => wide.score)) - 2)
      if (close.score > ceiling) {
        // Move the shot size as a group, preserving the order of placements within it.
        const penalty=close.score-ceiling
        for (const row of positions) {
          row.score=Math.max(0,Math.round((row.score-penalty)*100)/100)
          row.reason+='GAIC 与 NIMA 对较宽的取景评价更高。'
        }
        if (positions.includes(initialLeader)) preferContext = true
      }
    }
  }
  ranked.sort((a,b) => b.score-a.score)
  // A one-point difference is smaller than the observed codec variation. Group against the
  // best score in each band (pairwise tolerance in a sort comparator would be non-transitive).
  const stable:typeof ranked=[]
  // Within a tied environmental group, extra breathing room is the intended geometry.
  const contextArea=(row:typeof ranked[number])=>
    preferContext && area(row.crop)>=1.5*area(initialLeader.crop) ? area(row.crop) : 0
  for (let i=0;i<ranked.length;) {
    const peak=ranked[i].score
    let end=i+1
    while(end<ranked.length && ranked[end].score>=peak-1) end++
    const tied=ranked.slice(i,end).sort((a,b)=>
      contextArea(b)-contextArea(a) || Math.round(b.modelScores.framing*1000)-Math.round(a.modelScores.framing*1000)
      || b.modelScores.gaic-a.modelScores.gaic || a.crop.x-b.crop.x || a.crop.y-b.crop.y)
    stable.push(...tied.map(c=>({...c,score:peak})))
    i=end
  }
  if (keepAll) return stable
  const picks=separated(stable.map(candidate=>({candidate})),3,.90).map(row=>row.candidate)
  const first=picks[0]
  if (!first || trials[0].protect) return picks
  if (preferContext && contextArea(first)>0) {
    first.label = '环境取景 · '+first.label.replace(/^突出主体 · /,'')
    first.reason = first.label+'，主体完整，两种模型都支持保留更多周围环境。'
  }
  const maxArea=Math.max(...stable.map(c=>area(c.crop)))
  const wide=stable.find(c=>area(c.crop)>=.985*maxArea)!
  if (area(wide.crop)<1.5*area(first.crop)) {
    // When context wins, preserve a genuinely tighter option in the three cards.
    const close=stable.find(c=>area(c.crop)*1.8<=area(first.crop))
    if (!close || picks.some(c=>area(c.crop)*1.8<=area(first.crop))) return picks
    return [...picks.slice(0,2),close]
  }
  // Preserve one same-ratio environmental alternative when the main recommendation is a close view.
  const result=[first]
  const alternate=picks.slice(1).find(c=>intersectionOverUnion(c.crop,wide.crop)<.86)
  if (alternate) result.push(alternate)
  const label='环境取景 · '+wide.label.replace(/^(?:突出主体|环境取景) · /,'')
  result.push({...wide,label,reason:label+'，主体完整，保留原图面积 '+Math.round(100*area(wide.crop))+'%。'})
  return result
}
