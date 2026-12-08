import hashlib
import json
import secrets
from datetime import timedelta
from threading import Lock

from django.contrib.auth.hashers import check_password, make_password
from django.core.cache import cache
from django.db import transaction
from django.http import HttpResponse, JsonResponse
from django.utils import timezone
from django.views.decorators.csrf import csrf_exempt
from django.views.decorators.http import require_GET, require_POST

from .models import Account, MobileSession


def private(response):
    response["Cache-Control"] = "private, no-store"
    return response


def api_error(code, message, status):
    response = JsonResponse({"error": message, "reason_code": code, "metrics": {"calls": 0}}, status=status)
    if status == 401:
        response["WWW-Authenticate"] = "Bearer"
    return private(response)


def unauthorized():
    return api_error("AUTH_REQUIRED", "请重新登录", 401)


def invalid_credentials():
    return api_error("INVALID_CREDENTIALS", "请核对相机账号和密码", 401)


def digest(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def current_session(request):
    parts = request.headers.get("Authorization", "").split()
    if len(parts) != 2 or parts[0].lower() != "bearer" or len(parts[1]) != 43:
        return None
    return MobileSession.objects.select_related("account").filter(
        token_digest=digest(parts[1]), revoked_at__isnull=True, expires_at__gt=timezone.now(),
        account__is_active=True, account__is_staff=False, account__is_superuser=False,
    ).first()


def mobile_account(request):
    session = current_session(request)
    return session.account if session else None


def user_info(account):
    return {"id": account.pk, "username": account.username, "cloud_enabled": account.cloud_enabled}


# One Waitress process. Reserve a slot before hashing a password so simultaneous failures count.
_attempt_lock = Lock()


def reserve_attempt(remote, username):
    keys = ("login:ip:" + digest(remote), "login:account:" + digest(remote + "\0" + username))
    with _attempt_lock:
        counts = [cache.get(key, 0) for key in keys]
        if counts[0] >= 60 or counts[1] >= 8:
            return None
        for key in keys:
            if not cache.add(key, 1, 300):
                cache.incr(key)
    return keys


def release_success(keys):
    remote, login_name = keys
    with _attempt_lock:
        cache.delete(login_name)
        if cache.get(remote, 0) > 0:
            cache.decr(remote)


def issue_mobile_session(username, password):
    candidate = Account.objects.filter(username=username).first()
    if candidate is None:
        make_password(password)  # Match Django's single hash for an unknown username.
        return None
    verified_hash = candidate.password
    # Django can upgrade a legacy hash; leave that change in memory until the check below.
    if not check_password(password, verified_hash, setter=candidate.set_password):
        return None
    with transaction.atomic():
        # Serialize issuance with resets. Normally the slow password check is already done.
        account = Account.objects.select_for_update().filter(
            pk=candidate.pk, is_active=True, is_staff=False, is_superuser=False).first()
        if account is None:
            return None
        if account.password != verified_hash:
            # A reset or concurrent hash upgrade finished during verification.
            if not check_password(password, account.password):
                return None
        elif candidate.password != verified_hash:
            Account.objects.filter(pk=account.pk).update(password=candidate.password)
        raw = secrets.token_urlsafe(32)
        expires_at = timezone.now() + timedelta(days=7)
        MobileSession.objects.create(account=account, token_digest=digest(raw), expires_at=expires_at)
    return {"access_token": raw, "token_type": "Bearer", "expires_at": expires_at.isoformat(),
            "user": user_info(account)}


@csrf_exempt
@require_POST
def login(request):
    if request.content_type != "application/json":
        return api_error("INVALID_INPUT", "请使用 application/json", 415)
    try:
        body = request.read(8193)
        if len(body) > 8192:
            return api_error("INVALID_INPUT", "登录参数过长", 413)
        data = json.loads(body)
    except (ValueError, UnicodeError, RecursionError):
        data = None
    if not isinstance(data, dict):
        return api_error("INVALID_INPUT", "需要账号与密码", 400)
    username, password = data.get("username"), data.get("password")
    if not isinstance(username, str) or not isinstance(password, str) or len(password) > 4096:
        return invalid_credentials()
    username = Account.normalize_username(username.strip())
    if len(username) > Account._meta.get_field("username").max_length:
        return invalid_credentials()
    try:
        username.encode("utf-8")
        password.encode("utf-8")
    except UnicodeEncodeError:
        return invalid_credentials()
    keys = reserve_attempt(request.META.get("REMOTE_ADDR", ""), username)
    if keys is None:
        return api_error("LOGIN_THROTTLED", "尝试次数过多，请稍后重试", 429)
    result = issue_mobile_session(username, password)
    if result is None:
        return invalid_credentials()
    release_success(keys)
    return private(JsonResponse(result))


@require_GET
def me(request):
    account = mobile_account(request)
    return private(JsonResponse({"user": user_info(account)})) if account else unauthorized()


@csrf_exempt
@require_POST
def logout(request):
    session = current_session(request)
    if not session:
        return unauthorized()
    MobileSession.objects.filter(pk=session.pk, revoked_at__isnull=True).update(revoked_at=timezone.now())
    return private(HttpResponse(status=204))
