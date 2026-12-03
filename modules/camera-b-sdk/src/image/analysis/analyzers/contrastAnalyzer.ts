/** RMS contrast: the weighted standard deviation of luma, scaled to [0, 1]. */
export function rmsContrast(meanLuma: number, meanSquareLuma: number): number {
  return Math.min(1, 2 * Math.sqrt(Math.max(0, meanSquareLuma - meanLuma * meanLuma)))
}
