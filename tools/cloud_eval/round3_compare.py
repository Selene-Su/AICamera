"""Replay the seven hash-locked public sources through baseline, sequential and joint cloud selection.

Run each stage from the repo root; Android stages use the instrumented device renderer.
The real cloud services must remain running across stages so the bound plans are available.
"""
import argparse
import base64
import csv
from concurrent.futures import ThreadPoolExecutor
import hashlib
import io
import json
from pathlib import Path
from random import SystemRandom
import shutil
import uuid

from PIL import Image, ImageCms, ImageDraw, ImageOps

from .compare import LEGACY_CAPABILITIES, RENDER_CAPABILITIES, issue, write

ROOT = Path(__file__).resolve().parents[2]
PUBLIC = ROOT / 'docs/AICamera_三轮实施包/AICamera_实施包'
INTENTS = ROOT / 'tools/cloud_eval/samples/round3-intents.json'
DEFAULTS = {'CLEAR': ('natural_clean', 'clean', .7), 'WARM_LIGHT': ('warm_soft', 'warm', .7),
            'SOFT_PORTRAIT': ('soft_portrait', 'portrait', .7), 'SOFT_FILM': ('soft_film', 'film', .8),
            'VIVID_LANDSCAPE': ('vivid_landscape', 'vivid', .72), 'MONO': ('mono_classic', 'mono', 1.)}


def read(file):
    return json.loads(file.read_text())


def upright_srgb(image):
    upright = ImageOps.exif_transpose(image).convert('RGB')
    if profile := image.info.get('icc_profile'):
        return ImageCms.profileToProfile(upright, ImageCms.ImageCmsProfile(io.BytesIO(profile)),
                                         ImageCms.createProfile('sRGB'), outputMode='RGB')
    return upright


def stage_inputs(root, rows):
    locked = {r['id']: r for r in read(PUBLIC / 'manifest.json')['images']}
    dest = root / 'inputs'
    dest.mkdir(parents=True, exist_ok=True)
    for row in rows:
        lock = locked[row['source_id']]
        source = PUBLIC / 'test-images' / (row['source_id'] + '.jpg')
        if hashlib.sha256(source.read_bytes()).hexdigest() != lock['sha256']:
            raise ValueError(f'Source fixture changed: {source}')
        with Image.open(source) as image:
            preview = upright_srgb(image)
            preview.thumbnail((1280, 1280), Image.Resampling.LANCZOS)
            preview.save(dest / (row['id'] + '.jpg'), quality=92)
    write(dest / 'manifest.json', rows)


def plan(root, row, mode, url):
    dest = root / mode / ('draft' if mode == 'C' else 'plan') / (row['id'] + '.json')
    if dest.exists():
        return
    input_file = root / 'inputs' / (row['id'] + '.jpg')
    data = input_file.read_bytes()
    with Image.open(input_file) as image:
        width, height = image.size
    caps = LEGACY_CAPABILITIES if mode == 'A' else dict(RENDER_CAPABILITIES, filters=[
        dict(f, look_id=DEFAULTS[f['filter_id']][0], family=DEFAULTS[f['filter_id']][1],
             default_strength=DEFAULTS[f['filter_id']][2]) for f in RENDER_CAPABILITIES['filters']])
    whole = row['id'] not in ('peyto-water', 'cat-head', 'restaurant-dish')
    body = dict(session_id=uuid.uuid4().hex, request_id=uuid.uuid4().hex, revision=1,
                reference_frame_id=hashlib.sha256(data).hexdigest()[:24], geometry_version='fixed-upright',
                subject_id=row['id'], subject_label=row['label'], subject_box=row['subject_box'],
                anchor=row['tap'], intent=row['intent'], required_regions=list(row['required_regions'].values()),
                selection_source='object' if whole else 'region', selection_scope='whole' if whole else 'part',
                reference_zoom=1., zoom_range=[1., 3.], image_width=width, image_height=height,
                photo_aspect=width/height, image_orientation='upright', mirrored=False,
                image_jpeg=base64.b64encode(data).decode(), render_capabilities=caps)
    if mode == 'C':
        with Image.open(PUBLIC / 'test-images' / (row['source_id'] + '.jpg')) as image:
            body.update(selection_strategy='joint', capture_short_side=min(image.size))
    write(dest, issue(url + '/v1/composition', body))


