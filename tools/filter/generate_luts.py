#!/usr/bin/env python3
"""Project-owned, deterministic encoded-sRGB LUTs. No third-party images or packages."""
from __future__ import annotations

import argparse
import hashlib
import json
import math
from pathlib import Path
import struct
import zlib

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / 'app/src/main/assets/filters'
GOLDEN = Path(__file__).resolve().parent / 'golden'
SIZE = 16
# An explicit generator snapshot; FilterLutGoldenTest fails if Kotlin catalog parameters drift.
PARAMETERS = {
    'NATURAL': {},
    'CLEAR': {'contrast': .08, 'saturation': .08},
    'WARM_LIGHT': {'contrast': -.06, 'saturation': -.03, 'temperature': .16},
    'SOFT_PORTRAIT': {'exposure': .02, 'contrast': -.12, 'saturation': -.06, 'temperature': .06},
    'VIVID_LANDSCAPE': {'contrast': .12, 'saturation': .18},
    'SOFT_FILM': {'contrast': -.18, 'saturation': -.14, 'temperature': .05, 'tint': .015},
    'MONO': {'contrast': .04, 'saturation': -1.0},
    'POSITIVE_FILM': {'contrast': .14, 'saturation': .18, 'temperature': .075},
    'NEGATIVE_FILM': {'exposure': .1, 'contrast': -.1, 'saturation': -.12, 'temperature': .16},
    'MUTED_NATURAL': {'exposure': .03, 'contrast': -.04, 'saturation': -.1},
}
DISPLAY_NAMES = dict(zip(PARAMETERS, ['原片', '清透', '暖光', '柔和', '鲜艳', '胶片', '黑白', '正片', '负片', '自然']))


def matrix(parameters):
    c = 1.0 + parameters.get('contrast', 0)
    s = 1.0 + parameters.get('saturation', 0)
    e = 2 ** parameters.get('exposure', 0)
    t = parameters.get('temperature', 0)
    tint = parameters.get('tint', 0)
    gains = [1 + t * .3 + tint * .1, 1 + t * .06 - tint * .15, 1 - t * .3 + tint * .1]
    luma = [.2126, .7152, .0722]
    result = [0.0] * 20
    for channel in range(3):
        for source in range(3):
            result[channel * 5 + source] = (luma[source] * (1 - s) + (s if channel == source else 0)) * c * e * gains[channel]
        result[channel * 5 + 4] = 128 * (1 - c) * gains[channel]
    result[18] = 1.0
    return result


def transform(pixel, color_matrix):
    return tuple(max(0, min(255, int(sum(color_matrix[ch * 5 + i] * pixel[i] for i in range(3)) + color_matrix[ch * 5 + 4] + .5))) for ch in range(3)) + (255,)


def identity_pixels(size=SIZE):
    return [(round(r * 255 / (size - 1)), round(g * 255 / (size - 1)), round(b * 255 / (size - 1)), 255)
            for r in range(size) for g in range(size) for b in range(size)]


def png(width, height, pixels):
    """Minimal RGBA PNG, filter=0, deterministic stored DEFLATE (not zlib-version-dependent)."""
    assert len(pixels) == width * height
    rows = b''.join(b'\0' + bytes(channel for pixel in pixels[y * width:(y + 1) * width] for channel in pixel) for y in range(height))
    blocks = []
    for offset in range(0, len(rows), 65535):
        block = rows[offset:offset + 65535]
        blocks.append(bytes([int(offset + 65535 >= len(rows))]) + struct.pack('<HH', len(block), 65535 - len(block)) + block)
    compressed = b'\x78\x01' + b''.join(blocks) + struct.pack('>I', zlib.adler32(rows) & 0xffffffff)
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data) & 0xffffffff)
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 6, 0, 0, 0)) + chunk(b'IDAT', compressed) + chunk(b'IEND', b'')


def read_png(data):
    if data[:8] != b'\x89PNG\r\n\x1a\n':
        raise ValueError('Invalid PNG signature')
    offset, compressed = 8, bytearray()
    width = height = None
    while offset < len(data):
        size = struct.unpack('>I', data[offset:offset + 4])[0]
        kind, payload = data[offset + 4:offset + 8], data[offset + 8:offset + 8 + size]
        actual_crc = struct.unpack('>I', data[offset + 8 + size:offset + 12 + size])[0]
        if zlib.crc32(kind + payload) & 0xffffffff != actual_crc:
            raise ValueError('Invalid PNG CRC')
        if kind == b'IHDR':
            width, height, depth, color, compression, filtering, interlace = struct.unpack('>IIBBBBB', payload)
            if (depth, color, compression, filtering, interlace) != (8, 6, 0, 0, 0):
                raise ValueError('Expected noninterlaced RGBA8888 PNG')
        elif kind == b'IDAT':
            compressed.extend(payload)
        offset += size + 12
    if width is None or height is None:
        raise ValueError('Missing dimensions')
    raw = zlib.decompress(compressed)
    stride = width * 4 + 1
    if len(raw) != height * stride:
        raise ValueError('Invalid image payload size')
    pixels = []
    for y in range(height):
        if raw[y * stride] != 0:
            raise ValueError('Generator requires deterministic filter 0')
        row = raw[y * stride + 1:(y + 1) * stride]
        pixels.extend(tuple(row[x:x + 4]) for x in range(0, len(row), 4))
    return width, height, pixels


