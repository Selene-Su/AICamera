#!/usr/bin/env python3
"""Verify or restore the YOLO detector pinned in the app's model manifest."""

import argparse
import hashlib
import json
import shutil
import tempfile
import urllib.request
from pathlib import Path


def matches(path, model):
    if not path.is_file() or path.stat().st_size != model["bytes"]:
        return False
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest() == model["sha256"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify-only", action="store_true", help="Verify without downloading")
    args = parser.parse_args()
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
    model = json.loads((assets / "model-manifest.json").read_text(encoding="utf-8"))
    target = assets / model["file"]
    if not matches(target, model):
        if args.verify_only:
            raise SystemExit(f"Missing or mismatched YOLO model: {target}")
        target.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=target.parent) as directory:
            candidate = Path(directory) / target.name
            with urllib.request.urlopen(model["source"], timeout=120) as response, candidate.open("wb") as out:
                shutil.copyfileobj(response, out)
            if not matches(candidate, model):
                raise SystemExit("Downloaded YOLO file does not match the pinned size and SHA-256.")
            candidate.replace(target)
    print(f"Verified {target.name} ({model['bytes']} bytes, SHA-256 {model['sha256']})")


if __name__ == "__main__":
    main()
