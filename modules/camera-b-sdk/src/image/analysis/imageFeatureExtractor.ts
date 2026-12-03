import type { ImageFeatures } from '../../shared/types/image.types'
import { relativeLuma } from './analyzers/brightnessAnalyzer'
import { rmsContrast } from './analyzers/contrastAnalyzer'
import { hsvSaturation } from './analyzers/saturationAnalyzer'
import { colorWarmth } from './analyzers/colorTemperatureAnalyzer'
import { newHistogram, addToHistogram, normalizeHistogram } from './analyzers/histogramAnalyzer'

type ColorBucket = { weight: number; red: number; green: number; blue: number }

function visibleHue(r: number, g: number, b: number, y: number, saturation: number): number | null {
  const peak = Math.max(r, g, b)
  const span = peak - Math.min(r, g, b)
  // Near black, HSV can report full saturation for a one-channel noise fluctuation.
  if (y < 0.075 || span < 16 || saturation < 0.20) return null
  const sector = peak === r ? (g - b) / span : peak === g ? 2 + (b - r) / span : 4 + (r - g) / span
  return (60 * sector + 360) % 360
}

export function analyzePixels(data: Uint8ClampedArray): ImageFeatures {
  if (data.length === 0 || data.length % 4 !== 0) throw new Error('分析需要完整的 RGBA 像素。')
  const histogram = { y: newHistogram(), r: newHistogram(), g: newHistogram(), b: newHistogram() }
  const colors = new Map<number, ColorBucket>()
  let weightSum = 0, lumaSum = 0, lumaSquares = 0, saturationSum = 0
  let redSum = 0, greenSum = 0, blueSum = 0
  let greenArea = 0, blueCyanArea = 0, chromaticArea = 0
  for (let i = 0; i < data.length; i += 4) {
    const weight = data[i + 3] / 255
    if (weight === 0) continue
    const r = data[i], g = data[i + 1], b = data[i + 2]
    const y = relativeLuma(r, g, b)
    redSum += r * weight
    greenSum += g * weight
    blueSum += b * weight
    weightSum += weight
    lumaSum += y * weight
    lumaSquares += y * y * weight
    const saturation = hsvSaturation(r, g, b)
    saturationSum += saturation * weight
    const hue = visibleHue(r, g, b, y, saturation)
    if (hue !== null) {
      chromaticArea += weight
      if (hue >= 65 && hue < 170) greenArea += weight
      else if (hue >= 170 && hue < 260) blueCyanArea += weight
    }
    addToHistogram(histogram.y, y, weight)
    addToHistogram(histogram.r, r / 255, weight)
    addToHistogram(histogram.g, g / 255, weight)
    addToHistogram(histogram.b, b / 255, weight)
    const key = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5)
    let bucket = colors.get(key)
    if (!bucket) {
      bucket = { weight: 0, red: 0, green: 0, blue: 0 }
      colors.set(key, bucket)
    }
    bucket.weight += weight
    bucket.red += r * weight
    bucket.green += g * weight
    bucket.blue += b * weight
  }
  if (!weightSum) throw new Error('这张图片完全透明，请选择有可见内容的图片。')
  const brightness = lumaSum / weightSum
  const red = redSum / weightSum, green = greenSum / weightSum, blue = blueSum / weightSum
  const dominantColors = [...colors.values()].sort((a, b) => b.weight - a.weight).slice(0, 5).map(bucket =>
    '#' + [bucket.red, bucket.green, bucket.blue]
      .map(channel => Math.round(channel / bucket.weight).toString(16).padStart(2, '0')).join(''))
  return {
    brightness, saturation: saturationSum / weightSum, contrast: rmsContrast(brightness, lumaSquares / weightSum),
    warmth: colorWarmth(red, blue),
    averageColor: { r: Math.round(red), g: Math.round(green), b: Math.round(blue) },
    luminanceHistogram: normalizeHistogram(histogram.y, weightSum),
    rgbHistogram: {
      r: normalizeHistogram(histogram.r, weightSum), g: normalizeHistogram(histogram.g, weightSum),
      b: normalizeHistogram(histogram.b, weightSum),
    },
    dominantColors,
    hueCoverage: { green: greenArea / weightSum, blueCyan: blueCyanArea / weightSum, chromatic: chromaticArea / weightSum },
  }
}

function sourceSize(source: CanvasImageSource): [number, number] {
  if ('naturalWidth' in source) return [source.naturalWidth, source.naturalHeight]
  if ('videoWidth' in source) return [source.videoWidth, source.videoHeight]
  if ('displayWidth' in source) return [source.displayWidth, source.displayHeight]
  if (typeof source.width === 'number' && typeof source.height === 'number') return [source.width, source.height]
  throw new Error('无法读取图像尺寸。')
}

export interface ImageSample {
  width: number
  height: number
  data: Uint8ClampedArray
}

export function readImageSample(source: CanvasImageSource, maxEdge = 256): ImageSample {
  const [width, height] = sourceSize(source)
  if (width <= 0 || height <= 0) throw new Error('图片还未就绪。')
  if (!Number.isInteger(maxEdge) || maxEdge < 1) throw new Error('缩略图边长应为正整数。')
  const scale = Math.min(1, maxEdge / Math.max(width, height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(width * scale))
  canvas.height = Math.max(1, Math.round(height * scale))
  const ctx = canvas.getContext('2d', { willReadFrequently: true, colorSpace: 'srgb' })
  if (!ctx) throw new Error('浏览器无法读取图片像素。')
  try {
    ctx.drawImage(source, 0, 0, canvas.width, canvas.height)
    return ctx.getImageData(0, 0, canvas.width, canvas.height)
  } finally {
    canvas.width = canvas.height = 0
  }
}

export function extractImageFeatures(source: CanvasImageSource): ImageFeatures {
  return analyzePixels(readImageSample(source).data)
}
