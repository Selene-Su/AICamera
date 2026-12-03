import type { FilterConfig } from '../shared/types/filter.types.js';
import { type PhotoPixels } from './photoPixels.js';
export interface RenderLookOptions {
    lutBaseUrl?: string | URL;
    signal?: AbortSignal;
}
/** Grade an already framed upright sRGB source. The host keeps the source stable until this call settles. */
export declare function renderLook(source: PhotoPixels, config: FilterConfig, targetCanvas: HTMLCanvasElement, options?: RenderLookOptions): Promise<void>;
