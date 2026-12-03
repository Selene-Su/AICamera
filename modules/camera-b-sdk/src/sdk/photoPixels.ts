import { MAX_PREVIEW_EDGE } from '../shared/constants/imageLimits'

/** Contiguous, row-major, 8-bit sRGB RGBA pixels without row padding. */
export interface RgbaPixels {
  width:number
  height:number
  data:Uint8Array | Uint8ClampedArray
}
export type PhotoPixels = HTMLCanvasElement | ImageData | RgbaPixels

export function assetDirectory(override: string | URL | undefined, fallback: string): string {
  const directory=override===undefined ? new URL(fallback,import.meta.url) : new URL(override,document.baseURI)
  if (!directory.pathname.endsWith('/')) directory.pathname+='/'
  return directory.href
}

function canvas(width:number,height:number) {
  const surface=document.createElement('canvas')
  surface.width=width
  surface.height=height
  const ctx=surface.getContext('2d',{colorSpace:'srgb'})
  if (!ctx) throw Error('当前环境无法创建 sRGB Canvas。')
  return {surface,ctx}
}

export function isCanvas(source:PhotoPixels):source is HTMLCanvasElement {
  return 'getContext' in source && typeof source.getContext==='function'
}

export function validRgba(source:ImageData|RgbaPixels) {
  if ('colorSpace' in source && source.colorSpace!=='srgb') return false
  const {data,width,height}=source
  const tag=Object.prototype.toString.call(data)
  return ArrayBuffer.isView(data) && (tag==='[object Uint8Array]' || tag==='[object Uint8ClampedArray]')
    && data.byteLength===width*height*4
}

export function imageDataFor(source:ImageData|RgbaPixels) {
  const raw=source.data
  const bytes=raw.buffer instanceof ArrayBuffer ? new Uint8ClampedArray(raw.buffer,raw.byteOffset,raw.byteLength)
    : new Uint8ClampedArray(raw)
  return new ImageData(bytes,source.width,source.height)
}

/** Snapshot before awaiting inference so A can safely reuse a camera canvas or transfer its RGBA buffer. */
export function snapshot(source:PhotoPixels, maxEdge=MAX_PREVIEW_EDGE) {
  const {width,height}=source
  const scale=Math.min(1,maxEdge/Math.max(width,height))
  const preview=canvas(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)))
  preview.ctx.imageSmoothingQuality='high'
  if (isCanvas(source)) {
    preview.ctx.drawImage(source,0,0,preview.surface.width,preview.surface.height)
    return preview.surface
  }
  const pixels=imageDataFor(source)
  if (scale===1) {
    preview.ctx.putImageData(pixels,0,0)
  } else {
    const original=canvas(width,height)
    try {
      original.ctx.putImageData(pixels,0,0)
      preview.ctx.drawImage(original.surface,0,0,preview.surface.width,preview.surface.height)
    } finally { original.surface.width=original.surface.height=0 }
  }
  return preview.surface
}
