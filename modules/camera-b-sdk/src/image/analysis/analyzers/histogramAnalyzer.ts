const BIN_COUNT = 64

export function newHistogram(): number[] {
  return Array<number>(BIN_COUNT).fill(0)
}

export function addToHistogram(histogram: number[], value: number, weight: number): void {
  const bin = Math.max(0, Math.min(BIN_COUNT - 1, Math.floor(value * BIN_COUNT)))
  histogram[bin] += weight
}

export function normalizeHistogram(histogram: number[], totalWeight: number): number[] {
  return histogram.map(count => count / totalWeight)
}
