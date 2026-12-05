import type { NormalizedRect } from './image.types.js';
import type { AspectRatio, ZoomCapabilities } from './composition.types.js';
import type { FilterConfig } from './filter.types.js';
export interface PhotoRequest {
    schemaVersion: '3.0';
    frameId: string;
    timestampMs: number;
    image: {
        width: number;
        height: number;
        orientation: 'upright';
        colorSpace: 'sRGB';
        zoomRatio: number;
    } & ZoomCapabilities;
    subject: {
        trackId: string;
        label: string;
        bbox: NormalizedRect;
        scope?: 'part' | 'whole';
    };
    enableGuidance?: boolean;
}
export interface RecommendedLook {
    lookId: string;
    role: 'original' | 'filter';
    /** Expected NIMA score of these rendered pixels, 1–10. Null when unavailable. */
    lookScore: number | null;
    config: FilterConfig;
}
export interface RecommendedComposition {
    id: string;
    /** Absolute zoom command for the camera that supplied the reference frame. */
    zoomRatio: number;
    /** Predicted field of view in normalized coordinates of the original reference frame. */
    crop: NormalizedRect;
    /** Same-frame composition score of the ungraded zoom preview, 0–100. */
    compositionScore: number | null;
    reason: string;
    recommendedLookId: string;
    looks: RecommendedLook[];
}
export interface SpatialGuidance {
    targetBox: [number, number, number, number];
    targetZoomRatio: number;
    compositionScore: number;
    scoreGain: number;
    direction: 'MOVE_LEFT' | 'MOVE_RIGHT' | 'MOVE_UP' | 'MOVE_DOWN';
    composition?: RecommendedComposition;
}
export interface PhotoRecommendations {
    framingStatus?: 'model' | 'geometry-fallback';
    guidance?: SpatialGuidance | null;
    schemaVersion: '3.0';
    sourceFrameId: string;
    status: 'ok';
    aspectRatio: AspectRatio;
    recommendedCompositionId: string;
    compositions: RecommendedComposition[];
}
export interface PhotoAnalysisFailure {
    schemaVersion: '3.0';
    sourceFrameId: string | null;
    status: 'invalid_input' | 'analysis_failed';
    recommendedCompositionId: null;
    compositions: [];
    reason: string;
}
export type BPhotoResponse = PhotoRecommendations | PhotoAnalysisFailure;
/** Existing internal framing-engine input and historical experiment format. */
export interface BRequest {
    schemaVersion: '1.0';
    frameId: string;
    image: {
        width: number;
        height: number;
        orientation: string;
        zoomRatio: number;
        colorSpace: string;
    };
    subject: {
        trackId: string;
        label: string;
        scope?: 'part' | 'whole';
        bbox: NormalizedRect;
        coordinateSpace: 'normalized-oriented-image';
    };
}
