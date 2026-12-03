#!/usr/bin/env python3
"""Measure the canonical 8-bit LUT approximation against the author's float interpolation."""
from pathlib import Path
import json
import numpy as np
import torch
ROOT = Path(__file__).resolve().parents[2]
SOURCE = Path(__file__).resolve().parent / 'source'
REPORTS = ROOT / 'artifacts/adaptive-lut-conversion'


def sample(lut, domain, scale=32.0):
    location = domain * scale
    lo = location.astype(np.int32)
    hi = np.minimum(lo + 1, 32)
    fraction = location - lo
    result = np.zeros_like(domain)
    for ri in range(2):
        for gi in range(2):
            for bi in range(2):
                index = (hi[:, 0] if ri else lo[:, 0], hi[:, 1] if gi else lo[:, 1], hi[:, 2] if bi else lo[:, 2])
                weight = (fraction[:, 0] if ri else 1-fraction[:, 0]) * (fraction[:, 1] if gi else 1-fraction[:, 1]) * (fraction[:, 2] if bi else 1-fraction[:, 2])
                result += lut[index] * weight[:, None]
    return result


def main():
    state = torch.load(SOURCE / 'LUTs.pth', weights_only=True, map_location='cpu')
    bases = np.stack([state[str(i)]['LUT'].numpy().transpose(3, 2, 1, 0).copy() for i in range(3)])
    conversion = json.loads((REPORTS / 'conversion_report.json').read_text())
    colors = np.random.default_rng(41).integers(0, 256, (10000, 3)) / 255
    cases = []
    for case in conversion['cases']:
        if not case['admittedForPrior']:
            continue
        weights = np.asarray(case['torch'], np.float32)
        combined = weights[0] * bases[0] + weights[1] * bases[1] + weights[2] * bases[2]
        packed = np.floor(np.clip(combined, 0, 1) * 255 + .5) / 255
        # The source C++ kernel deliberately uses binsize=1.000001/(N-1).
        reference = np.floor(np.clip(sample(combined, colors, 32/1.000001), 0, 1) * 255 + .5)
        canonical = np.floor(sample(packed, colors) * 255 + .5)
        error = np.abs(reference - canonical)
        cases.append({'fixture': case['fixture'], 'max8bitChannelDifferenceFromAuthorFloatTrilinear': float(error.max()),
                      'mean8bitChannelDifference': float(error.mean()),
                      'clippedChannelRatio': float(np.mean((combined < 0) | (combined > 1)))})
    report = {'scope': '10000 deterministic RGB colors (seed41), canonical 8bit node-clamped LUT vs author float trilinear then output clamp; this is an intentional renderer approximation', 'cases': cases}
    (REPORTS / 'canonical_quantization_report.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
