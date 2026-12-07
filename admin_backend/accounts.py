from django.contrib.auth.password_validation import validate_password
from django.core.exceptions import PermissionDenied, ValidationError
from django.db import IntegrityError, transaction
from django.utils import timezone

from .models import Account, AdminAction, MobileSession


class StateConflict(Exception):
    pass


def require_staff(actor, permission):
    if not (actor.is_active and actor.is_staff and actor.has_perm("admin_backend." + permission)):
        raise PermissionDenied


def create_camera_account(actor, username, password):
    require_staff(actor, "add_account")
    account = Account(username=Account.normalize_username(username.strip()))
    account.full_clean(exclude=["password"])
    validate_password(password, user=account)
    account.set_password(password)
    try:
        with transaction.atomic():
            account.save(force_insert=True)
            AdminAction.objects.create(actor=actor, target_account=account, action="create_account", after="active")
    except IntegrityError:
        if Account.objects.filter(username=account.username).exists():
            raise ValidationError("用户名已存在")
        raise
    return account


@transaction.atomic
def reset_camera_password(actor, account_id, password, confirmation):
    require_staff(actor, "reset_camera_password")
    account = Account.objects.select_for_update().get(pk=account_id, is_staff=False, is_superuser=False)
    if password != confirmation:
        raise ValidationError("两次输入的新密码不同。")
    if len(password) > 4096:
        raise ValidationError("密码过长，最多允许 4096 个字符。")
    validate_password(password, user=account)
    account.set_password(password)
    account.save(update_fields=["password"])
    MobileSession.objects.filter(account=account, revoked_at__isnull=True).update(revoked_at=timezone.now())
    AdminAction.objects.create(actor=actor, target_account=account, action="reset_password")


@transaction.atomic
def set_cloud(actor, account_id, enabled, version, reason=""):
    require_staff(actor, "set_cloud")
    account = Account.objects.get(pk=account_id, is_staff=False, is_superuser=False)
    if account.cloud_enabled == enabled:
        return account
    changed = Account.objects.filter(pk=account.pk, is_staff=False, is_superuser=False, cloud_version=version).update(
        cloud_enabled=enabled, cloud_version=account.cloud_version + 1)
    if not changed:
        raise StateConflict("云权限已变更，请刷新后重试。")
    AdminAction.objects.create(actor=actor, target_account=account, action="enable_cloud" if enabled else "disable_cloud",
                               before="disabled" if enabled else "enabled", after="enabled" if enabled else "disabled",
                               reason=reason)
    account.refresh_from_db()
    return account
