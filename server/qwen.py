"""OpenAI-compatible multimodal JSON calls. Credentials are read on the server only."""
import base64
from contextlib import contextmanager
from contextvars import ContextVar
import io
import json
import os
import re
import time
from http.client import HTTPException
from urllib import error, request
from urllib.parse import urlparse

from PIL import Image

from .protocol import MODEL_NAME
from .validation import ModelError

_deadline = ContextVar("cloud_request_deadline", default=None)


@contextmanager
def request_deadline(deadline):
    token = _deadline.set(deadline)
    try:
        yield
    finally:
        _deadline.reset(token)


def remaining_time():
    deadline = _deadline.get()
    remaining = 75 if deadline is None else deadline - time.monotonic()
    if remaining <= 0:
        raise ModelError("request budget exhausted", "UPSTREAM_TIMEOUT")
    return min(75, remaining)


def jpeg_data_url(image):
    preview = image.copy()
    preview.thumbnail((896, 896), Image.Resampling.LANCZOS)
    out = io.BytesIO()
    preview.save(out, "JPEG", quality=90, subsampling=0)
    return "data:image/jpeg;base64," + base64.b64encode(out.getvalue()).decode("ascii")


class QwenClient:
    def __init__(self, key=None, base_url=None):
        self.key = key or os.environ.get("DASHSCOPE_API_KEY")
        if not self.key:
            raise ValueError("set DASHSCOPE_API_KEY in the server environment")
        base = (base_url or os.environ.get("DASHSCOPE_BASE_URL",
                              "https://dashscope.aliyuncs.com/compatible-mode/v1")).rstrip("/")
        if urlparse(base).scheme != "https":
            raise ValueError("DASHSCOPE_BASE_URL requires HTTPS")
        self.url = base + "/chat/completions"

    def complete(self, prompt, images):
        """Return a validated JSON object, or fail the stage without a hidden retry."""
        remaining_time()
        content = [{"type": "text", "text": prompt}]
        for label, image in images:
            content.extend([{"type": "text", "text": label},
                            {"type": "image_url", "image_url": {"url": jpeg_data_url(image)}}])
        body = {"model": MODEL_NAME, "messages": [{"role": "user", "content": content}],
                "enable_thinking": False, "response_format": {"type": "json_object"},
                "stream": False, "temperature": 0.1, "max_tokens": 1600}
        req = request.Request(self.url, data=json.dumps(body).encode(), headers={
            "Authorization": "Bearer " + self.key, "Content-Type": "application/json"})
        try:
            with request.urlopen(req, timeout=remaining_time()) as reply:
                result = json.load(reply)
        except error.HTTPError as exc:
            # Record the provider's code for diagnostics, without echoing its body or headers.
            try:
                code = json.loads(exc.read(16384)).get("error", {}).get("code")
            except (ValueError, AttributeError, OSError, HTTPException, RecursionError):
                code = None
            finally:
                exc.close()
            code = code if isinstance(code, str) and re.fullmatch(r"[\w.-]{1,80}", code) else "unknown"
            reason = ("UPSTREAM_RATE_LIMITED" if exc.code == 429 else "UPSTREAM_TIMEOUT"
                      if exc.code in (408, 504) else "UPSTREAM_UNAVAILABLE")
            user_reason = "模型服务拒绝访问，请检查服务端密钥和模型权限" if exc.code in (401, 403) else None
            raise ModelError(f"provider HTTP {exc.code} ({code})", reason, user_reason=user_reason) from exc
        except error.URLError as exc:
            reason = "UPSTREAM_TIMEOUT" if isinstance(exc.reason, TimeoutError) else "UPSTREAM_UNAVAILABLE"
            raise ModelError(f"provider connection error ({type(exc.reason).__name__})", reason) from exc
        except TimeoutError as exc:
            raise ModelError("provider timed out", "UPSTREAM_TIMEOUT") from exc
        except (OSError, HTTPException) as exc:
            raise ModelError(f"provider transport error ({type(exc).__name__})", "UPSTREAM_UNAVAILABLE") from exc
        except (ValueError, RecursionError) as exc:
            raise ModelError("invalid provider response envelope") from exc
        remaining_time()
        try:
            item = result["choices"][0]
            if item["finish_reason"] != "stop":
                raise ModelError("provider response incomplete")
            parsed = json.loads(item["message"]["content"])
            if not isinstance(parsed, dict):
                raise ModelError("provider returned a non-object")
            return parsed
        except (KeyError, TypeError, IndexError, ValueError, RecursionError) as exc:
            raise ModelError("invalid provider JSON response") from exc
