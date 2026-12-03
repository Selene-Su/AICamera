export const LUMA = [.2126, .7152, .0722] as const;
export const OUTPUT_RAILS = { floor: 5 / 255, shoulder: 6 / 255 } as const;

/** Ease toward a channel boundary without forcing previously un-clipped samples onto the rail. */
export function protectOutputChannel(source: number, target: number) {
  const upper = target > source;
  const before = upper ? 1 - source : source, after = upper ? 1 - target : target;
  const floor = Math.min(before, OUTPUT_RAILS.floor);
  const width = OUTPUT_RAILS.shoulder;
  const penetration = floor + width - after;
  if (penetration <= 0) return target;
  const guarded = Math.min(before, floor + width * width / (width + penetration));
  return upper ? 1 - guarded : guarded;
}

/** Fit a chroma ray around a gray of equal luma or luminance into the RGB cube. */
export function gamutScale(y: number, low: number, high: number, knee: number) {
  const demand = Math.max(high / Math.max(1e-8, 1 - y), -low / Math.max(1e-8, y));
  const start = 1 - knee;
  if (demand <= start) return 1;
  const excess = demand - start;
  return (start + knee * excess / (knee + excess)) / demand;
}
