import type { BPhotoResponse, PhotoRequest } from '../shared/types/api.types.js';
import { type PhotoPixels } from './photoPixels.js';
export type { PhotoPixels, RgbaPixels } from './photoPixels.js';
export { rankRenderedLooks, type RenderedLookVariant } from './rankRenderedLooks.js';
export { renderLook, type RenderLookOptions } from './renderLook.js';
export type { BPhotoResponse, PhotoAnalysisFailure, PhotoRecommendations, PhotoRequest, RecommendedComposition, RecommendedLook, SpatialGuidance } from '../shared/types/api.types.js';
export type { ZoomCapabilities } from '../shared/types/composition.types.js';
export type { FilterConfig } from '../shared/types/filter.types.js';
export type { NormalizedRect } from '../shared/types/image.types.js';
export interface AnalyzePhotoOptions {
    /** Stop after geometry when the host will score its own rendered pixels. */
    framingOnly?: boolean;
    trace?: (stage: string, rows: unknown) => void;
    /** ONNX weights, availability.json and ORT WASM/MJS directory. Relative overrides use the host document URL. */
    modelBaseUrl?: string | URL;
    /** Verified external LUT files, under their original basenames. */
    lutBaseUrl?: string | URL;
    signal?: AbortSignal;
}
/** Analyze one upright reference frame and return the serializable 3.0 command and look groups. */
export declare function analyzePhoto(pixels: PhotoPixels, request: PhotoRequest, options?: AnalyzePhotoOptions): Promise<BPhotoResponse>;
