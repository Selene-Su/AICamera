/** Contiguous, row-major, 8-bit sRGB RGBA pixels without row padding. */
export interface RgbaPixels {
    width: number;
    height: number;
    data: Uint8Array | Uint8ClampedArray;
}
export type PhotoPixels = HTMLCanvasElement | ImageData | RgbaPixels;
export declare function assetDirectory(override: string | URL | undefined, fallback: string): string;
export declare function isCanvas(source: PhotoPixels): source is HTMLCanvasElement;
export declare function validRgba(source: ImageData | RgbaPixels): boolean;
export declare function imageDataFor(source: ImageData | RgbaPixels): ImageData;
/** Snapshot before awaiting inference so A can safely reuse a camera canvas or transfer its RGBA buffer. */
export declare function snapshot(source: PhotoPixels, maxEdge?: number): HTMLCanvasElement;
