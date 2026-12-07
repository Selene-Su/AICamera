"""Input validation shared by the HTTP boundary and the model-output boundary."""
import base64
import binascii
from dataclasses import dataclass
import hashlib
import io
import math
import re


class Invalid(ValueError):
    pass


class ModelError(RuntimeError):
    def __init__(self, message, reason_code="INVALID_MODEL_OUTPUT", *, user_reason=None):
        super().__init__(message)
        self.reason_code = reason_code
        self.user_reason = user_reason


class StalePlan(Exception):
    def __init__(self, message, reason_code="PLAN_STALE"):
        super().__init__(message)
        self.reason_code = reason_code


def object_value(value, name):
    if not isinstance(value, dict):
        raise Invalid(f"{name} must be an object")
    return value


def string(value, name, limit=320):
    if not isinstance(value, str) or not 1 <= len(value.strip()) <= limit:
        raise Invalid(f"invalid {name}")
    return value.strip()


def identifier(value, name):
    if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9_.:/-]{1,128}", value):
        raise Invalid(f"invalid {name}")
    return value


@dataclass(frozen=True)
class RequestIdentity:
    session_id: str
    request_id: str
    revision: int
    account_id: int | None = None

    @classmethod
    def read(cls, body, *, account_id=None):
        if account_id is None and not any(name in body for name in ("session_id", "request_id", "revision")):
            return None
        revision = body.get("revision")
        if type(revision) is not int or not 0 <= revision <= (2**53 - 1):
            raise Invalid("invalid revision")
        return cls(identifier(body.get("session_id"), "session_id"),
                   identifier(body.get("request_id"), "request_id"), revision, account_id)

    @property
    def session_key(self):
        return self.account_id, self.session_id

    @property
    def owner(self):
        return self.account_id, self.session_id, self.revision

    @property
    def key(self):
        return self.account_id, self.session_id, self.request_id

    def json(self):
        return {"session_id": self.session_id, "request_id": self.request_id, "revision": self.revision}


def number(value, name):
    if type(value) not in (int, float):
        raise Invalid(f"{name} must be finite")
    try:
        result = float(value)
    except OverflowError as exc:
        raise Invalid(f"{name} must be finite") from exc
    if not math.isfinite(result):
        raise Invalid(f"{name} must be finite")
    return result


def array(value, name, low, high):
    if not isinstance(value, list) or not low <= len(value) <= high:
        raise Invalid(f"{name} needs {low} to {high} items")
    return value


def coords(value, name, count):
    numbers = [number(v, name) for v in array(value, name, count, count)]
    if any(v < 0 or v > 1 for v in numbers):
        raise Invalid(f"{name} must be inside the normalized frame")
    return numbers


def rectangle(value, name):
    l, t, r, b = coords(value, name, 4)
    if l >= r or t >= b:
        raise Invalid(f"{name} must have positive area")
    return [l, t, r, b]


def rectangles(value, name):
    return [rectangle(v, name) for v in array(value, name, 0, 8)]


def choice(value, name, values):
    if value not in values:
        raise Invalid(f"invalid {name}")
    return value


def binding(body):
    return {name: identifier(body.get(name), name)
            for name in ("subject_id", "reference_frame_id", "geometry_version")}


def sha256_value(value, name):
    if not isinstance(value, str) or not re.fullmatch(r"[a-f0-9]{64}", value):
        raise Invalid(f"invalid {name}")
    return value


def decode_frame(encoded, expected_sha256=None):
    from PIL import Image, UnidentifiedImageError

    if not isinstance(encoded, str) or not 0 < len(encoded) <= 8 * 1024 * 1024:
        raise Invalid("invalid image_jpeg size")
    try:
        contents = base64.b64decode(encoded, validate=True)
    except (ValueError, binascii.Error) as exc:
        raise Invalid("invalid JPEG base64") from exc
    if expected_sha256 is not None and hashlib.sha256(contents).hexdigest() != expected_sha256:
        raise Invalid("trial JPEG fingerprint differs from its pixels")
    try:
        with Image.open(io.BytesIO(contents)) as source:
            if source.format != "JPEG" or source.width * source.height > 16_000_000:
                raise Invalid("expected a JPEG of at most 16 megapixels")
            if source.getexif().get(274, 1) != 1:
                raise Invalid("JPEG pixels must already be upright")
            return source.convert("RGB")
    except (UnidentifiedImageError, OSError, SyntaxError, Image.DecompressionBombError) as error:
        raise Invalid("invalid JPEG image") from error
