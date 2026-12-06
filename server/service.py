"""Bound cloud plans, latest-request ownership, request budgets and diagnostic timing."""
from collections import OrderedDict
from dataclasses import dataclass
import hashlib
import json
import logging
import math
import threading
import time
import uuid

from . import composition, filters, joint
from .qwen import MODEL_NAME, remaining_time, request_deadline
from .validation import Invalid, ModelError, StalePlan, binding, identifier, object_value

logger = logging.getLogger(__name__)
PLAN_TTL = 1800
STATE_LIMIT = 1024
IDENTITY_FIELDS = ("session_id", "request_id", "revision")
CACHE_VERSION = "cloud-delivery-1"
FAILURE_REASONS = {"UPSTREAM_TIMEOUT", "UPSTREAM_RATE_LIMITED", "UPSTREAM_UNAVAILABLE", "INVALID_MODEL_OUTPUT"}


@dataclass(frozen=True)
class RequestIdentity:
    session_id: str
    request_id: str
    revision: int
    account_id: int | None = None

    @classmethod
    def read(cls, body, *, account_id=None):
        if account_id is None and not any(name in body for name in IDENTITY_FIELDS):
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


@dataclass
class RequestRecord:
    fingerprint: str
    expires: float
    response: dict | None = None


@dataclass(frozen=True)
class PlanRecord:
    ids: dict
    owner: tuple | None
    context: filters.FilterContext | None
    expires: float
    draft: dict | None = None
    capabilities: dict | None = None


def executable(result):
    return result.get("crop_rect") is not None and result["reason_code"] not in FAILURE_REASONS


def fingerprint(route, body, *, geometry_enabled=False):
    try:
        payload = json.dumps(body, sort_keys=True, ensure_ascii=True, allow_nan=False).encode("ascii")
    except (ValueError, TypeError, RecursionError) as exc:
        raise Invalid("invalid request JSON values") from exc
    if route == "/v1/composition":
        variant = "horizontal-structure-v1" if geometry_enabled else "baseline"
        inputs = (variant, composition.PLANNING_PROMPT, composition.COMPARE_PROMPT)
    else:
        inputs = (filters.FILTER_PROMPT,)
    version = "\0".join((CACHE_VERSION, MODEL_NAME, route, *inputs))
    digest = hashlib.sha256(version.encode("utf-8"))
    digest.update(b"\0")
    digest.update(payload)
    return digest.hexdigest()


