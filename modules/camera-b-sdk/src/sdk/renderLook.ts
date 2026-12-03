import { activeLookId, getFilterStyle } from '../color/library/catalog/filterCatalog'
import { getPreset } from '../color/recommendation/filterLibrary'
import { RenderPipeline } from '../color/rendering/RenderPipeline'
import { prepareFilterLook } from '../color/rendering/lut/LutManager'
import type { ColorLut } from '../color/rendering/lut/LutTypes'
import { MAX_IMAGE_PIXELS, MAX_PREVIEW_EDGE } from '../shared/constants/imageLimits'
import type { FilterConfig } from '../shared/types/filter.types'
import { assetDirectory, imageDataFor, isCanvas, snapshot, validRgba, type PhotoPixels } from './photoPixels'

export interface RenderLookOptions {
  lutBaseUrl?: string | URL
  signal?: AbortSignal
}

const fullFrame = {x:0, y:0, width:1, height:1}
const pending = new WeakMap<HTMLCanvasElement, AbortController>()
let previewPipeline: RenderPipeline | undefined

function readPixels(canvas: HTMLCanvasElement) {
  const ctx = canvas.getContext('2d', {colorSpace:'srgb'})
  if (!ctx || ctx.isContextLost?.()) throw Error('无法读取调色画面。')
  return ctx.getImageData(0, 0, canvas.width, canvas.height)
}

/** Complete all rendering offscreen. Keep one reusable preview renderer and release large capture surfaces. */
function renderPixels(source: PhotoPixels, config: FilterConfig, lut?: ColorLut): ImageData {
  if (!lut && !isCanvas(source)) return imageDataFor(source)
  const surface = isCanvas(source) && lut ? source : snapshot(source, Infinity)
  let pipeline: RenderPipeline | undefined
  try {
    if (!lut) return readPixels(surface)
    pipeline = Math.max(source.width, source.height) <= MAX_PREVIEW_EDGE
      ? (previewPipeline ??= new RenderPipeline()) : new RenderPipeline()
    return readPixels(pipeline.render(surface, fullFrame, config, Infinity, Infinity, lut))
  } catch (error) {
    // A tainted source or a lost context must not poison the next preview.
    if (pipeline === previewPipeline) previewPipeline = undefined
    throw error
  } finally {
    if (pipeline && pipeline !== previewPipeline) pipeline.dispose()
    if (surface !== source) surface.width = surface.height = 0
  }
}

function present(target: HTMLCanvasElement, pixels: ImageData) {
  const ctx = target.getContext('2d', {colorSpace:'srgb'})
  if (!ctx || ctx.isContextLost?.()) throw Error('目标画布需要可用的 2D 上下文。')
  const width = target.width, height = target.height
  const resize = width !== pixels.width || height !== pixels.height
  // Resizing clears the previous image. Keep it until the differently sized frame is committed.
  const previous = resize && width && height ? ctx.getImageData(0, 0, width, height) : null
  try {
    if (width !== pixels.width) target.width = pixels.width
    if (height !== pixels.height) target.height = pixels.height
    // Ignore any existing transform, clip or alpha on the host's 2D context.
    ctx.putImageData(pixels, 0, 0)
    if (ctx.isContextLost?.()) throw Error('目标画布无法容纳调色画面。')
  } catch (error) {
    if (resize) {
      target.width = width
      target.height = height
      if (previous) ctx.putImageData(previous, 0, 0)
    }
    throw error
  }
}

/** Grade an already framed upright sRGB source. The host keeps the source stable until this call settles. */
export async function renderLook(source: PhotoPixels, config: FilterConfig, targetCanvas: HTMLCanvasElement,
  options: RenderLookOptions = {}): Promise<void> {
  if (!targetCanvas || !isCanvas(targetCanvas)) throw TypeError('请提供独立的目标画布。')
  pending.get(targetCanvas)?.abort()
  const current = new AbortController()
  pending.set(targetCanvas, current)
  const cancel = () => current.abort()
  const signal = options.signal
  signal?.addEventListener('abort', cancel, {once:true})
  try {
    if (signal?.aborted) cancel()
    current.signal.throwIfAborted()
    if (!source || source === targetCanvas || !Number.isSafeInteger(source.width) || !Number.isSafeInteger(source.height)
      || source.width <= 0 || source.height <= 0 || source.width * source.height > MAX_IMAGE_PIXELS
      || (!isCanvas(source) && !validRgba(source))) throw TypeError('请提供尺寸有效的独立 sRGB 原图像素。')
    if (!config || ![config.paletteX, config.paletteY, config.intensity].every(n => Number.isFinite(n) && n >= 0 && n <= 1)) {
      throw RangeError('彩度、明暗和浓度必须是 0 至 1 之间的有限数值。')
    }
    const recipe = {...config}
    getPreset(recipe.presetId)
    const id = activeLookId(recipe)
    getFilterStyle(id)
    const directory = assetDirectory(options.lutBaseUrl, '../assets/luts/')

    // Only cancel this waiter. Another canvas can be awaiting the same verified LUT download.
    const interrupted = new Promise<never>((_, reject) => {
      current.signal.addEventListener('abort', () => reject(current.signal.reason), {once:true})
    })
    const lut = await Promise.race([interrupted, recipe.intensity === 0 ? undefined : prepareFilterLook(id, directory)])
    current.signal.throwIfAborted()
    const pixels = renderPixels(source, recipe, lut)
    current.signal.throwIfAborted()
    present(targetCanvas, pixels)
  } finally {
    signal?.removeEventListener('abort', cancel)
    if (pending.get(targetCanvas) === current) pending.delete(targetCanvas)
  }
}
