"""Freeze the public fixtures, intent and independent evaluation split before running either version."""
from pathlib import Path
import argparse
import hashlib
import json
import shutil
from tools.cloud_eval.round3_compare import stage_inputs, INTENTS

ROOT = Path(__file__).resolve().parents[2]
SAMPLES = ROOT / 'tools/cloud_eval/samples'
CASES = {
    "still_life": ("dev", "保留咖啡杯与白碟的关系"),
    "architecture": ("dev", "突出纪念碑，同时保留周围天际线"),
    "cat-head": ("dev", None),
    "moraine-lake": ("dev", "保留山体、林线与湖面倒影的关系"),
    "similar_objects": ("holdout", "突出所选苹果，保留与相邻苹果的关系"),
    "portrait": ("holdout", "保留宇航员头部和可见制服"),
    "rock-climbing": ("holdout", "突出攀岩者，保留周围岩壁以表现高度"),
    "cityhall-night": ("holdout", None),
}

def prepare(dest):
    import tempfile
    rows = {r['id']: r for r in json.loads((SAMPLES / 'manifest.json').read_text())}
    old = {r['id']: r for r in json.loads(INTENTS.read_text())['cases']}
    dest.mkdir(parents=True, exist_ok=True)
    batch = []
    with tempfile.TemporaryDirectory() as tmp:
        pack = Path(tmp)
        stage_inputs(pack, [old[k] for k in CASES if k in old])
        for key, (split, intent) in CASES.items():
            if key in rows:
                row = dict(rows[key], label=rows[key]['legacy_label'], intent=intent)
                raw = SAMPLES / (key + '.jpg')
                assert hashlib.sha256(raw.read_bytes()).hexdigest() == row['sha256']
            else:
                row = dict(old[key])
                raw = pack / 'inputs' / (key + '.jpg')
                row['sha256'] = hashlib.sha256(raw.read_bytes()).hexdigest()
                row['anchor'] = row['tap']
            path = dest / (key + '.jpg')
            if not path.exists():
                shutil.copyfile(raw, path)
            assert hashlib.sha256(path.read_bytes()).hexdigest() == row['sha256']
            row['scope'] = 'part' if key == 'cat-head' else 'whole'
            row['split'] = split
            row.setdefault('required_regions', {'selection': row['subject_box']})
            batch.append(row)
    (dest / 'manifest.json').write_text(json.dumps(batch, ensure_ascii=False, indent=2) + '\n')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out', type=Path)
    prepare(parser.parse_args().out)