class Service:
    def __init__(self, client, composition_timeout=36, filters_timeout=24, *, geometry_enabled=False):
        if not all(math.isfinite(value) and value > 0 for value in (composition_timeout, filters_timeout)):
            raise ValueError("cloud stage budgets must be positive finite seconds")
        self.client = client
        self._geometry_enabled = geometry_enabled
        self.budgets = {"/v1/composition": composition_timeout, "/v1/filters": filters_timeout,
                        "/v1/composition/select": filters_timeout}
        self._state = threading.Condition()
        self._plans = OrderedDict()
        self._sessions = OrderedDict()
        self._requests = OrderedDict()

    def _current(self, route, identity):
        session = self._sessions.get(identity.session_key)
        if (session is None or session[1] <= time.monotonic() or session[0].revision != identity.revision or
                (route == "/v1/composition" and session[0].request_id != identity.request_id)):
            raise StalePlan("a newer request superseded this request", "REQUEST_SUPERSEDED")

    def _begin(self, route, identity, checksum, deadline):
        with self._state:
            now = time.monotonic()
            previous = self._requests.get(identity.key)
            if (previous is not None and (previous.response is None or previous.expires > now)
                    and previous.fingerprint != checksum):
                raise Invalid("request_id already refers to a different payload")
            while self._sessions and next(iter(self._sessions.values()))[1] <= now:
                self._sessions.popitem(last=False)
            session = self._sessions.get(identity.session_key)
            if session is None and previous is not None and previous.response is not None and previous.expires > now:
                raise StalePlan("request session expired")
            # A filter request can use an accepted revision but cannot advance it.
            if route == "/v1/composition" and (session is None or session[0].revision < identity.revision):
                self._sessions[identity.session_key] = (identity, now + PLAN_TTL)
                self._sessions.move_to_end(identity.session_key)
                if len(self._sessions) > STATE_LIMIT:
                    self._sessions.popitem(last=False)
                self._state.notify_all()
            while True:
                self._current(route, identity)
                record = self._requests.get(identity.key)
                if record is None or (record.response is not None and record.expires <= time.monotonic()):
                    record = RequestRecord(checksum, deadline + PLAN_TTL)
                    self._requests[identity.key] = record
                    self._requests.move_to_end(identity.key)
                    return record, None
                if record.fingerprint != checksum:
                    raise Invalid("request_id already refers to a different payload")
                if record.response is not None:
                    return None, record.response
                until = deadline - time.monotonic()
                if until <= 0:
                    raise ModelError("duplicate request exceeded its wait budget", "UPSTREAM_TIMEOUT")
                self._state.wait(until)

    def _require_plan(self, plan_id, ids, identity):
        with self._state:
            plan = self._plans.get(plan_id)
            if (plan is None or plan.ids != ids or plan.expires <= time.monotonic() or
                    plan.owner != (identity.owner if identity else None)):
                raise StalePlan("plan expired or binding mismatch")
            if identity:
                self._current("/v1/filters", identity)
            return plan

    def _commit(self, route, ids, identity, record, result, capabilities):
        with self._state:
            if identity:
                self._current(route, identity)
            if route == "/v1/composition/select":
                self._require_plan(result["draft_id"], ids, identity)
            if route in ("/v1/composition", "/v1/composition/select"):
                key = uuid.uuid4().hex
                result["plan_id"] = key
                pending = result.get("decision") == "compare"
                if pending or executable(result):
                    context = None if pending else filters.FilterContext(result["target_zoom"], result.get("subject_context") or {},
                                                    capabilities, result.get("filter_proposals", []))
                    self._plans[key] = PlanRecord(ids, identity.owner if identity else None, context,
                                                  time.monotonic() + PLAN_TTL, result if pending else None, capabilities)
                    if len(self._plans) > STATE_LIMIT:
                        self._plans.popitem(last=False)
                    if identity and route == "/v1/composition":
                        self._sessions[identity.session_key] = (identity, self._plans[key].expires)
                        self._sessions.move_to_end(identity.session_key)
            else:
                self._require_plan(result["plan_id"], ids, identity)
            if record is not None:
                record.response = result
                if len(self._requests) > STATE_LIMIT:
                    oldest = next((key for key, entry in self._requests.items() if entry.response is not None), None)
                    if oldest is not None:
                        self._requests.pop(oldest)
                self._state.notify_all()

    def run(self, route, body, *, account_id=None):
        start = time.monotonic()
        stages = []
        failure = None
        reason_code = None
        metrics = {"stages": stages, "calls": 0}
        trace = {}
        identity = None
        record = None
        deadline = start + self.budgets.get(route, 0)

        def elapsed():
            return round((time.monotonic() - start) * 1000)

        def call(name, prompt, images):
            if identity:
                with self._state:
                    self._current(route, identity)
            remaining_time()
            then = time.monotonic()
            try:
                reply = self.client.complete(prompt, images)
                remaining_time()
                return reply
            finally:
                stages.append({"stage": name, "elapsed_ms": round((time.monotonic() - then) * 1000)})
                metrics["calls"] = len(stages)

        try:
            if route not in self.budgets:
                raise Invalid("unknown route")
            body = object_value(body, "body")
            ids = binding(body)
            identity = RequestIdentity.read(body, account_id=account_id)
            keys = {**ids, **(identity.json() if identity else {})}
            trace.update(keys)
            ref = composition.Reference.read(body) if route == "/v1/composition" else None
            geometry_enabled = ref is not None and self._geometry_enabled
            if ref is not None:
                trace["scene_geometry_enabled"] = geometry_enabled
            capabilities = ref.capabilities if ref else None
            # A cached filter result is only usable while its original plan is live.
            if ref and body.get("selection_strategy") == "joint" and not identity:
                raise Invalid("joint selection requires bound requests")
            if not ref:
                plan_id = identifier(body.get("plan_id"), "plan_id")
                trace["plan_id"] = plan_id
                plan = self._require_plan(plan_id, ids, identity)
                capabilities = plan.capabilities
                if route == "/v1/filters":
                    frame_id = identifier(body.get("frame_id"), "frame_id")
                    if not plan.context:
                        raise StalePlan("joint plan is awaiting selection")
                elif not identity or not plan.draft:
                    raise StalePlan("joint proposal required")
            try:
                if identity:
                    checksum = fingerprint(route, body, geometry_enabled=geometry_enabled)
                    record, cached = self._begin(route, identity, checksum, deadline)
                    if cached is not None:
                        trace["plan_id"] = cached.get("plan_id")
                        if route == "/v1/filters" or executable(cached) or cached.get("decision") == "compare":
                            self._require_plan(cached["plan_id"], ids, identity)
                        reason_code = cached.get("reason_code")
                        return {**cached, "metrics": {**metrics, "elapsed_ms": elapsed(), "cache_hit": True}}
                with request_deadline(deadline):
                    if ref:
                        result = composition.plan(body, call, ref=ref, geometry_enabled=geometry_enabled)
                    elif route == "/v1/composition/select":
                        result = joint.select(body, plan.draft, call)
                        result["draft_id"] = plan_id
                    else:
                        result = {"plan_id": plan_id, **filters.recommend(body, call, plan.context if identity else None)}
            except ModelError as exc:
                if not identity or route == "/v1/composition/select":
                    raise
                failure = str(exc)
                result = (degraded_composition(ref, exc.reason_code) if ref else
                          {"plan_id": plan_id, "frame_id": frame_id, "selected": [],
                           "renderer_version": body.get("renderer_version"), "reason_code": exc.reason_code})
                if exc.user_reason:
                    result["reason"] = exc.user_reason
            result.update(keys)
            reason_code = result["reason_code"]
            metrics.update(elapsed_ms=elapsed())
            result["metrics"] = metrics
            self._commit(route, ids, identity, record, result, capabilities)
            trace["plan_id"] = result["plan_id"]
            return result
        except (Invalid, ModelError, StalePlan) as exc:
            failure = str(exc)
            reason_code = getattr(exc, "reason_code", "INVALID_INPUT")
            exc.metrics = metrics
            raise
        except Exception:
            failure = "internal server error"
            raise
        finally:
            if record is not None and record.response is None:
                with self._state:
                    if self._requests.get(identity.key) is record:
                        del self._requests[identity.key]
                    self._state.notify_all()
            if "elapsed_ms" not in metrics:
                metrics.update(elapsed_ms=elapsed())
            logger.info("%s", json.dumps({"route": route, **trace, **metrics, "reason_code": reason_code,
                                         "failure": failure}, ensure_ascii=False))


def degraded_composition(ref, reason_code):
    messages = {
        "UPSTREAM_TIMEOUT": "云端构图超时，已保留当前取景",
        "UPSTREAM_RATE_LIMITED": "云端暂时繁忙，已保留当前取景",
        "UPSTREAM_UNAVAILABLE": "云端构图暂不可用，已保留当前取景",
        "INVALID_MODEL_OUTPUT": "云端未返回有效构图，已保留当前取景",
    }
    return composition.fallback(ref, reason_code, messages[reason_code])
