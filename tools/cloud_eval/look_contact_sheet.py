"""Lay out the Android baseline trials, new trial and saved JPEGs without modifying colors."""
import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, ImageOps


def read(path):
    return json.loads(path.read_text())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("catalog", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    samples = read(args.catalog / "inputs.json")
    assert samples == read(args.baseline / "inputs.json")
    width, height = 300, 225
    font = ImageFont.truetype("DejaVuSans.ttf", 16)
    small = ImageFont.truetype("DejaVuSans.ttf", 14)
    page = Image.new("RGB", (4 * width, 38 + len(samples) * (height + 36)), "white")
    draw = ImageDraw.Draw(page)
    for col, title in enumerate(("Original", "Baseline trial", "New lower strength", "New saved JPEG")):
        draw.text((col * width + 8, 9), title, fill="black", font=font)
    for index, sample in enumerate(samples):
        key = sample["id"]
        old = args.baseline / "frames" / key
        new = args.catalog / "frames" / key
        options = read(old / "options.json")
        record = read(new / "render.json")
        before = next(o for o in options if o["filter_id"] == sample["probe"])
        offered = [o for o in record["offered"] if o["preset"] == sample["probe"]]
        low = min(offered, key=lambda o: o["strength"])
        recipe = record["capture_recipe"]
        assert low["look_id"] == recipe["look_id"] and low["strength"] < recipe["strength"]
        columns = [(new / "NATURAL.png", key),
                   (old / (before["candidate_id"] + ".jpg"), f"{before['filter_id']}  {before['strength']:.0%}"),
                   (new / (low["candidate_id"] + ".jpg"), f"{low['look_id']}  {low['strength']:.1%}"),
                   (new / "capture.jpg", f"{recipe['look_id']}  {recipe['strength']:.0%}")]
        top = 38 + index * (height + 36)
        for col, (path, caption) in enumerate(columns):
            with Image.open(path) as image:
                tile = ImageOps.contain(image.convert("RGB"), (width - 8, height))
            x = col * width
            page.paste(tile, (x + (width - tile.width) // 2, top + (height - tile.height) // 2))
            draw.text((x + 8, top + height + 4), caption, fill="black", font=small)
    page.save(args.output, quality=93)


if __name__ == "__main__":
    main()
