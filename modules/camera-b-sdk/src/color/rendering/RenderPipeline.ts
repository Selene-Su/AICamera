import type { FilterConfig } from '../../shared/types/filter.types';
import type { NormalizedRect } from '../../shared/types/image.types';
import { cropInPixels, outputSize, sourceSize, type RenderSource } from './CropRenderer';
import { drawFallback } from './canvas/CanvasFallbackRenderer';
import { WebGLRenderer } from './webgl/WebGLRenderer';
import { getLut } from './lut/LutManager';
import type { ColorLut } from './lut/LutTypes';
import { activeLookId } from '../library/catalog/filterCatalog';

export class RenderPipeline {
  readonly canvas = document.createElement('canvas');
  private readonly ctx: CanvasRenderingContext2D;
  private gpu: WebGLRenderer | null = null;
  private raf: number | null = null;
  private disposed = false;
  fallbackReason = '';
  get backend(): 'webgl2' | 'canvas2d' { return this.gpu ? 'webgl2' : 'canvas2d'; }

  constructor(options: { forceCanvas?: boolean } = {}) {
    const ctx = this.canvas.getContext('2d', { colorSpace: 'srgb' });
    if (!ctx) throw new Error('浏览器无法创建图像画布');
    this.ctx = ctx;
    if (!options.forceCanvas) {
      try { this.gpu = new WebGLRenderer(); }
      catch (error) { this.fallbackReason = error instanceof Error ? error.message : String(error); }
    }
  }

  render(source: RenderSource, crop: NormalizedRect, config: FilterConfig, maxEdge = 1600, maxPixels = Infinity, preparedLut?: ColorLut) {
    if (this.disposed) throw new Error('渲染器已释放');
    // An unprepared asset is a caller error. Keep the GPU context alive for a retry after loading.
    const lut = preparedLut ?? getLut(activeLookId(config));
    if (this.raf !== null) { cancelAnimationFrame(this.raf); this.raf = null; }
    const original = sourceSize(source);
    const frame = cropInPixels(original.width, original.height, crop);
    const { width, height } = outputSize(frame, maxEdge, maxPixels);
    if (this.canvas.width !== width) this.canvas.width = width;
    if (this.canvas.height !== height) this.canvas.height = height;
    if (this.gpu) {
      try {
        const result = this.gpu.draw(source, frame, width, height, config, lut);
        // One same-frame blit keeps the public canvas stable across GPU failures and PNG encoding.
        this.ctx.globalCompositeOperation = 'copy';
        this.ctx.drawImage(result, 0, 0);
        this.ctx.globalCompositeOperation = 'source-over';
        return this.canvas;
      } catch (error) {
        this.fallbackReason = error instanceof Error ? error.message : String(error);
        this.ctx.globalCompositeOperation = 'source-over';
        this.gpu.dispose(); this.gpu = null;
      }
    }
    drawFallback(this.ctx, source, frame, width, height, config, lut);
    return this.canvas;
  }

  schedule(source: RenderSource, crop: NormalizedRect, config: FilterConfig, maxEdge = 1600) {
    if (this.disposed) return;
    if (this.raf !== null) cancelAnimationFrame(this.raf);
    this.raf = requestAnimationFrame(() => {
      this.raf = null;
      this.render(source, crop, config, maxEdge);
    });
  }

  dispose() {
    if (this.raf !== null) cancelAnimationFrame(this.raf);
    this.raf = null;
    this.gpu?.dispose(); this.gpu = null;
    this.canvas.width = this.canvas.height = 1;
    this.disposed = true;
  }
}
