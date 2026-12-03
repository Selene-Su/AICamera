"""Build, run and score tracking on a USB device or an explicitly selected Android emulator."""
import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import fcntl
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
from uuid import uuid4

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ARTIFACTS = ROOT / "artifacts/tracking-eval"
PACKAGE = "com.example.ai_camera"
TEST = f"{PACKAGE}.tracking.TrackingReplayInstrumentedTest#testReplaySequence"


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def save(path, obj):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n")
    temporary.replace(path)


def checked(args, **kwargs):
    return subprocess.run(args, cwd=ROOT, check=True, **kwargs)


def adb(*args, serial=None, timeout=180):
    command = [os.environ.get("AICAMERA_DEVICE_ADB") or ROOT / "scripts/adb.sh"]
    if serial:
        command.extend(["-s", serial])
    proc = checked([*command, *args], stdout=subprocess.PIPE, text=True, timeout=timeout)
    return proc.stdout.strip()


def select_device(requested, wait_seconds):
    if wait_seconds < 0:
        raise ValueError("--wait-device must be nonnegative")
    deadline = time.monotonic() + wait_seconds
    while True:
        try:
            return connected_device(requested)
        except (ValueError, subprocess.SubprocessError):
            if time.monotonic() >= deadline:
                raise
            time.sleep(min(5, max(0, deadline - time.monotonic())))


def connected_device(requested):
    devices = [line.split() for line in adb("devices", "-l", timeout=25).splitlines()]
    if requested:
        if any(len(row) >= 2 and row[:2] == [requested, "device"] for row in devices):
            return requested
    else:
        physical = [row[0] for row in devices if len(row) >= 2 and row[1] == "device"
                    and not row[0].startswith("emulator-")]
        if len(physical) == 1:
            return physical[0]
    raise ValueError(f"Select one authorized USB device with --serial ({devices})")


@contextmanager
def device_lock(serial):
    filename = hashlib.sha256(serial.encode()).hexdigest()[:16]
    lock = ARTIFACTS / f".{filename}.lock"
    lock.parent.mkdir(parents=True, exist_ok=True)
    with lock.open("a") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError(f"Another tracking replay is using {serial}")
        yield


@contextmanager
def replay_wakelock(serial, wake_events):
    # A locked HyperOS phone can suspend the GPU worker between the last
    # prediction and delegate teardown. Use a scoped, reference-counted lock.
    held = False
    stop = threading.Event()
    guard = None
    def wake_if_dozing():
        while not stop.wait(5):
            try:
                status = adb("shell", "if dumpsys power 2>/dev/null | "
                             "grep -qE 'mWakefulness=(Dozing|Asleep)'; then "
                             "cmd power wakeup && echo resumed; fi", serial=serial, timeout=6)
                if "resumed" in status:
                    wake_events.append(datetime.now(timezone.utc).isoformat())
            except subprocess.SubprocessError:
                continue
    try:
        command = "cmd power set-wakelock acquire SCREEN_BRIGHT_WAKE_LOCK"
        result = adb("shell", command + " 2>&1 || true", serial=serial)
        held = "held=true" in result
        if held:
            adb("shell", "cmd power wakeup >/dev/null 2>&1 || true", serial=serial)
            # Some ROMs enter doze even with the lock held between activities.
            guard = threading.Thread(target=wake_if_dozing, daemon=True)
            guard.start()
        yield
    finally:
        stop.set()
        if guard is not None:
            guard.join()
        if held:
            try:
                adb("shell", "cmd power set-wakelock release SCREEN_BRIGHT_WAKE_LOCK", serial=serial)
            except subprocess.SubprocessError:
                print("USB disconnected before wake lock release. On reconnection run: "
                      "adb shell cmd power set-wakelock release SCREEN_BRIGHT_WAKE_LOCK", file=sys.stderr)


