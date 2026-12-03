import type { ImageFeatures } from '../../shared/types/image.types';
import type { FilterCandidate, FilterDiagnostics, FilterPreference, FilterScene } from '../../shared/types/filter.types';
import { FILTER_PRESETS } from './filterLibrary';
import { explainFilter, scoreFilter } from './filterScorer';
import { evaluateTrialQuality, type TrialMeasurements } from './filterTrial';
import { FILTER_PREFERENCES, resolveFilterScene, sceneFit } from './filterContext';

export interface RecommendationOptions {
  lutBaseUrl?: string;
  preference?: FilterPreference;
  scene?: FilterScene | 'auto';
  signal?: AbortSignal;
  onProgress?: (completed: number, total: number) => void;
}

/** Reuses measured output, even when given an already reranked list. */
export function rerankFilterCandidates(candidates: readonly FilterCandidate[], preference: FilterPreference = 'balanced'): FilterCandidate[] {
  const pref = FILTER_PREFERENCES.find(item => item.id === preference) ?? FILTER_PREFERENCES[0];
  const tier = (c: FilterCandidate) => {
    const a=c.diagnostics?.aesthetic;
    if (!a) return 0;
    if (!a.natural) return 1;
    if (candidateLookId(c)==='standard') return 3;
    return a.score >= a.baseline + (preference==='balanced' ? .045 : -.025) ? 4 : 2;
  };
  return candidates.map(candidate => {
    const d = candidate.diagnostics;
    if (!d) return candidate;
    const signal = pref.id === 'warm' ? d.warmthDelta : pref.id === 'cool' ? -d.warmthDelta
      : pref.id === 'vivid' ? d.saturationDelta : 0;
    // Severe clipping must not be rewarded as enthusiastically as a clean look of the same hue.
    const raw = Math.max(-1, Math.min(1, signal / .12)) * 7;
    const rewardScale = (d.qualityScore / 100) * Math.max(0, 1 - (d.riskPenalty ?? 0) / 32);
    const adjustment = Math.round((raw <= 0 ? raw : raw * rewardScale) * 10) / 10;
    const score = Math.round(Math.max(0, Math.min(100, d.baseScore + adjustment)) * 10) / 10;
    const reason = pref.id === 'balanced' ? d.baseReason : d.baseReason + ' ' + pref.label + '偏好 ' + (adjustment >= 0 ? '+' : '') + adjustment.toFixed(1) + ' 分。';
    return { ...candidate, score, reason, diagnostics: { ...d, preference: pref.id, preferenceAdjustment: adjustment } };
  }).sort((a, b) => {
    if (tier(a) !== tier(b)) return tier(b)-tier(a);
    if (a.score !== b.score) return b.score - a.score;
    if (a.lookId || b.lookId) return candidateLookId(a).localeCompare(candidateLookId(b), 'en');
    return FILTER_PRESETS.findIndex(p => p.presetId === a.presetId) - FILTER_PRESETS.findIndex(p => p.presetId === b.presetId);
  });
}

export const candidateLookId = (candidate: FilterCandidate): string => candidate.lookId ?? candidate.defaultFilterConfig.lookId ?? candidate.presetId;

export function recommendFilters(features: ImageFeatures, subjectType: string,
  options: RecommendationOptions & { trials?: TrialMeasurements } = {}): FilterCandidate[] {
  const context = resolveFilterScene(features, subjectType, options.scene);
  const candidates = FILTER_PRESETS.map((preset): FilterCandidate => {
    const matchScore = scoreFilter(preset, features, subjectType);
    const reason = explainFilter(preset, features, subjectType);
    const candidate = { presetId: preset.presetId, score: matchScore, reason, defaultFilterConfig: { ...preset.defaultFilterConfig } };
    const trial = options.trials?.[preset.presetId];
    if (!trial) return candidate;
    const { qualityScore, qualityLabel } = evaluateTrialQuality(trial);
    const fit = sceneFit(context, preset.presetId, features, trial);
    const sceneScore = fit.score;
    const baseScore = Math.round(((1 - fit.weight) * (matchScore + qualityScore) / 2 + fit.weight * sceneScore) * 10) / 10;
    const baseReason = reason + ' ' + context.sceneLabel + '场景。试片平均色彩变化 ' + Math.round(trial.colourChange * 100)
      + '%，' + qualityLabel + '。';
    const diagnostics: FilterDiagnostics = { ...trial, scene: context.scene, sceneLabel: context.sceneLabel, sceneReason: context.sceneReason,
      matchScore, sceneScore, qualityScore, qualityLabel, baseScore, baseReason, preference: 'balanced', preferenceAdjustment: 0 };
    return { ...candidate, score: baseScore, reason: baseReason, diagnostics };
  });
  return rerankFilterCandidates(candidates, options.preference);
}
