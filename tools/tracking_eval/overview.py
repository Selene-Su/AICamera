"""Write host-side camera coordinates and a contact sheet from the rendered inputs."""

import argparse
import json
from pathlib import Path
import subprocess
import tempfile

from PIL import Image, ImageDraw, ImageFont, ImageOps

if __package__:
    from .evaluate import find_ffmpeg, load_fixtures, media_credit, read_json
else:
    from evaluate import find_ffmpeg, load_fixtures, media_credit, read_json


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


def write_motion_video(sequence_dir, image_bgr, scene, fps):
    """Draw the source-space camera path beside the exact clean frame shown to Android."""
    with (sequence_dir / 'viewports.json').open(encoding='utf-8') as stream:
        windows = [entry['viewport'] for entry in json.load(stream)['frames']]
    with (sequence_dir / 'input/manifest.json').open(encoding='utf-8') as stream:
        frames = json.load(stream)['frames']
    if len(windows) != len(frames) or not frames:
        raise ValueError('Camera frames and trajectory must have the same nonzero length')
    source = ImageOps.contain(Image.fromarray(image_bgr[:, :, ::-1]), (520, 410), Image.Resampling.LANCZOS)
    draw = ImageDraw.Draw(source)
    start, end, current, subject = '#ff665c', '#52e394', '#ffc84d', '#55dafa'
    for box, color in ((windows[0], start), (windows[-1], end), (scene['target'], subject)):
        outline(draw, source.size, box, color, 4)
    centers = [((x + w / 2) * (source.width - 1), (y + h / 2) * (source.height - 1)) for x, y, w, h in windows]
    draw.line(centers, fill=current, width=2)
    background = Image.new('RGB', (1152, 500), '#162029')
    bg = ImageDraw.Draw(background)
    title, small = ImageFont.load_default(size=23), ImageFont.load_default(size=17)
    bg.text((16, 14), 'Source photo and camera windows', font=title)
    bg.text((550, 14), 'Camera input', font=title)
    for x, label, color in zip([16, 102, 171, 280], ['Start', 'End', 'Camera', 'Subject'], (start, end, current, subject)):
        bg.rectangle((x, 470, x + 11, 481), fill=color)
        bg.text((x + 16, 464), label, fill='white', font=small)
    command = [find_ffmpeg(None), '-v', 'error', '-nostdin', '-n', '-f', 'rawvideo', '-pix_fmt', 'rgb24',
               '-s', '1152x500', '-r', str(fps), '-i', 'pipe:0', '-an', '-c:v', 'libx264', '-preset', 'fast',
               '-crf', '19', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', '-metadata',
               f"comment={media_credit({'source': scene['photo']})}", str(sequence_dir / 'motion.mp4')]
    with subprocess.Popen(command, stdin=subprocess.PIPE) as encoder:
        try:
            for i, (window, frame) in enumerate(zip(windows, frames, strict=True)):
                canvas = background.copy()
                annotated = source.copy()
                draw = ImageDraw.Draw(annotated)
                outline(draw, source.size, window, current, 2)
                cx, cy = centers[i]
                draw.ellipse((cx - 4, cy - 4, cx + 4, cy + 4), fill=current)
                canvas.paste(annotated, (16 + (520 - annotated.width) // 2, 50 + (410 - annotated.height) // 2))
                with Image.open(sequence_dir / 'input' / frame['path']) as jpeg:
                    view = ImageOps.contain(jpeg.convert('RGB'), (586, 410), Image.Resampling.LANCZOS)
                canvas.paste(view, (550 + (586 - view.width) // 2, 50 + (410 - view.height) // 2))
                ImageDraw.Draw(canvas).text((550, 464), f"{scene['id']}    {frame['timestampMs'] / 1000:.2f} s    "
                                            f"{windows[0][2] / window[2]:.2f}x", font=small)
                encoder.stdin.write(canvas.tobytes())
        finally:
            encoder.stdin.close()
        if encoder.wait():
            raise RuntimeError('Could not encode trajectory video')


def main():
    """Combine a recorded Android evaluation and its original camera path for review."""
    parser = argparse.ArgumentParser(description=main.__doc__)
    parser.add_argument('--fixtures', type=Path, required=True, help='photo-motion fixture directory')
    parser.add_argument('--run', type=Path, required=True, help='Android run directory containing evaluation/summary.json')
    parser.add_argument('--sequence', required=True)
    parser.add_argument('--mode', choices=('step', 'realtime'), default='step')
    parser.add_argument('--output', required=True, type=Path, help='New side-by-side .mp4 video')
    args = parser.parse_args()
    try:
        fixture = next((item for item in load_fixtures(args.fixtures, Image) if item['id'] == args.sequence), None)
        if not fixture:
            raise ValueError('Unknown fixture sequence')
        evaluation = args.run / 'evaluation'
        report = read_json(evaluation / 'summary.json')['modes'][args.mode]['sequences'][args.sequence]
        if report['fixtureSha256'] != fixture['sha256']:
            raise ValueError('The evaluated camera frames differ from the requested fixtures')
        if args.output.suffix.lower() != '.mp4' or args.output.exists():
            raise ValueError('--output must name a new .mp4')
        motion = args.fixtures / args.sequence / 'motion.mp4'
        replay = evaluation / report['artifacts']['replay']
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=args.output.parent) as tmp:
            encoded = Path(tmp) / 'side-by-side.mp4'
            subprocess.run([find_ffmpeg(None), '-v', 'error', '-nostdin', '-i', str(motion), '-i', str(replay),
                            '-filter_complex', '[0:v]crop=544:500:0:0[left];[1:v]scale=-2:500,setsar=1[right];'
                            '[left][right]hstack=inputs=2:shortest=1', '-an', '-c:v', 'libx264', '-preset', 'fast',
                            '-crf', '18', '-pix_fmt', 'yuv420p', '-movflags', '+faststart',
                            '-metadata', 'comment=' + media_credit(fixture), str(encoded)], check=True)
            args.output.hardlink_to(encoded)
    except (KeyError, ValueError, OSError, subprocess.CalledProcessError) as err:
        parser.exit(1, f'Overview failed: {err}\n')
    print(args.output)


if __name__ == '__main__':
    main()
