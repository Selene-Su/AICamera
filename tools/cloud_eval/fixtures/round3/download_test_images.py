#!/usr/bin/env python3
"""Download and verify the fixed photography assets listed in a JSON manifest.

Requires Python 3.9+ and Pillow. Original downloaded bytes are kept unchanged.
This is a test-asset utility, not an AICamera renderer or integration test.
"""

import argparse
import hashlib
import json
import os
import re
import sys
import tempfile
import warnings
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

try:
    from PIL import Image
except ImportError:
    raise SystemExit("Missing dependency. Run: python -m pip install Pillow")


SAFE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,79}\Z")
SAFE_FILENAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,119}\Z")
EXTENSIONS = {
    ".jpg": "JPEG", ".jpeg": "JPEG", ".png": "PNG",
    ".webp": "WEBP", ".tif": "TIFF", ".tiff": "TIFF",
}
WINDOWS_RESERVED = {"CON", "PRN", "AUX", "NUL"} | {
    f"{prefix}{number}" for prefix in ("COM", "LPT") for number in range(1, 10)
}
REQUIRED = ("id", "filename", "source_page", "download_url", "author",
            "license", "license_url", "scene", "checks")
Image.MAX_IMAGE_PIXELS = 80_000_000


def now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def https_url(value):
    if not isinstance(value, str):
        raise ValueError("download_url must be a string")
    parsed = urlsplit(value)
    if (parsed.scheme != "https" or not parsed.hostname or
            parsed.username or parsed.password or "\n" in value or "\r" in value):
        raise ValueError("download_url must be an HTTPS URL without credentials")
    return value


class HTTPSRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, newurl):
        https_url(newurl)
        return super().redirect_request(request, fp, code, message, headers, newurl)


def read_manifest(path):
    data = json.loads(path.read_text(encoding="utf-8-sig"))
    if not isinstance(data, dict) or data.get("schema_version") != 1:
        raise ValueError("manifest schema_version must be 1")
    entries = data.get("images")
    if not isinstance(entries, list) or not entries:
        raise ValueError("manifest images must be a non-empty list")
    seen_ids, seen_names = set(), set()
    for entry in entries:
        if not isinstance(entry, dict) or any(key not in entry for key in REQUIRED):
            raise ValueError("each image needs: " + ", ".join(REQUIRED))
        item_id, name = entry["id"], entry["filename"]
        if not isinstance(item_id, str) or not SAFE_ID.fullmatch(item_id):
            raise ValueError("unsafe or invalid image id")
        if (not isinstance(name, str) or not SAFE_FILENAME.fullmatch(name) or
                ".." in name or name.endswith(".") or
                name.split(".")[0].upper() in WINDOWS_RESERVED or
                Path(name).suffix.lower() not in EXTENSIONS):
            raise ValueError(f"unsafe or unsupported filename for {item_id}")
        if item_id in seen_ids or name.casefold() in seen_names:
            raise ValueError(f"duplicate id or filename for {item_id}")
        seen_ids.add(item_id)
        seen_names.add(name.casefold())
        https_url(entry["download_url"])
        for key in ("source_page", "author", "license", "license_url", "scene"):
            if not isinstance(entry[key], str) or not entry[key].strip():
                raise ValueError(f"{item_id}: {key} must be a non-empty string")
        if not isinstance(entry["checks"], list) or not all(
                isinstance(value, str) for value in entry["checks"]):
            raise ValueError(f"{item_id}: checks must be a list of strings")
        expected = entry.get("expected_sha256")
        if expected is not None and not re.fullmatch(r"[a-fA-F0-9]{64}", expected):
            raise ValueError(f"{item_id}: invalid expected_sha256")
    return entries


