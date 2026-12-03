/** Relative encoded sRGB luma (Y'), useful for comparing photographic exposures. */
export const relativeLuma = (r: number, g: number, b: number) =>
  (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255
