"""Fixed public images through the configured sequential cloud planner and bound blind selection."""
import argparse
import base64
import hashlib
import json
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import uuid
from PIL import Image
from tools.cloud_eval.compare import RENDER_CAPABILITIES, issue, write
from tools.cloud_eval.round3_compare import DEFAULTS
from tools.cloud_eval.select_filters import select

def run(args, row):
    p = args.root / 'B'
    key = row['id']
    dest = p / 'plan' / (key+'.json')
    if args.stage == 'select':
        plan = json.loads(dest.read_text())
        if plan.get('decision') not in ('keep','refine'):
            return
        trials = json.loads((p/'trials'/key/'options.json').read_text())
        if len(trials) == 1:
            write(p/'filters'/(key+'.json'), dict(reason_code='ORIGINAL_ONLY', selected=trials))
        else:
            select(row, p, args.url)
        return
    if dest.exists():
        return
    photo = args.root/'inputs'/(key+'.jpg')
    data = photo.read_bytes()
    assert hashlib.sha256(data).hexdigest() == row['sha256']
    with Image.open(photo) as im:
        w,h = im.size
    caps = dict(RENDER_CAPABILITIES, filters=[dict(f,look_id=DEFAULTS[f['filter_id']][0],
        family=DEFAULTS[f['filter_id']][1],default_strength=DEFAULTS[f['filter_id']][2])
        for f in RENDER_CAPABILITIES['filters']])
    body = dict(session_id=uuid.uuid4().hex,request_id=uuid.uuid4().hex,revision=1,
        subject_id=key,subject_label=row['label'],reference_frame_id=row['sha256'][:24],geometry_version='fixed-upright',
        subject_box=row['subject_box'],anchor=row['anchor'],selection_source='region' if key=='cat-head' else 'object',
        selection_scope='part' if key=='cat-head' else 'whole',image_width=w,image_height=h,reference_zoom=1.,
        zoom_range=[1.,3.],photo_aspect=w/h,image_orientation='upright',mirrored=False,
        image_jpeg=base64.b64encode(data).decode(),render_capabilities=caps)
    if not args.legacy_request:
        body['capture_short_side'] = min(w, h)
    write(dest,issue(args.url+'/v1/composition',body))

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('root',type=Path)
    p.add_argument('stage',choices=['plan','select'])
    p.add_argument('--url',default='http://127.0.0.1:8787')
    p.add_argument('--legacy-request', action='store_true')
    a=p.parse_args()
    rows=json.loads((a.root/'inputs/manifest.json').read_text())
    with ThreadPoolExecutor(2) as workers:
        list(workers.map(lambda r:run(a,r),rows))
