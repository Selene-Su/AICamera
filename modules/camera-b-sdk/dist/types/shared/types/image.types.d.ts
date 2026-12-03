/** Coordinates in the upright source image, expressed as fractions of each axis. */
export interface NormalizedRect {
    x: number;
    y: number;
    width: number;
    height: number;
}
export type SubjectType = 'person' | 'animal' | 'object' | 'other';
export interface ImageFeatures {
    brightness: number;
    saturation: number;
    contrast: number;
    warmth: number;
    averageColor: {
        r: number;
        g: number;
        b: number;
    };
    luminanceHistogram: number[];
    rgbHistogram: {
        r: number[];
        g: number[];
        b: number[];
    };
    dominantColors: string[];
    /** Fractions of all visible pixels, including neutral pixels in the denominator. */
    hueCoverage?: {
        green: number;
        blueCyan: number;
        chromatic: number;
    };
}
