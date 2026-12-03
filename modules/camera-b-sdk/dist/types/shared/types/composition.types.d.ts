import type { NormalizedRect } from './image.types.js';
export type AspectRatio = `${number}:${number}`;
/** Optional device constraints for the camera that supplied the 1× frame. */
export interface ZoomCapabilities {
    supportedZoomRatios?: readonly number[];
    maxZoomRatio?: number;
}
export interface ScoreBreakdown {
    subjectRetention: number;
    ruleOfThirds: number;
    subjectOccupancy: number;
    headroom: number;
    visualBalance: number;
    cropQuality: number;
}
export interface CompositionCandidate {
    id: string;
    label: string;
    aspectRatio: AspectRatio;
    crop: NormalizedRect;
    coordinateSpace: 'normalized-source-image';
    sourceFrameId: string;
    score: number;
    scoreBreakdown: ScoreBreakdown;
    subjectRetention: number;
    canApply: boolean;
    reason: string;
    modelScores?: {
        gaic: number;
        aesthetic: number;
        originalAesthetic: number;
        framing: number;
    };
}
export interface CameraPlan {
    targetZoomRatio: number;
    maxSafeZoomRatio: number;
    coverageCrop: NormalizedRect | null;
    coverageSafeZoomRatio: number;
    reason: string;
    recommendedReason: string;
    sourceFrameId: string;
    requiresReanalysisAfterZoom: boolean;
}
