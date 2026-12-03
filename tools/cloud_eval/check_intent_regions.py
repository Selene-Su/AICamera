"""Replay fixed, visually annotated subjects through the shipping Camera B SDK in Chromium."""
import argparse
from functools import partial
from hashlib import sha256
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from io import BytesIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread

from PIL import Image, ImageCms, ImageDraw, ImageOps
from playwright.sync_api import sync_playwright


ROOT = Path(__file__).resolve().parents[2]
SDK = ROOT / "modules/camera-b-sdk"
INTENTS = Path(__file__).with_name("samples") / "round3-intents.json"

# Same exported entry point as the WebView bridge, with its camera and model inputs.
RUN = """async ({id, subject, reference, shortSide}) => {
  const {analyzePhoto} = await import('/dist/index.js');
  const image = new Image();
  image.src = reference;
  await image.decode();
  const canvas = document.createElement('canvas');
  canvas.width = image.width;
  canvas.height = image.height;
  canvas.getContext('2d', {colorSpace:'srgb'}).drawImage(image,0,0);
  const request = {schemaVersion:'3.0',frameId:id, timestampMs:0, enableGuidance:true, subject,
    image:{width:image.width,height:image.height,sourceShortSide:shortSide,orientation:'upright',
      colorSpace:'sRGB',zoomRatio:1,maxZoomRatio:4,continuousZoom:true}};
  const start = performance.now();
  const response = await analyzePhoto(canvas, request, {framingOnly:true});
  return {request, response, duration_ms:Math.round(performance.now()-start)};
}"""


def read_srgb(path):
    with Image.open(path) as decoded:
        upright = ImageOps.exif_transpose(decoded)
        icc = upright.info.get("icc_profile")
        if icc:
            return ImageCms.profileToProfile(
                upright, ImageCms.ImageCmsProfile(BytesIO(icc)), ImageCms.createProfile("sRGB"), outputMode="RGB"
            )
        return upright.convert("RGB")


def inside(inner, outer):
    return all(x >= y - 1e-6 for x, y in zip(inner[:2], outer[:2])) and all(
        x <= y + 1e-6 for x, y in zip(inner[2:], outer[2:])
    )


def area_retained(region, crop):
    width = max(0, min(region[2], crop[2]) - max(region[0], crop[0]))
    height = max(0, min(region[3], crop[3]) - max(region[1], crop[1]))
    return width * height / ((region[2] - region[0]) * (region[3] - region[1]))


def inspect_choices(case, result, short_side):
    response = result["response"]
    if response.get("framingStatus") != "model" or response.get("status") != "ok":
        raise ValueError(f'{case["id"]} did not complete GAIC/NIMA inference: {response}')
    candidates = response["compositions"].copy()
    selected = response["recommendedCompositionId"]
    if response.get("guidance"):
        offset = response["guidance"]["composition"]
        candidates.append(offset)
        selected = offset["id"]
    checks = []
    for item in candidates:
        c = item["crop"]
        box = [c["x"], c["y"], c["x"] + c["width"], c["y"] + c["height"]]
        scale = item["zoomRatio"]
        checks.append({
            "id": item["id"], "selected": item["id"] == selected, "crop": box, "zoom": scale,
            "missing_regions": [name for name, region in case["required_regions"].items() if not inside(region, box)],
            "retained_region_fraction": {
                name: area_retained(region, box) for name, region in case["required_regions"].items()
            },
            "full_subject": inside(case["subject_box"], box),
            "valid_geometry": inside(box, [0, 0, 1, 1]) and min(c["width"], c["height"]) * short_side >= 480 - 1e-4
            and abs(c["width"] - c["height"]) < 1e-6 and abs(c["width"] * scale - 1) < 1e-6,
        })
    if sum(item["selected"] for item in checks) != 1:
        raise ValueError(f'{case["id"]} has no unique recommendation')
    return checks


def pixel_box(box, size):
    return tuple(min(size[i % 2] - 1, round(n * size[i % 2])) for i, n in enumerate(box))


