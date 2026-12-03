"""Write host-side camera coordinates and a contact sheet from the rendered inputs."""

import json
from PIL import Image, ImageDraw, ImageFont, ImageOps

if __package__:
    from .evaluate import media_credit
else:
    from evaluate import media_credit


def outline(draw, size, box, color, width=3):
    x, y, w, h = box
    draw.rectangle((x * (size[0] - 1), y * (size[1] - 1),
                    (x + w) * (size[0] - 1), (y + h) * (size[1] - 1)),
                   outline=color, width=width)


def write_overview(sequence_dir, image_bgr, scene, windows, input_frames, truth_frames, tap):
    frames = [{"frameIndex": i, "timestampMs": entry["timestampMs"], "viewport": window}
              for i, (entry, window) in enumerate(zip(input_frames, windows, strict=True))]
    path_record = {"sequenceId": scene["id"], "coordinates": "source-normalized xywh, origin top-left",
                   "frames": frames}
    (sequence_dir / "viewports.json").write_text(
        json.dumps(path_record, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8")

    start, end, path, target = "#ff665c", "#52e394", "#ffc84d", "#55dafa"
    ink, paper = "#edf2f6", "#19232b"
    source = ImageOps.contain(Image.fromarray(image_bgr[:, :, ::-1]), (480, 400),
                              method=Image.Resampling.LANCZOS)
    draw = ImageDraw.Draw(source)
    for window, color in ((windows[0], start), (windows[-1], end)):
        outline(draw, source.size, window, color)
    centers = [((x + w / 2) * (source.width - 1), (y + h / 2) * (source.height - 1))
               for x, y, w, h in windows]
    draw.line(centers, fill=path, width=3)
    for (x, y), color in zip((centers[0], centers[-1]), (start, end)):
        draw.ellipse((x - 4, y - 4, x + 4, y + 4), fill=color)
    outline(draw, source.size, scene["target"], target, 2)

    panels = [("Source photo", source)]
    for i in sorted({0, len(windows) // 2, len(windows) - 1}):
        with Image.open(sequence_dir / "input" / input_frames[i]["path"]) as jpeg:
            view = ImageOps.contain(jpeg.convert("RGB"), (320, 400), method=Image.Resampling.LANCZOS)
        draw = ImageDraw.Draw(view)
        truth = truth_frames[i]
        if truth["bbox"] is not None:
            outline(draw, view.size, truth["bbox"], target if truth["visible"] else "#9ba7af", 2)
        if i == tap["frameIndex"]:
            x, y = tap["x"] * (view.width - 1), tap["y"] * (view.height - 1)
            draw.ellipse((x - 5, y - 5, x + 5, y + 5), outline="white", width=2)
        panels.append((f'Frame {i}  /  {input_frames[i]["timestampMs"]} ms', view))

    gap = 16
    width = sum(panel.width for _, panel in panels) + gap * (len(panels) + 1)
    height = max(panel.height for _, panel in panels)
    # A narrow or single-frame input still needs space for the legend.
    sheet = Image.new("RGB", (max(width, 600), height + 108), paper)
    draw = ImageDraw.Draw(sheet)
    font = ImageFont.load_default(size=16)
    draw.text((gap, 10), scene["id"], fill=ink, font=ImageFont.load_default(size=22))
    x = gap
    for label, color in (("Start window", start), ("End window", end), ("Center path", path),
                         ("Target box", target), ("Tap", "white")):
        draw.rectangle((x, 49, x + 10, 59), fill=color)
        draw.text((x + 16, 44), label, fill=ink, font=font)
        x += 32 + round(draw.textlength(label, font=font))
    x = gap
    for label, panel in panels:
        sheet.paste(panel, (x, 69))
        draw.text((x, 77 + height), label, fill=ink, font=font)
        x += panel.width + gap
    credit = media_credit({"source": scene["photo"]})
    sheet.save(sequence_dir / "overview.jpg", quality=91, comment=credit.encode("utf-8"))