def build_apps(run):
    docker = os.environ.get("AICAMERA_DOCKER") or shutil.which("docker") or shutil.which("docker.exe")
    if not docker:
        raise ValueError("Docker is required to compile the APKs. An existing build can be used with --build-dir.")
    # Resume the project's pinned container, also after a host reboot.
    checked(["bash", ROOT / "scripts/host-exec.sh", docker, "start", "aicamera-build"])
    log = run / "build.log"
    env = dict(os.environ, AICAMERA_DOCKER=shutil.which(docker) or docker)
    with log.open("w") as f:
        checked([ROOT / "scripts/fixed-docker-build.sh", "--benchmark"], stdout=f,
                stderr=subprocess.STDOUT, env=env)
    match = re.search(r"^Validated artifacts: (.+)$", log.read_text(), re.M)
    if not match:
        raise ValueError(f"No verified APK directory in {log}")
    return Path(match[1].strip())


def pack_inputs(directory, archive, zooms=None):
    # Only the pixel frames and first click cross ADB. The sibling truth.json
    # and any additional manifest fields are never included in this archive.
    request = load(directory / "manifest.json")
    tap = {k: request["tap"][k] for k in ("frameIndex", "x", "y")}
    if tap["frameIndex"] != 0:
        raise ValueError("Only a single initial click is supported")
    frames = []
    if zooms is not None and (len(zooms) != len(request["frames"]) or
                              not all(math.isfinite(z) and .5 <= z <= 5 for z in zooms)):
        raise ValueError("Cloud replay zoom metadata must cover each rendered frame and fit [.5, 5]")
    def readable(info):
        # Android must be able to read regular input files extracted by adb shell.
        info.mode = 0o644
        return info
    with tarfile.open(archive, "w") as tar:
        for index, row in enumerate(request["frames"]):
            source = (directory / row["path"]).resolve()
            if not source.is_relative_to(directory.resolve()) or source.suffix.lower() not in (".jpg", ".jpeg"):
                raise ValueError(f"Unexpected replay input {source}")
            name = f"frame-{index:05}.jpg"
            tar.add(source, arcname=name, recursive=False, filter=readable)
            entry = {"path": name, "timestampMs": row["timestampMs"]}
            if zooms is not None:
                entry["zoomRatio"] = zooms[index]
            frames.append(entry)
        header = {"sequenceId": request["sequenceId"], "fps": request["fps"], "tap": tap, "frames": frames}
        with tempfile.NamedTemporaryFile(mode="w") as f:
            json.dump(header, f)
            f.flush()
            tar.add(f.name, arcname="manifest.json", filter=readable)
    return len(frames)


def install_if_changed(path, package, serial):
    existing = adb("shell", f"pm path {package} || true", serial=serial)
    paths = [line[8:] for line in existing.splitlines() if line.startswith("package:")]
    signature = digest(path)
    if len(paths) == 1 and adb("shell", "sha256sum", paths[0], serial=serial).split()[0] == signature:
        return signature
    output = adb("install", "-r", "-t", str(path), serial=serial)
    if "Success" not in output:
        raise RuntimeError(f"Install of {package} failed: {output}")
    installed = adb("shell", "pm", "path", package, serial=serial).removeprefix("package:")
    if adb("shell", "sha256sum", installed, serial=serial).split()[0] != signature:
        raise RuntimeError(f"{package} installation hash mismatch")
    return signature


def cloud_windows(directory):
    path = directory / "viewports.json"
    if not path.is_file():
        raise ValueError("Cloud replay requires fixtures generated with --overview for frame zoom metadata")
    viewports = load(path)
    inputs = load(directory / "input" / "manifest.json")
    entries = viewports["frames"]
    if viewports["sequenceId"] != inputs["sequenceId"] or len(entries) != len(inputs["frames"]) or not entries:
        raise ValueError("Viewport trajectory does not belong to this sequence")
    windows = []
    for index, (entry, frame) in enumerate(zip(entries, inputs["frames"], strict=True)):
        window = entry["viewport"]
        if (entry["frameIndex"] != index or entry["timestampMs"] != frame["timestampMs"] or
            len(window) != 4 or not all(type(v) in (int, float) and math.isfinite(v) for v in window)
            or min(window[2:]) <= 0):
            raise ValueError(f"Invalid viewport trajectory at frame {index}")
        windows.append(window)
    return windows


