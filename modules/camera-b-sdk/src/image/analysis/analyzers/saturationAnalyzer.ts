export function hsvSaturation(r: number, g: number, b: number): number {
  const peak = Math.max(r, g, b)
  return peak === 0 ? 0 : (peak - Math.min(r, g, b)) / peak
}