def select_joint(root, row, mode, url):
    dest = root / 'C/plan' / (row['id'] + '.json')
    if dest.exists():
        return
    draft = read(root / 'C/draft' / (row['id'] + '.json'))
    if draft.get('decision') != 'compare':
        write(dest, draft)
        return
    folder = root / 'C/proofs' / row['id']
    rows = read(folder / 'shortlist.json')['proofs']
    for item in rows:
        jpeg = (folder / item.pop('file')).read_bytes()
        if hashlib.sha256(jpeg).hexdigest() != item['image_sha256']:
            raise ValueError('Changed Android-rendered proof')
        item['image_jpeg'] = base64.b64encode(jpeg).decode()
    body = {key: draft[key] for key in ('session_id', 'subject_id', 'reference_frame_id', 'revision',
            'plan_id', 'source_sha256', 'geometry_version', 'renderer_version', 'recipe_version')}
    body.update(request_id=uuid.uuid4().hex, candidates=rows)
    write(dest, issue(url + '/v1/composition/select', body))


def refine(root, row, mode, url, replay_bound_stage=False):
    from .select_filters import select
    folder = root / mode
    plan_row = read(folder / 'plan' / (row['id'] + '.json'))
    if plan_row.get('decision') not in ('keep', 'refine'):
        return
    options = read(folder / 'trials' / row['id'] / 'options.json')
    if len(options) == 1:
        trial = options[0]
        assert trial['filter_id'] == 'NATURAL'
        write(folder / 'filters' / (row['id'] + '.json'), {'selected': [trial], 'reason_code': 'ORIGINAL_ONLY'})
        return
    select(row, folder, url, replay_rendered=replay_bound_stage, destination=folder / 'filters')


def frozen_choice(folder, case):
    path = folder / 'filters' / (case + '.json')
    result = read(path) if path.exists() else {}
    options_path = folder / 'trials' / case / 'options.json'
    if not options_path.exists():
        return None
    options = read(options_path)
    if result.get('reason_code') in ('FILTER_UNCERTAIN', 'ORIGINAL_ONLY'):
        choice = next(item for item in options if item['filter_id'] == 'NATURAL')
    else:
        choice = next(iter(result.get('selected', [])), None)
        if choice is None:
            return None
    match = next(item for item in options if item['candidate_id'] == choice['candidate_id'])
    trial = options_path.parent / (match['candidate_id'] + '.jpg')
    if (match['filter_id'] != choice['filter_id'] or abs(match['strength'] - choice['strength']) > .00001
            or hashlib.sha256(trial.read_bytes()).hexdigest() != match['image_sha256']):
        raise ValueError(f'Frozen selection differs from rendered trial in {folder}/{case}')
    return choice


def export_inputs(root, rows, modes):
    for mode in modes:
        folder = root / mode
        dest = folder / 'crops'
        dest.mkdir(exist_ok=True)
        manifest = []
        for row in rows:
            case = row['id']
            chosen = frozen_choice(folder, case)
            if not chosen:
                continue
            source = PUBLIC / 'test-images' / (row['source_id'] + '.jpg')
            rect = read(folder / 'plan' / (case + '.json'))['crop_rect']
            target = dest / (case + '.jpg')
            with Image.open(source) as source_image:
                upright = ImageOps.exif_transpose(source_image)
                dimensions = upright.size
                edges = [int(v * dimensions[i % 2] + .5) for i, v in enumerate(rect)]
                if rect == [0, 0, 1, 1]:
                    shutil.copyfile(source, target)
                else:
                    upright.crop(edges).save(target, quality=97, subsampling=0,
                                             icc_profile=source_image.info.get('icc_profile'))
            manifest.append(dict(id=case, filter_id=chosen['filter_id'], strength=chosen['strength'],
                                 legacy=mode == 'A', source_size=dimensions, raster_crop=edges,
                                 source_sha256=hashlib.sha256(source.read_bytes()).hexdigest(),
                                 capture_input_sha256=hashlib.sha256(target.read_bytes()).hexdigest()))
        write(dest / 'manifest.json', manifest)


