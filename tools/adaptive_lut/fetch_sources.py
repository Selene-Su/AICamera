#!/usr/bin/env python3
"""Fetch only hash-pinned source artifacts; run before convert.py in a clean checkout."""
from pathlib import Path
import hashlib
import json
import urllib.request
ROOT = Path(__file__).resolve().parents[2]
manifest = json.loads(Path(__file__).with_name('source_manifest.json').read_text())
for item in manifest['files'].values():
    path = ROOT / item['file']
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        data = urllib.request.urlopen(item['url'], timeout=60).read()
        assert len(data) == item['sizeBytes'] and hashlib.sha256(data).hexdigest() == item['sha256']
        path.write_bytes(data)
    assert hashlib.sha256(path.read_bytes()).hexdigest() == item['sha256'], str(path)
    print(f"verified {path.relative_to(ROOT)}")