def inspect_image(path, filename, min_side, max_bytes):
    if path.is_symlink() or not path.is_file():
        raise ValueError("image is missing, not a regular file, or is a symlink")
    size = path.stat().st_size
    if size <= 0 or size > max_bytes:
        raise ValueError(f"image size {size} is outside 1..{max_bytes} bytes")
    with warnings.catch_warnings():
        warnings.simplefilter("error", Image.DecompressionBombWarning)
        with Image.open(path) as image:
            image.verify()
        with Image.open(path) as image:
            image.load()
            width, height = image.size
            if min(width, height) < min_side:
                raise ValueError(f"image is {width}x{height}; shortest side must be >= {min_side}")
            if image.format != EXTENSIONS[Path(filename).suffix.lower()]:
                raise ValueError(f"actual format {image.format} does not match {filename}")
            if getattr(image, "n_frames", 1) != 1:
                raise ValueError("a single-frame photograph is required")
            info = {"width": width, "height": height, "format": image.format,
                    "mode": image.mode, "exif_orientation": image.getexif().get(274, 1),
                    "has_icc_profile": bool(image.info.get("icc_profile"))}
    return {**info, "size_bytes": size, "sha256": sha256(path)}


def atomic_json(path, data):
    if path.is_symlink():
        raise ValueError(f"refusing to replace symlink: {path.name}")
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent,
                                         prefix=".asset-report-", suffix=".tmp", delete=False) as stream:
            temporary = Path(stream.name)
            json.dump(data, stream, ensure_ascii=False, indent=2)
            stream.write("\n")
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        if temporary and temporary.exists():
            temporary.unlink()


def read_lock(path):
    if path.is_symlink():
        raise ValueError("assets.lock.json may not be a symlink")
    if not path.exists():
        return {}
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise ValueError("existing assets.lock.json must be an object")
    entries = data.get("images")
    if data.get("schema_version") != 1 or not isinstance(entries, list):
        raise ValueError("existing assets.lock.json has an unsupported format")
    result = {}
    for entry in entries:
        if not isinstance(entry, dict) or not isinstance(entry.get("id"), str):
            raise ValueError("existing assets.lock.json contains an invalid image record")
        if entry["id"] in result:
            raise ValueError("existing assets.lock.json contains duplicate image ids")
        result[entry["id"]] = entry
    return result


def verify_expected(info, entry, previous):
    expected = entry.get("expected_sha256")
    if expected and info["sha256"] != expected.lower():
        raise ValueError("SHA-256 differs from expected_sha256 in manifest")
    if previous and previous.get("sha256") != info["sha256"]:
        raise ValueError("SHA-256 differs from existing lock; file was not overwritten")


