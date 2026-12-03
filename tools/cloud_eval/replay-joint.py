"""Record the actual Android joint shortlist and cloud reply for the bundled public coffee sample."""
import argparse
import base64
from contextlib import contextmanager
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import subprocess
from threading import Thread
from time import perf_counter_ns
from urllib.error import HTTPError
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[2]


@contextmanager
def recorder(output):
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            if self.path not in ("/v1/composition", "/v1/composition/select"):
                self.send_error(404)
                return
            read_started = perf_counter_ns()
            data = self.rfile.read(int(self.headers["Content-Length"]))
            body_read_ms = (perf_counter_ns() - read_started) / 1e6
            body = json.loads(data)
            if body.get("subject_id") != "public-coffee":
                self.send_error(400)
                return
            select = self.path.endswith("/select")
            with (output / "ingress.jsonl").open("a") as log:
                log.write(json.dumps({"path": self.path, "request_body_bytes": len(data),
                                      "relay_body_read_ms": round(body_read_ms, 3)}) + "\n")
            if select:
                files = []
                for item in body["candidates"]:
                    data_jpeg = base64.b64decode(item["image_jpeg"], validate=True)
                    assert hashlib.sha256(data_jpeg).hexdigest() == item["image_sha256"]
                    filename = f"proof-{len(files) + 1}.jpg"
                    (output / filename).write_bytes(data_jpeg)
                    files.append({k: v for k, v in item.items() if k != "image_jpeg"} | {"file": filename})
                (output / "trials.json").write_text(json.dumps(files, ensure_ascii=False, indent=2))
            request = Request("http://127.0.0.1:8787" + self.path, data, {"Content-Type": "application/json"})
            try:
                response = urlopen(request, timeout=70)
            except HTTPError as error:
                response = error
            with response:
                reply = response.read()
                (output / ("selection.json" if select else "plan.json")).write_bytes(reply)
                self.send_response(response.status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(reply)))
                self.end_headers()
                self.wfile.write(reply)

    with HTTPServer(("127.0.0.1", 8788), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield
        finally:
            server.shutdown()
            thread.join()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    adb = [str(ROOT / "scripts/adb.sh"), "-s", args.serial]
    package = "com.example.ai_camera"
    run = subprocess.check_output
    temp = run([*adb, "shell", "mktemp", "/data/local/tmp/coffee-XXXXXXXX"]).decode().strip()
    try:
        run([*adb, "push", str(ROOT / "tools/cloud_eval/samples/still_life.jpg"), temp])
        run([*adb, "shell", "run-as", package, "mkdir", "-p", "files/cloud-eval"])
        run([*adb, "shell", f"run-as {package} sh -c 'cat > files/cloud-eval/still_life.jpg' < {temp}"])
        with recorder(output):
            run([*adb, "reverse", "--no-rebind", "tcp:8788", "tcp:8788"])
            try:
                subprocess.run([str(ROOT / "scripts/run-device-tests.sh"),
                                package + ".cloud.JointCloudReplayTest#testPublicStillLife",
                                str(output / "instrumentation.txt"), "-e", "publicJointReplay", "true"],
                               env={**os.environ, "AICAMERA_SERIAL": args.serial}, cwd=ROOT, check=True)
            finally:
                run([*adb, "reverse", "--remove", "tcp:8788"])
    finally:
        run([*adb, "shell", "rm", "-f", temp])


if __name__ == "__main__":
    main()