def score_virtual_centers(result, windows, plan_key="cloud"):
    # Compare with the known synthetic camera trajectory after pulling device results.
    # Only the per-frame optical scale was shared with the on-device tracker.
    summary = result[plan_key]
    if summary["referenceCrop"] is None:
        return {"projectedFrames": 0}
    l, t, r, b = summary["referenceCrop"]
    x, y, w, h = windows[summary["referenceIndex"]]
    sx, sy = x + w * (l+r)/2, y + h * (t+b)/2
    errors = []
    for frame, (x, y, w, h) in zip(result["frames"], windows, strict=True):
        center = frame[plan_key]["virtualCenter"]
        if center is not None:
            expected = [(sx-x)/w, (sy-y)/h]
            errors.append(math.dist(center, expected))
            frame[plan_key]["expectedCenterHost"] = expected
            frame[plan_key]["centerErrorHost"] = errors[-1]
    phases = [frame[plan_key].get("phase") for frame in result["frames"]]
    return {"projectedFrames": len(errors), "maxCenterError": max(errors, default=None),
            "rmsCenterError": math.sqrt(sum(e*e for e in errors)/len(errors)) if errors else None,
            "alignedFrames": phases.count("ALIGNED"), "finalPhase": phases[-1] if phases else None}


def replay(fixtures, run, modes, serial, token, cloud_backend=None, initial_zoom=None, device_composition=False):
    base = f"/sdcard/Android/data/{PACKAGE}/files/tracking-replay-{token}"
    env = dict(os.environ, AICAMERA_SERIAL=serial, AICAMERA_TEST_TIMEOUT_SECONDS="300")
    failures = []
    adb("shell", f"mkdir -p {base} && chmod 755 {base}", serial=serial)
    try:
        for row in load(fixtures / "manifest.json")["sequences"]:
            seq = row["id"]
            if not re.fullmatch(r"[A-Za-z0-9_-]+", seq):
                raise ValueError(f"Invalid sequence ID {seq}")
            remote = f"{base}/{seq}"
            windows = cloud_windows(fixtures / seq) if initial_zoom is not None else None
            zooms = [initial_zoom * windows[0][2] / w[2] for w in windows] if windows else None
            with tempfile.TemporaryDirectory() as td:
                # Windows ADB can transfer a regular tar in one transaction.
                archive = Path(td) / "input.tar"
                count = pack_inputs(fixtures / seq / "input", archive, zooms)
                adb("shell", f"mkdir -p {remote} && chmod 755 {remote}", serial=serial)
                adb("push", str(archive), remote + "/input.tar", serial=serial)
                adb("shell", "tar", "-xf", remote + "/input.tar", "-C", remote, serial=serial)
            for mode in modes:
                print(f"Replay {seq} / {mode} ({count} frames)", flush=True)
                output = f"{remote}/{mode}.json"
                # Scoped storage may create shell-owned files even in the app's
                # own directory. Grant write access only to this empty result.
                adb("shell", f"touch {output} && chmod 666 {output}", serial=serial)
                log = run / "instrumentation" / f"{seq}-{mode}.txt"
                partial = log.with_suffix(".partial.json")
                try:
                    extra = ["-e", "cloudReplayBackend", cloud_backend] if cloud_backend else []
                    if device_composition:
                        extra = ["-e", "deviceComposition", "true"]
                    checked([ROOT / "scripts/run-device-tests.sh", TEST, str(log),
                             "-e", "replayManifest", remote + "/manifest.json",
                             "-e", "replayOutput", output, "-e", "replayMode", mode, *extra], env=env)
                    adb("pull", output, str(partial), serial=serial)
                    data = load(partial)
                    if (not isinstance(data, dict) or data.get("sequenceId") != seq
                            or data.get("mode") != mode or not isinstance(data.get("frames"), list) or len(data["frames"]) != count
                            or [f.get("frameIndex") for f in data["frames"] if isinstance(f, dict)] != list(range(count))):
                        raise ValueError(f"Incomplete or mismatched device result for {seq}/{mode}")
                    if cloud_backend or device_composition:
                        key = "cloud" if cloud_backend else "deviceComposition"
                        plan = data.get(key)
                        if not isinstance(plan, dict) or "failure" not in plan:
                            raise ValueError(f"Installed instrumentation does not support {key} replay")
                        if plan["failure"] is not None:
                            raise ValueError(f"{key} planning failed: {plan['failure']}")
                        if plan.get("planningRequests") != 1 or not plan.get("planId"):
                            raise ValueError(f"{key} replay finished without a returned plan")
                        plan["geometryScore"] = score_virtual_centers(data, windows, key)
                        save(partial, data)
                    local = run / "predictions" / mode / f"{seq}.json"
                    local.parent.mkdir(parents=True, exist_ok=True)
                    partial.replace(local)
                except (subprocess.SubprocessError, ValueError) as error:
                    # A teardown error may occur after predictions were written.
                    # Keep that evidence outside the inputs of the scorer.
                    try:
                        if not partial.exists():
                            adb("pull", output, str(partial), serial=serial)
                    except subprocess.SubprocessError:
                        pass
                    failure = {"sequenceId": seq, "mode": mode, "error": str(error),
                               "log": str(log.relative_to(run))}
                    save(log.with_suffix(".error.json"), failure)
                    failures.append(failure)
                    print(f"Instrumentation failed for {seq} / {mode}: {log}", file=sys.stderr)
                    if adb("shell", "echo replay-device-online", serial=serial, timeout=15) != "replay-device-online":
                        raise RuntimeError("USB disconnected during replay") from error
                    continue
            adb("shell", "rm", "-rf", remote, serial=serial)
    finally:
        try:
            adb("shell", "rm", "-rf", base, serial=serial, timeout=20)
        except (subprocess.SubprocessError, OSError) as e:
            print(f"Device cleanup pending ({base}): {e}", file=sys.stderr)
    return failures


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    parser.add_argument("--wait-device", type=int, default=0, metavar="SECONDS",
                        help="wait for USB debugging authorization or reconnection")
    sources = parser.add_mutually_exclusive_group()
    sources.add_argument("--fixtures", type=Path, help="reuse an already generated fixture directory")
    sources.add_argument("--profile", choices=("standard", "camera"),
                         help="generate 480×640 (default) or 960×1280 replay inputs")
    parser.add_argument("--run-dir", type=Path, help="new evidence directory")
    parser.add_argument("--build-dir", type=Path, help="use an existing instrumented build, skip compilation")
    parser.add_argument("--app-apk", type=Path, help="override the app APK (USB: ARM64 benchmark, emulator: debug)")
    parser.add_argument("--mode", choices=["step", "realtime", "both"], default="both")
    planning = parser.add_mutually_exclusive_group()
    planning.add_argument("--device-composition", action="store_true",
                          help="step mode: run the APK's B SDK on the first stable 1× frame and track its best crop")
    planning.add_argument("--cloud-backend", help="step mode: request one real plan on the first stable exact frame;"
                        " URL must be reachable from Android, e.g. http://127.0.0.1:8787 via adb reverse")
    parser.add_argument("--initial-zoom", "--cloud-initial-zoom", type=float,
                        help="send actual rendered zoom changes to either replay using --overview fixtures")
    parser.add_argument("--compare", type=Path, help="previous completed run directory or its archived summary JSON")
    args = parser.parse_args()
    if args.initial_zoom is not None and not .5 <= args.initial_zoom <= 5:
        parser.error("--initial-zoom must be in [.5, 5]")
    if args.cloud_backend and (args.mode != "step" or not
        re.fullmatch(r"https?://[A-Za-z0-9.:-]+(?:/[A-Za-z0-9_./-]*)?", args.cloud_backend)):
        parser.error("cloud replay requires --mode step and a backend http(s) URL")
    if args.device_composition and (args.mode != "step" or args.initial_zoom not in (None, 1)):
        parser.error("device composition requires --mode step and an initial 1× view")
    if (args.cloud_backend or args.device_composition) and args.initial_zoom is None:
        args.initial_zoom = 1.0
    token = datetime.now().strftime("%Y%m%d-%H%M%S-") + uuid4().hex[:8]
    run = (args.run_dir or ARTIFACTS / "runs" / token).resolve()
    run.mkdir(parents=True, exist_ok=False)
    print(f"Tracking run: {run}", flush=True)
    modes = ["step", "realtime"] if args.mode == "both" else [args.mode]
    meta = {"startedUtc": datetime.now(timezone.utc).isoformat(), "modes": modes, "status": "running"}
    if args.initial_zoom is not None:
        meta["initialZoom"] = args.initial_zoom
    if args.device_composition:
        meta["deviceComposition"] = True
    if args.cloud_backend:
        meta["cloudInitialZoom"] = args.initial_zoom
    try:
        fixtures = (args.fixtures or run / "fixtures").resolve()
        if not args.fixtures:
            checked([sys.executable, HERE / "fixtures.py", "--profile", args.profile or "standard",
                     "--output", fixtures, *(["--overview"] if args.initial_zoom is not None else [])])
        meta.update(fixtures=str(fixtures), fixtureManifestSha256=digest(fixtures / "manifest.json"))
        serial = select_device(args.serial, args.wait_device)
        with device_lock(serial):
            build = args.build_dir.resolve() if args.build_dir else build_apps(run)
            default_apk = "app-debug.apk" if serial.startswith("emulator-") else "app-benchmark.apk"
            app = (args.app_apk or build / default_apk).resolve()
            test = build / "app-debug-androidTest.apk"
            meta.update(buildDirectory=str(build), serial=serial, appApk=str(app),
                        device=adb("shell", "getprop", "ro.product.model", serial=serial),
                        fingerprint=adb("shell", "getprop", "ro.build.fingerprint", serial=serial),
                        appSha256=install_if_changed(app, PACKAGE, serial),
                        testSha256=install_if_changed(test, PACKAGE + ".test", serial))
            save(run / "run.json", meta)
            meta["wakeEventsUtc"] = []
            with replay_wakelock(serial, meta["wakeEventsUtc"]):
                failures = replay(fixtures, run, modes, serial, token, args.cloud_backend, args.initial_zoom, args.device_composition)
        meta["instrumentationFailures"] = failures
        save(run / "run.json", meta)
        options = ["--allow-incomplete"] if failures else []
        if args.compare and not failures:
            options.extend(["--compare", args.compare.resolve()])
        elif args.compare:
            meta["comparisonSkipped"] = "incomplete instrumentation run"
        checked([sys.executable, HERE / "evaluate.py", "--fixtures", fixtures, "--run", run, *options])
        meta["status"] = "incomplete" if failures else "completed"
    except BaseException as err:
        meta.update(status="interrupted" if isinstance(err, KeyboardInterrupt) else "failed", error=str(err))
        raise
    finally:
        meta["finishedUtc"] = datetime.now(timezone.utc).isoformat()
        save(run / "run.json", meta)
    print(f"Tracking evidence: {run}", flush=True)
    return 1 if failures else 0


if __name__ == "__main__":
    def terminate(_signum, _frame):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, terminate)
    sys.exit(main())