def get_one(entry, output, previous, args):
    target = output / entry["filename"]
    if target.is_symlink():
        raise ValueError("refusing image symlink")
    if previous and (previous.get("filename") != entry["filename"] or
                     previous.get("download_url") != entry["download_url"]):
        raise ValueError("filename or download URL changed since lock; use a new output directory")
    downloaded, final_url, content_type = False, None, None
    if target.exists():
        info = inspect_image(target, entry["filename"], args.min_side, args.max_bytes)
        verify_expected(info, entry, previous)
    else:
        if args.verify_only:
            raise ValueError("file is missing; --verify-only never downloads")
        temporary = None
        try:
            request = Request(entry["download_url"], headers={
                "User-Agent": "AICamera-TestAssetDownloader/1.0 (local photography tests)",
                "Accept": "image/*,application/octet-stream;q=0.8",
            })
            opener = build_opener(HTTPSRedirects())
            with opener.open(request, timeout=args.timeout) as response:
                if response.status != 200:
                    raise ValueError(f"unexpected HTTP status {response.status}")
                final_url = https_url(response.geturl())
                content_type = response.headers.get_content_type()
                if not (content_type.startswith("image/") or content_type in
                        ("application/octet-stream", "binary/octet-stream")):
                    raise ValueError(f"server returned {content_type}, not an image")
                declared = response.headers.get("Content-Length")
                if declared and int(declared) > args.max_bytes:
                    raise ValueError("HTTP Content-Length exceeds --max-bytes")
                with tempfile.NamedTemporaryFile(dir=output, prefix=".asset-download-",
                                                 suffix=".tmp", delete=False) as stream:
                    temporary = Path(stream.name)
                    size = 0
                    while True:
                        chunk = response.read(1024 * 256)
                        if not chunk:
                            break
                        size += len(chunk)
                        if size > args.max_bytes:
                            raise ValueError("download exceeds --max-bytes")
                        stream.write(chunk)
                    stream.flush()
                    os.fsync(stream.fileno())
            info = inspect_image(temporary, entry["filename"], args.min_side, args.max_bytes)
            verify_expected(info, entry, previous)
            # Atomic and exclusive: a concurrent/new file is never silently replaced.
            os.link(temporary, target)
            downloaded = True
        finally:
            if temporary and temporary.exists():
                temporary.unlink()
    record = {key: entry[key] for key in REQUIRED}
    record.update(info)
    record.update({
        "verified_at": now(),
        "fetched_at": now() if downloaded else (previous or {}).get("fetched_at"),
        "provenance": "downloaded_by_tool" if downloaded else
                      (previous or {}).get("provenance", "local_existing_source_unverified"),
        "final_url": final_url if downloaded else (previous or {}).get("final_url"),
        "http_content_type": content_type if downloaded else
                             (previous or {}).get("http_content_type"),
    })
    status = "downloaded_and_verified" if downloaded else "verified_existing"
    return record, status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=Path(__file__).with_name("manifest.json"))
    parser.add_argument("--output", type=Path, default=Path("test-images"))
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--ids", nargs="+", help="Only these image IDs; space- or comma-separated")
    parser.add_argument("--min-side", type=int, default=480)
    parser.add_argument("--max-bytes", type=int, default=40 * 1024 * 1024)
    parser.add_argument("--timeout", type=float, default=25.0, help="Socket timeout in seconds")
    args = parser.parse_args()
    if args.min_side < 1 or args.max_bytes < 1 or not 0 < args.timeout <= 60:
        parser.error("min-side/max-bytes must be positive; timeout must be in (0, 60]")
    try:
        entries = read_manifest(args.manifest)
        requested = {value for group in (args.ids or []) for value in group.split(",") if value}
        unknown = requested - {entry["id"] for entry in entries}
        if unknown:
            raise ValueError("unknown --ids: " + ", ".join(sorted(unknown)))
        selected = [entry for entry in entries if not requested or entry["id"] in requested]
        args.output.mkdir(parents=True, exist_ok=True)
        output = args.output.resolve()
        lock_path = output / "assets.lock.json"
        records = read_lock(lock_path)
    except (ValueError, OSError, TypeError) as error:
        print(f"SETUP ERROR: {error}", file=sys.stderr)
        return 2
    errors, successes = [], []
    for entry in selected:
        try:
            record, status = get_one(entry, output, records.get(entry["id"]), args)
            records[entry["id"]] = record
            successes.append({"id": entry["id"], "status": status})
            print(f"OK {entry['id']}: {status} {record['width']}x{record['height']} "
                  f"sha256={record['sha256']}")
        except Exception as error:
            issue = {"id": entry["id"], "filename": entry["filename"],
                     "download_url": entry["download_url"],
                     "error_type": type(error).__name__, "error": str(error), "at": now()}
            errors.append(issue)
            print(f"FAIL {entry['id']}: {type(error).__name__}: {error}", file=sys.stderr)
    try:
        atomic_json(lock_path, {"schema_version": 1, "updated_at": now(),
                               "images": list(records.values())})
        atomic_json(output / "download_errors.json", {"schema_version": 1,
                    "run_at": now(), "manifest_sha256": sha256(args.manifest),
                    "verify_only": args.verify_only, "selected_ids": [entry["id"] for entry in selected],
                    "succeeded": successes, "errors": errors})
    except (ValueError, OSError) as error:
        print(f"REPORT ERROR: {error}", file=sys.stderr)
        return 2
    print(f"Result: {len(successes)} passed, {len(errors)} failed. Reports: {output}")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
