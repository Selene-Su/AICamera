"""Run python3 -m server on the development computer; USB phones can use adb reverse."""
import argparse
import json
import logging
import os
from threading import BoundedSemaphore
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from .protocol import MAX_BODY, MODEL_NAME
from .qwen import QwenClient
from .service import Service
from .validation import Invalid, ModelError, StalePlan


class Handler(BaseHTTPRequestHandler):
    timeout = 10

    def reply(self, status, value):
        data = json.dumps(value, ensure_ascii=False, allow_nan=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"status": "ok", "model": MODEL_NAME})
        else:
            self.reply(404, {"error": "unknown route"})

    def do_POST(self):
        if self.path not in ("/v1/composition", "/v1/composition/select", "/v1/filters"):
            self.reply(404, {"error": "unknown route"})
            return
        try:
            if self.headers.get_content_type() != "application/json":
                self.reply(415, {"error": "expected application/json"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                length = 0
            if not 0 < length <= MAX_BODY:
                self.reply(413, {"error": "invalid request size"})
                return
            try:
                body = json.loads(self.rfile.read(length))
            except (ValueError, UnicodeError, RecursionError):
                raise Invalid("invalid JSON")
            result = self.server.service.run(self.path, body)
            status = 200
        except TimeoutError:
            status, result = 408, {"error": "request body timed out", "reason_code": "UPLOAD_TIMEOUT"}
        except (Invalid, ModelError, StalePlan) as exc:
            status = 400 if isinstance(exc, Invalid) else 409 if isinstance(exc, StalePlan) else 502
            result = {"error": str(exc), "reason_code": getattr(exc, "reason_code", "INVALID_INPUT"),
                      "metrics": getattr(exc, "metrics", {"calls": 0})}
        except Exception:
            logging.exception("unhandled request failure")
            status, result = 500, {"error": "internal server error"}
        self.reply(status, result)

    def log_message(self, format, *args):
        # Service logs time, calls and failure. Do not place user-supplied URL paths in logs.
        pass


class CameraHTTPServer(ThreadingHTTPServer):
    """The in-process plan store is served by one instance with bounded request concurrency."""

    def __init__(self, address, handler, concurrency):
        self.slots = BoundedSemaphore(concurrency)
        super().__init__(address, handler)

    def process_request(self, connection, address):
        if not self.slots.acquire(blocking=False):
            body = b'{"error":"backend busy","reason_code":"BACKEND_BUSY","metrics":{"calls":0}}'
            headers = (f"HTTP/1.0 503 Service Unavailable\r\nContent-Type: application/json\r\n"
                       f"Content-Length: {len(body)}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
            try:
                connection.settimeout(1)
                connection.sendall(headers.encode("ascii") + body)
            except OSError:
                pass
            finally:
                self.shutdown_request(connection)
            return
        try:
            super().process_request(connection, address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, connection, address):
        try:
            super().process_request_thread(connection, address)
        finally:
            self.slots.release()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--composition-timeout", type=float, default=os.environ.get("AICAMERA_COMPOSITION_TIMEOUT", "36"))
    parser.add_argument("--filters-timeout", type=float, default=os.environ.get("AICAMERA_FILTERS_TIMEOUT", "24"))
    parser.add_argument("--concurrency", type=int, default=os.environ.get("AICAMERA_HTTP_CONCURRENCY", "8"))
    parser.add_argument("--scene-geometry", action=argparse.BooleanOptionalAction, default=False,
                        help="Offer one experimental horizontal-structure crop (default: disabled)")
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
    try:
        client = QwenClient()
        service = Service(client, args.composition_timeout, args.filters_timeout,
                          geometry_enabled=args.scene_geometry)
        if not 1 <= args.concurrency <= 64:
            raise ValueError("--concurrency must be between 1 and 64")
    except ValueError as exc:
        parser.error(str(exc))
    with CameraHTTPServer((args.host, args.port), Handler, args.concurrency) as httpd:
        httpd.service = service
        logging.info("AICamera listening on %s:%d (scene geometry: %s)", args.host, args.port,
                     "enabled" if args.scene_geometry else "disabled")
        httpd.serve_forever()


if __name__ == "__main__":
    main()
