import type { NormalizedRect } from '../shared/types/image.types.js';
/** Native catalog metadata and a lossless sRGB thumbnail of exactly this recipe on one crop. */
export interface RenderedLookVariant {
    recipe: {
        look_id: string;
        recipe_version: number;
        renderer_version: string;
        strength: number;
    };
    displayName: string;
    family: string;
    scenes: string[];
    qualityPolicy: string;
}
export declare function rankRenderedLooks(variants: RenderedLookVariant[], width: number, height: number, rgba: Uint8ClampedArray, subjectBox: NormalizedRect, subjectType: string, signal?: AbortSignal, modelBaseUrl?: string | URL, trace?: (stage: string, rows: unknown) => void): Promise<{
    looks: {
        role: "original" | "filter";
        lookId: string;
        recipe: {
            look_id: string;
            recipe_version: number;
            renderer_version: string;
            strength: number;
        };
        lookScore: number | null;
    }[];
    recommendedLookId: string;
}>;
