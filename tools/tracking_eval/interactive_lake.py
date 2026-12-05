#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.10"
# dependencies = ["grpcio-tools>=1.65,<2"]
# ///
"""Present the lake through the AVD rear camera. AICamera supplies pan and adopted zoom."""

import argparse
import math
import os
from pathlib import Path
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlsplit

import grpc


# Stock Medium Phone wall poster, in emulator world coordinates (metres).
WALL = (-0.807, 0.320, 5.316)
YAW = -150.0
# Offset from the virtual wall to the optical centre, calibrated with the original lake photo.
OPTICAL_CENTRE = (-0.062, 0.030)
POSTER_WIDTH_METRES = 2.0
CAMERA_PORT = 8798


def read_discovery(directory, port):
    for path in directory.glob("pid_*.ini"):
        fields = dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)
        if fields.get("port.serial") == str(port) and "grpc.token" in fields:
            return fields
    raise SystemExit(f"未找到 emulator-{port} 的控制端口，请用湖景仿真启动命令打开窗口。")


def follow(device, position):
    class PoseHandler(BaseHTTPRequestHandler):
        def do_POST(self):
            url = urlsplit(self.path)
            if url.path != "/pose":
                self.send_error(404)
                return
            try:
                params = parse_qs(url.query, strict_parsing=True)
                x, y, width = (float(params[key][0]) for key in ("x", "y", "width"))
                if not (0 <= x <= 1 and 0 <= y <= 1 and 0 < width <= 1):
                    raise ValueError("invalid pose")
            except (KeyError, IndexError, ValueError):
                self.send_error(400)
                return
            try:
                position((OPTICAL_CENTRE[0] + (x - .5) * POSTER_WIDTH_METRES,
                          OPTICAL_CENTRE[1] + (.5 - y) * POSTER_WIDTH_METRES * .75,
                          width * POSTER_WIDTH_METRES))
            except grpc.RpcError:
                self.send_error(503)
                return
            self.send_response(204)
            self.end_headers()

        def log_message(self, fmt, *args):
            pass  # Drag events can arrive at display frequency.

    port = f"tcp:{CAMERA_PORT}"
    with HTTPServer(("127.0.0.1", CAMERA_PORT), PoseHandler) as server:
        mappings = subprocess.check_output([*device, "reverse", "--list"], text=True).splitlines()
        mapped = any(line.split()[1:] == [port, port] for line in mappings)
        if not mapped:
            subprocess.run([*device, "reverse", "--no-rebind", port, port], check=True)
        disconnect = subprocess.Popen([*device, "wait-for-disconnect"])

        def watch_device():
            disconnect.wait()
            server.shutdown()

        threading.Thread(target=watch_device, daemon=True).start()
        try:
            subprocess.run([*device, "shell", "setprop", "log.tag.AICameraLake", "DEBUG"], check=True)
            subprocess.run([*device, "shell", "am", "start", "-f", "0x10000000", "--activity-clear-task",
                            "-n", "com.example.ai_camera/.MainActivity"], check=True)
            server.serve_forever()
        finally:
            disconnect.terminate()
            disconnect.wait()
            subprocess.run([*device, "shell", "setprop", "log.tag.AICameraLake", "INFO"], check=False)
            if not mapped:
                subprocess.run([*device, "reverse", "--remove", port], check=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=5578)
    parser.add_argument("--adb-server-port", type=int, default=5063)
    parser.add_argument("--adb", default=str(Path.home() / ".local/share/aicamera/platform-tools/adb"))
    parser.add_argument("--discovery", required=True, type=Path)
    args = parser.parse_args()
    fields = read_discovery(args.discovery, args.port)
    sdk_emulator = fields["launcher.dir"]
    if os.name != "nt":
        sdk_emulator = subprocess.check_output(["wslpath", "-u", sdk_emulator], text=True).strip()
    sys.path.insert(0, str(Path(sdk_emulator) / "lib"))
    messages, services = grpc.protos_and_services("emulator_controller.proto")
    metadata = [("authorization", "Bearer " + fields["grpc.token"])]
    with grpc.insecure_channel("127.0.0.1:" + fields["grpc.port"]) as channel:
        client = services.EmulatorControllerStub(channel)
        model = messages.PhysicalModelValue

        def set_pose(target, values):
            request = model(target=target, value={"data": values}, interpolation=model.STEP)
            client.setPhysicalModel(request, metadata=metadata, timeout=3)

        angle = math.radians(YAW)

        def position(view):
            x, y, distance = view
            set_pose(model.POSITION, [WALL[0] + math.cos(angle) * x + math.sin(angle) * distance,
                                      WALL[1] + y,
                                      WALL[2] - math.sin(angle) * x + math.cos(angle) * distance])

        set_pose(model.ROTATION, [0, YAW, 0])
        device = [args.adb, "-P", str(args.adb_server_port), "-s", f"emulator-{args.port}"]
        follow(device, position)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