def draw_row(sheet, index, case, reference, choice):
    x = (index % 2) * 536
    y = (index // 2) * 210
    crop = choice["crop"]
    shown = ImageOps.contain(reference, (256, 160))
    draw = ImageDraw.Draw(shown)
    draw.rectangle(pixel_box(crop, shown.size), outline="#34d9ed", width=2)
    for region in case["required_regions"].values():
        draw.rectangle(pixel_box(region, shown.size), outline="#ffce47", width=1)
    tx, ty = (round(pos * size) for pos, size in zip(case["tap"], shown.size))
    draw.ellipse((tx-3, ty-3, tx+3, ty+3), fill="#fff")
    # PIL crop right/bottom edges are exclusive; a full-frame choice preserves every pixel.
    selected_pixels = tuple(round(n * reference.size[i % 2]) for i, n in enumerate(crop))
    result = ImageOps.contain(reference.crop(selected_pixels), (256, 160))
    for column, tile in enumerate([shown, result]):
        sheet.paste(tile, (x + 4 + column * 266 + (256-tile.width)//2, y + 26 + (160-tile.height)//2))
    ImageDraw.Draw(sheet).text((x+8, y+5), f'{case["id"]}   {choice["zoom"]:.2f}x', fill="white")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path,
                        help="Image pack with manifest.json and test-images, or a photo directory with inputs.json")
    parser.add_argument("output", type=Path)
    parser.add_argument("--intents", type=Path, default=INTENTS)
    parser.add_argument("--reference-long-edge", type=int, default=1280,
                        help="Bound on the simulated source viewport; 0 keeps original resolution")
    parser.add_argument("--chromium", help="Optional path to a compatible Chromium executable")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    if (args.pack / "test-images").is_dir():
        image_dir = args.pack / "test-images"
        sources = {s["id"]: s for s in json.loads((args.pack / "manifest.json").read_text())["images"]}
    else:
        image_dir = args.pack
        sources = {s["id"]: {**s, "filename": s["file"]} for s in json.loads((args.pack / "inputs.json").read_text())}
    cases = json.loads(args.intents.read_text())["cases"]
    evidence = {"annotations_sha256": sha256(args.intents.read_bytes()).hexdigest(),
                "sdk_sha256": sha256((SDK / "dist/index.js").read_bytes()).hexdigest(),
                "models": {f.name: sha256(f.read_bytes()).hexdigest() for f in sorted((SDK / "assets/photo-models").glob("*.onnx"))},
                "cases": []}
    legend = "Left: source | white dot = tap, gold = required regions, cyan = selected crop. Right: selected view."
    sheet = Image.new("RGB", (1072, ((len(cases)+1)//2)*210+20), "#1e2023")
    with TemporaryDirectory() as staging, sync_playwright() as playwright:
        directory = Path(staging)
        (directory / "dist").symlink_to(SDK / "dist", target_is_directory=True)
        (directory / "assets").mkdir()
        (directory / "assets/photo-models").symlink_to(SDK / "assets/photo-models", target_is_directory=True)
        (directory / "index.html").write_text("<!doctype html><title>Camera B regression</title>")
        handler = partial(SimpleHTTPRequestHandler, directory=staging)
        with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
            thread = Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                browser = playwright.chromium.launch(headless=True, executable_path=args.chromium)
                evidence["chromium"] = browser.version
                page = browser.new_page()
                page.goto(f"http://127.0.0.1:{server.server_port}/")
                for i, case in enumerate(cases):
                    meta = sources[case["source_id"]]
                    path = image_dir / meta["filename"]
                    digest = sha256(path.read_bytes()).hexdigest()
                    if digest != meta["sha256"]:
                        raise ValueError(f"Source hash mismatch for {path}")
                    ref = read_srgb(path)
                    # The geometry check uses the simulated viewport's short side.
                    # The model gets a smaller 480-long-side analysis copy.
                    if args.reference_long_edge:
                        ref.thumbnail((args.reference_long_edge, args.reference_long_edge), Image.Resampling.LANCZOS)
                    model_input = ref.copy()
                    model_input.thumbnail((480, 480), Image.Resampling.LANCZOS)
                    filename = case["id"] + ".png"
                    model_input.save(directory / filename)
                    l, t, r, b = case["subject_box"]
                    subject = {"trackId": case["id"], "label": case["label"],
                               "bbox": {"x": l, "y": t, "width": r-l, "height": b-t}}
                    result = page.evaluate(RUN, {"id": case["id"], "subject": subject,
                                                  "reference": filename, "shortSide": min(ref.size)})
                    checks = inspect_choices(case, result, min(ref.size))
                    record = {**case, "source_sha256": digest, "reference_size": ref.size,
                              "source_to_reference": "upright, scaled to fit, full field of view",
                              **result, "checks": checks}
                    evidence["cases"].append(record)
                    winner = next(row for row in checks if row["selected"])
                    print(f'{case["id"]}: {winner["zoom"]:.2f}x, {len(checks)} candidates', flush=True)
                    draw_row(sheet, i, case, ref, winner)
                browser.close()
            finally:
                server.shutdown()
                thread.join()
    ImageDraw.Draw(sheet).text((6,sheet.height-18), legend, fill="white")
    sheet.save(args.output / "region-checks.jpg", quality=93)
    (args.output / "model-regions.json").write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n")
    if any(c["missing_regions"] or not c["full_subject"] or not c["valid_geometry"]
           for row in evidence["cases"] for c in row["checks"]):
        raise SystemExit("One or more delivered crops failed a protected-region or geometry check")


if __name__ == "__main__":
    main()
