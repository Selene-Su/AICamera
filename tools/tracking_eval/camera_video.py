#!/usr/bin/env python3
"""Export a fixture's camera pixels as a constant-frame-rate H.264 MP4."""

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

if __package__:
    from .evaluate import find_ffmpeg, is_number, read_json
else:
    from evaluate import find_ffmpeg, is_number, read_json


def preview_filter(size, window):
    x, y, width, height = window
    if not all(is_number(value) for value in window) or min(x, y) < 0 or min(width, height) <= 0:
        raise ValueError("Preview window must contain finite normalized x, y, width and height")
    if x + width > 1 or y + height > 1:
        raise ValueError("Preview window must fit within the frame")
    frame_w, frame_h = (2 * ((dimension + 1) // 2) for dimension in size)
    # Position both edges on the chroma grid of the H.264 video.
    left, top = 2 * round(x * frame_w / 2), 2 * round(y * frame_h / 2)
    inner_w = 2 * round((x + width) * frame_w / 2) - left
    inner_h = 2 * round((y + height) * frame_h / 2) - top
    right, bottom = frame_w - left - inner_w, frame_h - top - inner_h
    if min(inner_w, inner_h) < 2:
        raise ValueError("Preview window is unrepresentable at the input resolution")
    filters = [f"scale={inner_w}:{inner_h}", f"pad={frame_w}:{frame_h}:{left}:{top}"]
    # FFmpeg fillborders supports at most half the frame on each edge.
    # Wider unused margins keep pad's black fill.
    if max(left, right) <= frame_w // 2 and max(top, bottom) <= frame_h // 2:
        filters.append(f"fillborders=left={left}:right={right}:top={top}:bottom={bottom}:mode=smear")
    return ",".join([*filters, "setsar=1"])


def export_video(manifest, output, hold_start=0.0, hold_end=0.0, ffmpeg=None, preview_window=None):
    from PIL import Image

    directory = manifest.parent.resolve()
    if output.suffix.lower() != ".mp4":
        raise ValueError("Output must be an .mp4 file")
    if output.exists() or output.is_symlink():
        raise FileExistsError(f"Output already exists: {output}")
    request = read_json(manifest)
    fps, frames = request["fps"], request["frames"]
    if not is_number(fps) or not 1 <= fps <= 240 or not frames:
        raise ValueError("Expected at least one frame and a frame rate between 1 and 240 Hz")
    if not all(is_number(value) and value >= 0 for value in (hold_start, hold_end)):
        raise ValueError("Hold durations must be finite, nonnegative seconds")
    first_time = frames[0]["timestampMs"]
    if not is_number(first_time) or first_time < 0:
        raise ValueError("Invalid first frame timestamp")
    fixture_index = read_json(directory.parent.parent / "manifest.json")
    source = next((entry.get("source") for entry in fixture_index["sequences"]
                   if entry["id"] == request["sequenceId"]), None)
    if not source:
        raise ValueError(f"Missing photo credit for {request['sequenceId']} in fixture index")
    credit = " | ".join(str(source[key]) for key in ("title", "author", "sourceUrl", "license", "licenseUrl")
                        if source.get(key))
    start_frames, end_frames = round(hold_start * fps), round(hold_end * fps)
    ffmpeg = find_ffmpeg(ffmpeg)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".camera-video-", dir=output.parent) as temp:
        # Concatenate the exact JPEG whitelist, in manifest order, for the MJPEG demuxer.
        # Never glob the input directory or open annotations, reports or prediction files.
        stream = Path(temp) / "frames.mjpeg"
        with stream.open("wb") as spool:
            size = None
            for index, frame in enumerate(frames):
                timestamp = frame["timestampMs"]
                if not is_number(timestamp) or abs(timestamp - first_time - index * 1000 / fps) > 1:
                    raise ValueError(f"Frame {index} does not follow the declared constant frame rate")
                path = (directory / frame["path"]).resolve()
                if not path.is_relative_to(directory) or path.suffix.lower() not in (".jpeg", ".jpg"):
                    raise ValueError(f"Unexpected JPEG path: {path}")
                with path.open("rb") as pixels:
                    with Image.open(pixels) as image:
                        if image.format != "JPEG" or (size is not None and image.size != size):
                            raise ValueError(f"Expected JPEG frames of the same size: {path}")
                        size = image.size
                    pixels.seek(0)
                    shutil.copyfileobj(pixels, spool)

        encoded = Path(temp) / "camera.mp4"
        filters = (f"tpad=start={start_frames}:start_mode=clone:stop={end_frames}:stop_mode=clone,"
                   "pad=ceil(iw/2)*2:ceil(ih/2)*2")
        if preview_window is not None:
            filters = preview_filter(size, preview_window) + "," + filters
        command = [ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-xerror",
                   "-f", "mjpeg", "-framerate", str(fps), "-noautorotate", "-i", str(stream),
                   "-an", "-map_metadata", "-1", "-vf", filters, "-c:v", "libx264", "-crf", "18",
                   "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-metadata", f"artist={source.get('author', '')}",
                   "-metadata", f"comment=Cropped camera views derived from {credit}", str(encoded)]
        subprocess.run(command, check=True)
        # Publish only a complete encode, preserving an output created by another run.
        os.link(encoded, output)
    return len(frames) + start_frames + end_frames, fps


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True, type=Path, help="Generated <sequence>/input/manifest.json")
    parser.add_argument("--output", required=True, type=Path, help="New MP4 file for the emulator rear camera")
    parser.add_argument("--hold-start", type=float, default=0, metavar="SECONDS",
                        help="Extra time to tap the first view before movement")
    parser.add_argument("--hold-end", type=float, default=0, metavar="SECONDS",
                        help="Extra time to observe the final view or press the shutter")
    parser.add_argument("--preview-window", type=float, nargs=4, metavar=("X", "Y", "W", "H"),
                        help="Fit the full view into the emulator's measured visible rectangle "
                             "in normalized video coordinates")
    parser.add_argument("--ffmpeg", help="Explicit FFmpeg executable")
    args = parser.parse_args()
    try:
        count, fps = export_video(args.input, args.output, args.hold_start, args.hold_end,
                                  args.ffmpeg, args.preview_window)
    except (ValueError, OSError, KeyError, TypeError, ImportError, subprocess.CalledProcessError) as error:
        sys.exit(f"Camera video export failed: {error}")
    print(f"{args.output} ({count} frames, {fps} fps, {count / fps:g} s)")


if __name__ == "__main__":
    main()
