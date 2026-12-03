#!/usr/bin/env python3
"""Validate checked-in PNG dimensions, RGBA, SHA256, matrix snapshots and identity interpolation."""
import hashlib
import json
from generate_luts import ASSETS, GOLDEN, ROOT, SIZE, generated_files, hashes, identity_pixels, read_png, sample


def validate():
    approved = json.loads((GOLDEN / 'sha256.json').read_text())
    generated = generated_files()
    if hashes(generated) != approved:
        raise AssertionError('Generator differs from approved golden; explicit review required')
    for path, digest in approved.items():
        if hashlib.sha256((ROOT / path).read_bytes()).hexdigest() != digest:
            raise AssertionError(f'SHA mismatch: {path}')
    catalog = json.loads((ASSETS / 'filter_catalog.json').read_text())
    assert catalog['colorDomain'] == 'sRGB-encoded' and catalog['enabledByDefault'] is False
    for preset in catalog['presets']:
        path = ROOT / 'app/src/main/assets' / preset['lut']
        width, height, pixels = read_png(path.read_bytes())
        assert (width, height) == (SIZE, SIZE * SIZE)
        assert len(pixels) == SIZE ** 3 and all(p[3] == 255 for p in pixels)
        assert hashlib.sha256(path.read_bytes()).hexdigest() == preset['sha256']
    width, height, identity = read_png((ASSETS / 'luts/identity_n16.png').read_bytes())
    assert identity == identity_pixels()
    largest_error = 0
    for r in range(0, 256, 7):
        for g in range(0, 256, 13):
            for b in range(0, 256, 19):
                pixel = (r, g, b, 255)
                actual = sample(identity, pixel)
                largest_error = max(largest_error, *(abs(a - p) for a, p in zip(actual, pixel)))
    assert largest_error == 0, largest_error
    print(f'{len(catalog["presets"])} project-generated LUTs validated; identity max channel error={largest_error}; all SHA256 match golden.')


if __name__ == '__main__':
    validate()