def publish(root, rows, replacements, destination, previous):
    destination = destination or root
    previous = previous or root
    blind = destination / 'review'
    blind.mkdir(parents=True, exist_ok=True)
    mapping_file = destination / 'answer-key.json'
    mapping = read(mapping_file) if mapping_file.exists() else {}
    first_key = previous / 'answer-key.json'
    if replacements and previous != destination and first_key.is_file():
        unchanged = read(first_key)
        for row in rows:
            case = row['id']
            if not any((replacements[-1] / m / 'plan' / (case + '.json')).exists() for m in 'ABC') and case in unchanged:
                mapping[case] = unchanged[case]
    report = []
    for row in rows:
        case = row['id']
        findings, photos = {}, {}
        for mode in 'ABC':
            folder = root / mode
            for replacement in replacements:
                if (replacement / mode / 'plan' / (case + '.json')).exists():
                    folder = replacement / mode
            plan_row = read(folder / 'plan' / (case + '.json'))
            selection = folder / 'filters' / (case + '.json')
            result = read(selection) if selection.exists() else {}
            choice = frozen_choice(folder, case)
            item = {'evidence': str(folder.relative_to(root)), 'plan_code': plan_row.get('reason_code'),
                    'filter_code': result.get('reason_code'),
                    'crop': plan_row.get('crop_rect'), 'selection': choice, 'ready': False}
            export = folder / 'final' / case / 'photo.jpg'
            if choice and export.is_file():
                photos[mode] = export
                item['ready'] = True
            findings[mode] = item
        if set(photos) == set('ABC'):
            if case not in mapping:
                order = list('ABC')
                SystemRandom().shuffle(order)
                mapping[case] = order
            paths = [photos[mode] for mode in mapping[case]]
            with Image.open(root / 'inputs' / (case + '.jpg')) as sample:
                width, height = sample.size
            cell_width, cell_height = 550, 420
            sheet = Image.new('RGB', (cell_width * 3, cell_height + 40), '#282828')
            draw = ImageDraw.Draw(sheet)
            for column, path in enumerate(paths):
                with Image.open(path) as image:
                    if abs(image.width / image.height - width / height) > .005:
                        raise ValueError('Output aspect mismatch')
                    normalized = ImageOps.fit(image, (width, height), Image.Resampling.LANCZOS)
                    thumb = ImageOps.contain(normalized, (cell_width - 12, cell_height), Image.Resampling.LANCZOS)
                    sheet.paste(thumb, (column * cell_width + (cell_width - thumb.width)//2, (cell_height-thumb.height)//2))
                draw.text((column * cell_width + cell_width // 2, cell_height+6), str(column+1), fill='white')
                target = blind / case
                target.mkdir(exist_ok=True)
                normalized.save(target / f'{column+1}.jpg', quality=94)
            sheet.save(blind / (case + '.jpg'), quality=93)
        report.append(dict(id=case, intent=row['intent'], modes=findings))
    intro = ['# 构图与滤镜盲评', '',
             '每行是一种点选意图。同一行的三张照片采用同一份输入和同一输出尺寸。各行独立打乱顺序。先按意图比较主体保留和构图，再检查肤色、明暗和纹理。允许填写「相当」「偏好原色」或「都不合适」。',
             '', '在 [评分表](ratings.csv) 中填写你实际看到的差异。点开各行拼图后，可以打开单张大图检查细节。', '']
    ratings = []
    for entry in report:
        case = entry['id']
        if not all(record['ready'] for record in entry['modes'].values()):
            intro.append(f"- {entry['intent']}（本组输出不完整）")
            continue
        intro.extend([f"## {entry['intent']}", '',
                      f"![三张匿名照片]({case}.jpg)", '',
                      ' · '.join(f'[{column} 号大图]({case}/{column}.jpg)' for column in (1, 2, 3)), ''])
        ratings.append([case, entry['intent'], '', '', '', '', ''])
    (blind / 'README.md').write_text('\n'.join(intro) + '\n')
    if not (blind / 'ratings.csv').exists():
        with (blind / 'ratings.csv').open('w', encoding='utf-8-sig', newline='') as fp:
            writer = csv.writer(fp)
            writer.writerow(['用例', '点选意图', '偏好编号或相当/原色/都不合适', '主体与构图',
                             '颜色自然度', '风格差异', '纹理、高光与暗部缺陷'])
            writer.writerows(ratings)
    write(mapping_file, mapping)
    write(destination / 'results.json', report)


def verify_exports(root, review):
    from server.filters import _sample_luma
    required = {r['id']: r['required_regions'] for r in read(INTENTS)['cases']}
    checks = []
    for item in read(review / 'results.json'):
        case = item['id']
        for mode, record in item['modes'].items():
            folder = root / record['evidence']
            source = folder / 'crops' / (case + '.jpg')
            output = folder / 'final' / case / 'photo.jpg'
            crop = next(r for r in read(folder / 'crops/manifest.json') if r['id'] == case)
            export = read(folder / 'final' / case / 'export.json')
            selected = frozen_choice(folder, case)
            if (export['filter_id'], export['strength']) != (selected['filter_id'], selected['strength']):
                raise ValueError(f'Saved recipe differs from selection for {mode}/{case}')
            with Image.open(source) as original:
                base = _sample_luma(upright_srgb(original))
            with Image.open(output) as result:
                size = result.size
                orientation = result.getexif().get(274, 1)
                after = _sample_luma(upright_srgb(result))
            left, top, right, bottom = crop['raster_crop']
            if size != (right-left, bottom-top) or orientation != 1:
                raise ValueError(f'Saved bounds differ from planned raster for {mode}/{case}')
            left, top, right, bottom = record['crop']
            for name, (l, t, r, b) in required[case].items():
                if l + 1e-5 < left or t + 1e-5 < top or r > right + 1e-5 or b > bottom + 1e-5:
                    raise ValueError(f'Lost {name} for {mode}/{case}')
            shadows = sum(a > 5 >= b and a - b >= 3 for a, b in zip(base, after))
            highlights = sum(a < 250 <= b and b - a >= 3 for a, b in zip(base, after))
            checks.append(dict(id=case, mode=mode, size=size, exif_orientation=orientation,
                               source_sha256=crop['source_sha256'], export_sha256=hashlib.sha256(output.read_bytes()).hexdigest(),
                               required_regions_retained=True, shadow_fraction=round(shadows / len(base), 5),
                               highlight_fraction=round(highlights / len(base), 5), **export))
    write(review / 'file-checks.json', checks)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('stage', choices=['inputs', 'plan', 'select', 'refine', 'crops', 'publish', 'verify'])
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--modes', default='ABC')
    parser.add_argument('--baseline', default='http://127.0.0.1:8793')
    parser.add_argument('--current', default='http://127.0.0.1:8787')
    parser.add_argument('--cases', nargs='+', help='Run only these IDs from the frozen intent manifest')
    parser.add_argument('--replay-bound-stage', action='store_true',
                        help='Refine the archived, validated plan/trials using the local server code and provider')
    parser.add_argument('--replacement', type=Path, action='append', default=[],
                        help='Use cases rerun in this subdirectory. Repeat in chronological order.')
    parser.add_argument('--review-output', type=Path, help='Publish a separate review without changing previous photos')
    parser.add_argument('--previous-review', type=Path, help='Keep blind labels for unchanged cases from this review')
    parser.add_argument('--workers', type=int, default=3)
    args = parser.parse_args()
    rows = read(INTENTS)['cases']
    if args.cases:
        selected = set(args.cases)
        if not selected <= {row['id'] for row in rows}:
            parser.error('unknown case ID')
        rows = [row for row in rows if row['id'] in selected]
    if args.stage == 'inputs':
        stage_inputs(args.output, rows)
    elif args.stage == 'crops':
        export_inputs(args.output, rows, args.modes)
    elif args.stage == 'verify':
        verify_exports(args.output, args.review_output or args.output)
    elif args.stage == 'publish':
        publish(args.output, rows, args.replacement, args.review_output, args.previous_review)
    else:
        fn = {'plan': plan, 'select': select_joint, 'refine': refine}[args.stage]
        work = [(args.output, row, mode, args.baseline if mode == 'A' else args.current)
                for row in rows for mode in args.modes if args.stage != 'select' or mode == 'C']
        if args.stage == 'refine' and args.replay_bound_stage:
            work = [(*item, True) for item in work]
        with ThreadPoolExecutor(args.workers) as pool:
            list(pool.map(lambda item: fn(*item), work))


if __name__ == '__main__':
    main()