def sample(cube, pixel, size=SIZE):
    coordinates = [pixel[i] * (size - 1) / 255 for i in range(3)]
    lower = [int(v) for v in coordinates]
    fractions = [v - lo for v, lo in zip(coordinates, lower)]
    output = []
    for channel in range(3):
        value = 0.0
        for dr in (0, 1):
            for dg in (0, 1):
                for db in (0, 1):
                    r, g, b = (min(size - 1, lo + delta) for lo, delta in zip(lower, (dr, dg, db)))
                    weight = math.prod(f if delta else 1 - f for f, delta in zip(fractions, (dr, dg, db)))
                    value += cube[b + size * (g + size * r)][channel] * weight
        output.append(max(0, min(255, int(value + .5))))
    return tuple(output) + (pixel[3],)


def generated_files():
    files, entries, matrices = {}, [], []
    original = identity_pixels()
    for preset, params in PARAMETERS.items():
        name = 'identity' if preset == 'NATURAL' else preset.lower()
        path = f'luts/{name}_n16.png'
        color_matrix = matrix(params)
        pixels = original if preset == 'NATURAL' else [transform(pixel, color_matrix) for pixel in original]
        content = png(SIZE, SIZE * SIZE, pixels)
        files[ASSETS / path] = content
        entries.append({'id': preset, 'displayName': DISPLAY_NAMES[preset], 'defaultIntensity': .65,
                        'lut': 'filters/' + path, 'generator': 'tools/filter/generate_luts.py',
                        'license': 'project-generated', 'sha256': hashlib.sha256(content).hexdigest(),
                        'parameters': params, 'matrix': color_matrix})
        matrices.append(preset + '=' + ','.join(format(v, '.12g') for v in color_matrix))
    manifest = {'version': 1, 'experimental': True, 'enabledByDefault': False, 'colorDomain': 'sRGB-encoded',
                'layout': 'x=B,y=N*R+G', 'size': SIZE, 'rounding': 'nearest, clamped 8-bit',
                'presets': entries}
    files[ASSETS / 'filter_catalog.json'] = (json.dumps(manifest, ensure_ascii=False, indent=2) + '\n').encode()
    files[ASSETS / 'filter_matrices.properties'] = ('# Full-strength encoded-sRGB matrices; generation snapshot, checked against FilterCatalog by JVM golden test.\n' + '\n'.join(matrices) + '\n').encode()
    gray = [(x, x, x, 255) for _ in range(16) for x in range(256)]
    colors = [(0, 0, 0), (255, 255, 255), (255, 0, 0), (0, 255, 0), (0, 0, 255), (255, 255, 0), (255, 0, 255), (0, 255, 255)]
    blocks = [colors[min(7, x // 16)] + (255,) for _ in range(32) for x in range(128)]
    shadow = [(x * 4, x * 4, x * 4, 255) for _ in range(16) for x in range(64)] + [(192 + x, 192 + x, 192 + x, 255) for _ in range(16) for x in range(64)]
    skin_colors = [(255, 219, 172), (241, 194, 125), (224, 172, 105), (198, 134, 66), (141, 85, 36), (80, 48, 25)]
    skin = [skin_colors[min(5, x // 16)] + (255,) for _ in range(16) for x in range(96)]
    for name, width, height, pixels in [('grayscale', 256, 16, gray), ('rgb_blocks', 128, 32, blocks), ('highlight_shadow', 64, 32, shadow), ('skin_approximation', 96, 16, skin)]:
        files[GOLDEN / (name + '.png')] = png(width, height, pixels)
    return files


def hashes(files):
    return {str(path.relative_to(ROOT)): hashlib.sha256(data).hexdigest() for path, data in sorted(files.items())}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--update-golden', action='store_true', help='Explicitly approve generated hash changes after review')
    args = parser.parse_args()
    files = generated_files()
    expected_path = GOLDEN / 'sha256.json'
    actual = hashes(files)
    if not args.update_golden:
        if not expected_path.exists() or json.loads(expected_path.read_text()) != actual:
            parser.error('Generated output differs from approved golden. Review parameters, then explicitly use --update-golden.')
    for path, data in files.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    if args.update_golden:
        expected_path.write_text(json.dumps(actual, indent=2) + '\n')
    print(f'Generated {len(files)} deterministic files; golden {"updated explicitly" if args.update_golden else "unchanged"}.')


if __name__ == '__main__':
    main()
