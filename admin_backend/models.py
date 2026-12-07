import uuid

from django.contrib.auth.models import AbstractUser
from django.db import models


class Account(AbstractUser):
    cloud_enabled = models.BooleanField(default=True)
    cloud_version = models.PositiveIntegerField(default=1)

    class Meta:
        permissions = [("set_cloud", "停启相机账号的团队云"), ("reset_camera_password", "重置相机账号密码")]


class MobileSession(models.Model):
    account = models.ForeignKey(Account, on_delete=models.CASCADE)
    token_digest = models.CharField(max_length=64, unique=True)
    issued_at = models.DateTimeField(auto_now_add=True)
    expires_at = models.DateTimeField()
    revoked_at = models.DateTimeField(null=True)


class CloudRequest(models.Model):
    attempt_id = models.UUIDField(default=uuid.uuid4, unique=True, editable=False)
    account = models.ForeignKey(Account, on_delete=models.PROTECT)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)
    entered_at = models.DateTimeField(null=True)
    route = models.CharField(max_length=32)
    session_id = models.CharField(max_length=128, blank=True)
    request_id = models.CharField(max_length=128, blank=True)
    revision = models.PositiveBigIntegerField(null=True)
    http_status = models.PositiveSmallIntegerField(null=True)
    outcome = models.CharField(max_length=16, default="pending")
    reason_code = models.CharField(max_length=64, blank=True)
    elapsed_ms = models.PositiveIntegerField(null=True)
    model_calls = models.PositiveIntegerField(null=True)
    cache_hit = models.BooleanField(default=False)

    class Meta:
        indexes = [models.Index(fields=["account", "-created_at"])]


class Theme(models.Model):
    name = models.CharField(max_length=100)
    description = models.TextField(blank=True)
    status = models.CharField(max_length=16, default="draft")
    published_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        permissions = [("manage_themes", "管理投稿主题")]


class Work(models.Model):
    author = models.ForeignKey(Account, on_delete=models.PROTECT)
    theme = models.ForeignKey(Theme, on_delete=models.PROTECT)
    title = models.CharField(max_length=60)
    status = models.CharField(max_length=16, default="pending")
    guest_visible = models.BooleanField(default=False)
    featured = models.BooleanField(default=False)
    reason = models.TextField(blank=True)
    created_at = models.DateTimeField(auto_now_add=True)
    published_at = models.DateTimeField(null=True, blank=True)
    version = models.PositiveIntegerField(default=1)
    client_submission_id = models.UUIDField()
    fingerprint = models.CharField(max_length=64)

    class Meta:
        permissions = [("review_works", "审核投稿与管理已发布作品")]
        constraints = [models.UniqueConstraint(fields=["author", "client_submission_id"],
                                               name="unique_author_submission")]
        indexes = [models.Index(fields=["theme", "status", "-published_at", "-id"]),
                   models.Index(fields=["status", "-published_at", "-id"]),
                   models.Index(fields=["author", "-created_at", "-id"])]


class WorkMedia(models.Model):
    work = models.OneToOneField(Work, primary_key=True, related_name="media", on_delete=models.CASCADE)
    display = models.BinaryField()
    thumb = models.BinaryField()


class AdminAction(models.Model):
    actor = models.ForeignKey(Account, on_delete=models.PROTECT, related_name="actions_taken")
    target_account = models.ForeignKey(Account, null=True, on_delete=models.PROTECT, related_name="actions_received")
    theme = models.ForeignKey(Theme, null=True, on_delete=models.PROTECT)
    work = models.ForeignKey(Work, null=True, on_delete=models.PROTECT)
    action = models.CharField(max_length=40)
    before = models.CharField(max_length=32, blank=True)
    after = models.CharField(max_length=32, blank=True)
    reason = models.TextField(blank=True)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)
