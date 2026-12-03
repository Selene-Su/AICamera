#!/usr/bin/env python3
"""Build Android replay fixtures and viewing copies from a still photo and two camera windows."""

import argparse
import hashlib
import json
import math
import tempfile
from pathlib import Path

import cv2
from PIL import Image, ImageOps

if __package__:
    from .camera_video import export_video
    from .fixtures import checksummed_photo, generate, validate_dataset, write_json
    from .follow_plan import curved_segment, follow_run, verify_opening
    from .overview import write_motion_video
else:
    from camera_video import export_video
    from fixtures import checksummed_photo, generate, validate_dataset, write_json
    from follow_plan import curved_segment, follow_run, verify_opening
    from overview import write_motion_video


EXAMPLE = Path(__file__).with_name('dataset') / 'composition-motion.json'


def normalized_box(edges, dimensions):
    """Convert pixel-edge coordinates in the upright source to normalized xywh."""
    left, top, right, bottom = edges
    width, height = dimensions
    if not (0 <= left < right <= width and 0 <= top < bottom <= height):
        raise ValueError(f'Box {edges} must lie inside the {width} x {height} upright image')
    return [left / width, top / height, (right - left) / width, (bottom - top) / height]


def fit_window(box, ratio):
    """Smallest same-aspect window containing the box; translate at image edges."""
    x, y, w, h = box
    width, height = max(w, h * ratio), max(h, w / ratio)
    if max(width, height) > 1 + 1e-9:
        raise ValueError('A common-aspect view cannot contain the requested window inside the source')
    width, height = min(1., width), min(1., height)
    x = min(max(0., x + (w - width) / 2), 1 - width)
    y = min(max(0., y + (h - height) / 2), 1 - height)
    return [x + width / 2, y + height / 2, height]


def photo_dataset(photo, start, end, subject, label, tap=None):
    with Image.open(photo) as original:
        width, height = ImageOps.exif_transpose(original).size
    first, last, target = (normalized_box(edges, (width, height)) for edges in (start, end, subject))
    clicked = [target[0] + target[2] / 2, target[1] + target[3] / 2] if tap is None else [tap[0] / width, tap[1] / height]
    aspect = (start[2] - start[0]) / (start[3] - start[1])
    # Match the camera profile's 960 px short side and the encoder's even dimensions.
    frame = [round(480 * max(1., aspect)), round(480 * max(1., 1 / aspect))]
    if max(frame) > 2048:
        raise ValueError('The camera window aspect ratio must be between 0.235 and 4.26')
    # fixtures.checksummed_photo prefilters long sources to this raster before rendering.
    scale = min(1., 2048 / max(width, height))
    ratio = frame[0] / frame[1] * round(height * scale) / round(width * scale)
    start_view = fit_window(first, ratio)
    end_view = fit_window(last, ratio)
    controls = curved_segment(start_view, end_view, ratio)
    source = {'file': photo.name, 'title': photo.stem, 'dimensions': [width, height],
              'sha256': hashlib.sha256(photo.read_bytes()).hexdigest()}
    shared = {'photo': source, 'targetKind': label, 'frameCount': 64, 'tapFrame': 0, 'tap': clicked,
              'target': target, 'camera': [[0, *start_view], [14, *start_view], [46, *end_view]]}
    if label != 'region':
        shared['expectedLabel'] = label
    scenes = [dict(shared, id='photo_line', scenario='Straight pan and zoom'),
              dict(shared, id='photo_curve', scenario='Curved pan and zoom', cameraBezier={'14': controls})]
    return {'schemaVersion': 1, 'fps': 25, 'frameSize': frame, 'scenes': scenes}


def export_media(fixtures, config, photo_dir):
    for scene in config['scenes']:
        sequence = fixtures / scene['id']
        manifest = sequence / 'input' / 'manifest.json'
        export_video(manifest, sequence / 'camera.mp4')
        image = checksummed_photo(photo_dir, scene['photo'])
        write_motion_video(sequence, image, scene, config['fps'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True, help='New or empty fixture directory')
    source = parser.add_mutually_exclusive_group()
    source.add_argument('--dataset', type=Path, help='Existing replay dataset JSON. The default is composition-motion.json')
    source.add_argument('--photo', type=Path, help='Your upright clean source photo')
    for key in ('start', 'end', 'subject'):
        parser.add_argument('--' + key, type=float, nargs=4, metavar=('LEFT', 'TOP', 'RIGHT', 'BOTTOM'),
                            help=f'{key.capitalize()} box in upright source pixels, origin top left')
    parser.add_argument('--tap', type=float, nargs=2, metavar=('X', 'Y'), help='Tap in source pixels, defaults to subject center')
    parser.add_argument('--label', help='Ground-truth class (e.g. person), defaults to region')
    parser.add_argument('--follow-run', type=Path, help='Use an actual Android step plan to drive a pan, hold and zoom')
    parser.add_argument('--sequence', help='Sequence to follow from --follow-run')
    parser.add_argument('--reference-fixtures', type=Path, help='Original fixtures if the path in run.json has moved')
    parser.add_argument('--pan-frames', type=int, help='Plan-following pan duration (default 32 frames)')
    parser.add_argument('--zoom-frames', type=int, help='Plan-following zoom duration (default 40 frames)')
    parser.add_argument('--tail-frames', type=int, help='Hold after reaching the target zoom (default 32 frames)')
    args = parser.parse_args()
    durations = {name: value for name, value in vars(args).items()
                 if name in ('pan_frames', 'zoom_frames', 'tail_frames') and value is not None}
    if bool(args.follow_run) != bool(args.sequence) or (not args.follow_run and (args.reference_fixtures or durations)):
        parser.error('--follow-run and --sequence must be supplied together for plan-following motion')
    cv2.setNumThreads(1)
    try:
        if args.photo:
            if any(box is None for box in (args.start, args.end, args.subject)):
                parser.error('--photo requires --start, --end and --subject')
            if args.tap and not all(math.isfinite(n) for n in args.tap):
                parser.error('--tap must contain finite pixel coordinates')
            source = args.photo.resolve()
            config = photo_dataset(source, args.start, args.end, args.subject, args.label or 'region', args.tap)
        else:
            if any(value is not None for value in (args.start, args.end, args.subject, args.tap, args.label)):
                parser.error('Box, label and tap options require --photo')
            source = args.dataset or EXAMPLE
            config = json.loads(source.read_text(encoding='utf-8'))
        if args.follow_run:
            config, provenance, original = follow_run(config, args.follow_run, args.sequence,
                                                     args.reference_fixtures, **durations)
        validate_dataset(config)
        dest = args.output.resolve()
        if dest.exists() and (not dest.is_dir() or any(dest.iterdir())):
            parser.error('--output requires a new or empty directory')
        dest.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
            stage = Path(tmp) / 'fixtures'
            generate(stage, source, config, provenance['profile'] if args.follow_run else 'camera', True)
            if args.follow_run:
                new_sequence = stage / args.sequence
                verify_opening(original, new_sequence, provenance['openingThroughFrame'])
                write_json(new_sequence / 'followed-plan.json', provenance)
            export_media(stage, config, source.parent)
            stage.replace(dest)
    except (OSError, KeyError, TypeError, ValueError, RuntimeError) as err:
        parser.error(str(err))


if __name__ == '__main__':
    main()
