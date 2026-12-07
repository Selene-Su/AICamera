"""Team-only HTTP gateway. The personal camera service has no Django dependency."""
import json
import logging
import os
import threading
import time

from django.core.exceptions import RequestDataTooBig
from django.db import DatabaseError
from django.http import JsonResponse, UnreadablePostError
from django.utils import timezone
from django.views.decorators.cache import never_cache
from django.views.decorators.csrf import csrf_exempt
from django.views.decorators.http import require_POST

from server.protocol import FAILURE_REASONS, MAX_BODY
from server.validation import Invalid, ModelError, RequestIdentity, StalePlan, object_value

from .auth import api_error, mobile_account
from .models import CloudRequest


logger = logging.getLogger(__name__)
concurrency = int(os.environ.get("AICAMERA_HTTP_CONCURRENCY", 8))
if not 1 <= concurrency <= 64:
    raise ValueError("AICAMERA_HTTP_CONCURRENCY must be between 1 and 64")
slots = threading.BoundedSemaphore(concurrency)
_service_lock = threading.Lock()
_service = None


def get_service():
    global _service
    with _service_lock:
        if _service is None:
            from server.qwen import QwenClient
            from server.service import Service

            _service = Service(
                QwenClient(),
                composition_timeout=float(os.environ.get("AICAMERA_COMPOSITION_TIMEOUT", 36)),
                filters_timeout=float(os.environ.get("AICAMERA_FILTERS_TIMEOUT", 24)),
            )
        return _service


def failure(status, reason, message, calls=0):
    return status, {"error": message, "reason_code": reason, "metrics": {"calls": calls}}


def dispatch(request, attempt):
    if request.content_type != "application/json":
        return failure(415, "UNSUPPORTED_MEDIA_TYPE", "需要 application/json")
    try:
        length = int(request.META.get("CONTENT_LENGTH") or 0)
        if not 0 < length <= MAX_BODY:
            return failure(413, "INVALID_REQUEST_SIZE", "JSON 请求需要介于 1 字节和 24 MiB 之间")
        data = request.read(MAX_BODY + 1)
        if len(data) > MAX_BODY:
            return failure(413, "INVALID_REQUEST_SIZE", "JSON 请求超过 24 MiB")
        body = object_value(json.loads(data), "body")
        identity = RequestIdentity.read(body, account_id=attempt.account_id)
    except (TimeoutError, UnreadablePostError):
        return failure(408, "UPLOAD_TIMEOUT", "未能读取完整请求")
    except RequestDataTooBig:
        return failure(413, "INVALID_REQUEST_SIZE", "JSON 请求超过 24 MiB")
    except (ValueError, RecursionError):
        return failure(400, "INVALID_INPUT", "需要有效的 JSON 及完整 session_id、request_id、revision")

    attempt.session_id = identity.session_id
    attempt.request_id = identity.request_id
    attempt.revision = identity.revision
    try:
        service = get_service()
    except (ImportError, ValueError) as exc:
        if isinstance(exc, ImportError):
            logger.error("Cloud runtime dependency unavailable: %s", exc.name)
        return failure(503, "CLOUD_UNAVAILABLE", "团队模型服务尚未就绪")

    attempt.entered_at = timezone.now()
    attempt.save(update_fields=["session_id", "request_id", "revision", "entered_at"])
    try:
        return 200, service.run(attempt.route, body, account_id=attempt.account_id)
    except (Invalid, ModelError, StalePlan) as exc:
        status = 400 if isinstance(exc, Invalid) else 409 if isinstance(exc, StalePlan) else 502
        return status, {"error": str(exc), "reason_code": getattr(exc, "reason_code", "INVALID_INPUT"),
                        "metrics": exc.metrics}


@csrf_exempt
@require_POST
@never_cache
def cloud_request(request):
    start = time.monotonic()
    try:
        account = mobile_account(request)
        if account is None:
            return api_error("AUTH_REQUIRED", "请登录相机账号", 401)
        # SCRIPT_NAME is the deployment mount; the inference protocol uses only PATH_INFO.
        attempt = CloudRequest.objects.create(account=account, route=request.path_info)
    except DatabaseError:
        logger.error("Cloud request registration unavailable")
        return api_error("CLOUD_UNAVAILABLE", "暂时无法登记云请求", 503)

    if not account.cloud_enabled:
        status, result = failure(403, "CLOUD_DISABLED", "团队云已停用")
    elif not slots.acquire(blocking=False):
        status, result = failure(503, "BACKEND_BUSY", "团队云繁忙，请稍后再试")
    else:
        try:
            status, result = dispatch(request, attempt)
        except DatabaseError:
            logger.error("Cloud request admission unavailable attempt=%s", attempt.attempt_id)
            status, result = failure(503, "CLOUD_UNAVAILABLE", "暂时无法登记云请求")
        except Exception:
            # Unclassified failure after admission: actual model calls may be unknown.
            logger.error("Unexpected cloud failure attempt=%s", attempt.attempt_id)
            status, result = failure(500, "INTERNAL_ERROR", "团队云处理失败", calls=None)
        finally:
            slots.release()

    reason = result.get("reason_code", "")
    metrics = result.get("metrics", {})
    if status == 200:
        outcome = "degraded" if reason in FAILURE_REASONS else "success"
    else:
        outcome = "denied" if status == 403 else "failed"
    # A completed model operation must never be replayed due to a settlement failure.
    try:
        CloudRequest.objects.filter(pk=attempt.pk).update(
            http_status=status, outcome=outcome, reason_code=reason,
            elapsed_ms=round((time.monotonic() - start) * 1000),
            model_calls=metrics.get("calls"), cache_hit=metrics.get("cache_hit", False),
            session_id=attempt.session_id, request_id=attempt.request_id, revision=attempt.revision,
        )
    except DatabaseError:
        logger.error("Cloud request settlement pending attempt=%s", attempt.attempt_id)
    return JsonResponse(result, status=status)
