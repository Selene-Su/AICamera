import type { NormalizedRect } from './image.types.js';
export type AspectRatio = `${number}:${number}`;
/** Optional device constraints for the camera that supplied the upright reference frame. */
export interface ZoomCapabilities {
    /** Current camera accepts intermediate absolute zoom ratios. A supplied stop list takes precedence. */
    continuousZoom?: boolean;
    /** Estimated short side in real reference pixels before reducing the image for inference. */
    sourceShortSide?: number;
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
