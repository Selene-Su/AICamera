/** Red-blue balance, a signed visual warmth cue rather than a Kelvin estimate. */
export const colorWarmth = (red: number, blue: number) => (red - blue) / 255
