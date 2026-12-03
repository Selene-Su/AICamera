"""Derive an independent camera operator's pan and zoom from a prior Android plan."""

import hashlib
import math
from pathlib import Path

from PIL import Image

if __package__:
    from .evaluate import load_fixtures, read_json
else:
    from evaluate import load_fixtures, read_json


def curved_segment(start, end, ratio):
    dx, dy = end[0] - start[0], end[1] - start[1]
    controls = []
    for t in (1 / 3, 2 / 3):
        # The Bezier stays within the convex hull of these controls, including
        # its interpolated view height. This keeps every corner inside the photo.
        half_height = (start[2] + t * (end[2] - start[2])) / 2
        half_width = half_height * ratio
        cx = start[0] + t * dx + .42 * dy / ratio
        cy = start[1] + t * dy - .42 * dx * ratio
        controls.append([min(1 - half_width, max(half_width, cx)), min(1 - half_height, max(half_height, cy))])
    return controls


def follow_run(config, run, sequence_id, original, pan_frames=32, zoom_frames=40, tail_frames=32):
    scene = next((s for s in config['scenes'] if s['id'] == sequence_id), None)
    if scene is None:
        raise ValueError('The source dataset must include the recorded sequence id')
    source_fixtures = original or Path(read_json(run / 'run.json')['fixtures'])
    fixture = next((f for f in load_fixtures(source_fixtures, Image) if f['id'] == sequence_id), None)
    if not fixture:
        raise ValueError('Original fixtures do not include the requested sequence')
    expected = read_json(run / 'evaluation/summary.json')['modes']['step']['sequences'][sequence_id]
    predictions = run / f'predictions/step/{sequence_id}.json'
    if (expected['fixtureSha256'] != fixture['sha256']
            or expected['predictionSha256'] != hashlib.sha256(predictions.read_bytes()).hexdigest()):
        raise ValueError('The source frames or predictions differ from the evaluated run')
    result = read_json(predictions)
    mode = 'deviceComposition' if 'deviceComposition' in result else 'cloud'
    plan = result[mode]
    ref = plan.get('referenceIndex')
    crop = plan.get('referenceCrop')
    reference_zoom = plan.get('referenceZoom')
    if (plan.get('failure') or not plan.get('planId') or not isinstance(ref, int) or not crop
            or not isinstance(reference_zoom, (int, float)) or not .5 <= reference_zoom <= 5):
        raise ValueError('A successful plan from a valid reference zoom is required')
    record = read_json(source_fixtures / sequence_id / 'viewports.json')
    windows = [f['viewport'] for f in record['frames']]
    if len(windows) != len(fixture['files']) or ref < 0 or ref >= len(windows):
        raise ValueError('Reference index or trajectory does not match the original frames')
    first = windows[0]
    hold = next((i - 1 for i, w in enumerate(windows) if not all(math.isclose(a, b, abs_tol=1e-9)
                for a, b in zip(first, w, strict=True))), len(windows) - 1)
    if ref > hold:
        raise ValueError('This replay requires the reference to be in the stationary opening')
    x, y, width, height = windows[ref]
    left, top, right, bottom = crop
    if not (0 <= left < right <= 1 and 0 <= top < bottom <= 1 and abs(right-left-(bottom-top)) < .001):
        raise ValueError('Recorded crop must fit in the reference and preserve its aspect ratio')
    target_zoom = next((row[mode]['targetZoom'] for row in result['frames']
                        if row.get(mode) and row[mode].get('targetZoom') is not None), None)
    if target_zoom is None or not math.isclose(target_zoom, reference_zoom / (right-left), rel_tol=.001):
        raise ValueError('Recorded target zoom is missing or inconsistent with its crop')
    start = [x + width / 2, y + height / 2, height]
    end = [x + width * (left + right) / 2, y + height * (top + bottom) / 2, height * (bottom-top)]
    if not (width/2 <= end[0] <= 1-width/2 and height/2 <= end[1] <= 1-height/2):
        raise ValueError('The photo lacks pixels to pan at the reference zoom; use a wider source or another plan')
    aligned = [end[0], end[1], height]
    # Preserve the full stationary opening, then move, hold for the alignment gate,
    # change the scale gradually, and observe more than a second at the final zoom.
    if pan_frames < 1 or zoom_frames < 1 or tail_frames < 0:
        raise ValueError('Pan and zoom durations must be positive and the final hold must be nonnegative')
    arrive = hold + pan_frames
    zoom_start = arrive + 20
    zoom_end = zoom_start + zoom_frames
    follow_scene = {**scene, 'frameCount': zoom_end + tail_frames + 1, 'scenario': f"Follow {mode} plan on {sequence_id}",
                    'camera': [[0, *start], [hold, *start], [arrive, *aligned],
                               [zoom_start, *aligned], [zoom_end, *end]],
                    'cameraBezier': {str(hold): curved_segment(start, aligned, width / height)}}
    follow_scene.pop('jitter', None)
    if not hold:
        follow_scene['camera'].pop(0)
    profile = read_json(source_fixtures / 'manifest.json').get('profile', 'standard')
    provenance = {'sourceSequence': sequence_id, 'profile': profile, 'planner': mode, 'planId': plan['planId'],
                  'sourceFixtureSha256': fixture['sha256'], 'sourcePredictionSha256': expected['predictionSha256'],
                  'referenceIndex': ref, 'referenceCropLTRB': crop, 'referenceViewportXYWH': windows[ref],
                  'finalSourceViewportXYWH': [x + width * left, y + height * top, width * (right-left), height * (bottom-top)],
                  'referenceZoom': reference_zoom, 'targetZoom': target_zoom, 'openingThroughFrame': hold,
                  'panEndsAt': arrive, 'zoomBeginsAt': zoom_start, 'zoomEndsAt': zoom_end}
    return {**config, 'scenes': [follow_scene]}, provenance, source_fixtures / sequence_id


def verify_opening(original, generated, through):
    old_input, new_input = original / 'input', generated / 'input'
    old, new = (read_json(d / 'manifest.json') for d in (old_input, new_input))
    if old['tap'] != new['tap'] or old['fps'] != new['fps'] or old['frames'][:through+1] != new['frames'][:through+1]:
        raise ValueError('New input must preserve the original initial tap, cadence and opening frames')
    for frame in old['frames'][:through+1]:
        name = frame['path']
        if (old_input / name).read_bytes() != (new_input / name).read_bytes():
            raise ValueError(f'The opening differs from the recorded feed at {name}')
