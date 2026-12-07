"""Gallery state changes shared by the staff site and phone API."""
import hashlib
import io
import json
import logging

from django.db import transaction
from django.utils import timezone

from .models import AdminAction, Theme, Work, WorkMedia
from .permissions import has_staff_permission


MAX_UPLOAD = 2 * 1024 * 1024
MAX_PIXELS = 8_000_000


class GalleryError(Exception):
    def __init__(self, code, message, status=400):
        super().__init__(message)
        self.code = code
        self.message = message
        self.status = status


def work_not_found():
    return GalleryError("WORK_NOT_FOUND", "作品不存在或不可访问", 404)


def require_staff(actor, permission):
    if not has_staff_permission(actor, permission):
        raise GalleryError("PERMISSION_DENIED", "当前职员无此操作权限", 403)


def theme_content(name, description):
    name, description = name.strip(), description.strip()
    if not name or len(name) > Theme._meta.get_field("name").max_length:
        raise GalleryError("INVALID_THEME", "请填写有效的主题名称")
    limit = Theme._meta.get_field("description").max_length
    if limit and len(description) > limit:
        raise GalleryError("INVALID_THEME", "主题说明过长")
    return name, description


@transaction.atomic
def create_theme(actor, name, description):
    require_staff(actor, "manage_themes")
    name, description = theme_content(name, description)
    theme = Theme.objects.create(name=name, description=description, status="draft")
    AdminAction.objects.create(actor=actor, action="create_theme", theme=theme, after="draft")
    return theme


@transaction.atomic
def update_draft(actor, theme_id, name, description):
    require_staff(actor, "manage_themes")
    name, description = theme_content(name, description)
    theme = Theme.objects.filter(pk=theme_id).first()
    if theme is None:
        raise GalleryError("THEME_NOT_FOUND", "主题不存在", 404)
    if theme.status != "draft":
        raise GalleryError("THEME_CONFLICT", "主题已发布，请刷新页面", 409)
    if (theme.name, theme.description) != (name, description):
        theme.name, theme.description = name, description
        theme.save(update_fields=["name", "description"])
        AdminAction.objects.create(actor=actor, theme=theme, action="edit_theme", before="draft", after="draft")
    return theme


@transaction.atomic
def change_theme(actor, theme_id, action):
    require_staff(actor, "manage_themes")
    theme = Theme.objects.filter(pk=theme_id).first()
    if theme is None:
        raise GalleryError("THEME_NOT_FOUND", "主题不存在", 404)
    changes = {"publish": ("draft", "open"), "close": ("open", "closed")}
    if action not in changes:
        raise GalleryError("INVALID_THEME", "未知主题操作")
    before, after = changes[action]
    fields = {"status": after}
    if action == "publish":
        fields["published_at"] = timezone.now()
    if not Theme.objects.filter(pk=theme_id, status=before).update(**fields):
        raise GalleryError("THEME_CONFLICT", "主题状态已更新，请刷新页面", 409)
    AdminAction.objects.create(actor=actor, theme=theme, action=action + "_theme", before=before, after=after)
    theme.refresh_from_db()
    return theme


@transaction.atomic
def moderate_work(actor, work_id, action, version, reason=""):
    require_staff(actor, "review_works")
    work = Work.objects.filter(pk=work_id).first()
    if work is None:
        raise work_not_found()
    try:
        version = int(version)
    except (ValueError, TypeError):
        raise GalleryError("INVALID_WORK", "缺少有效的作品版本")
    if work.version != version:
        raise GalleryError("WORK_CONFLICT", "作品已更新，请刷新后再操作", 409)
    reason = reason.strip() if action in ("approve", "reject", "remove") else ""
    if action in ("reject", "remove") and not reason:
        raise GalleryError("INVALID_WORK", "请填写可向作者展示的原因")
    limit = Work._meta.get_field("reason").max_length
    if limit and len(reason) > limit:
        raise GalleryError("INVALID_WORK", "原因过长")
    changes = {
        "approve": ("pending", "published"),
        "reject": ("pending", "rejected"),
        "remove": ("published", "removed"),
        "feature": ("published", "published"),
        "unfeature": ("published", "published"),
    }
    if action not in changes:
        raise GalleryError("INVALID_WORK", "未知审核操作")
    expected, target = changes[action]
    if work.status != expected:
        raise GalleryError("WORK_CONFLICT", "当前作品状态不允许此操作", 409)
    featured = action == "feature"
    if action in ("feature", "unfeature") and work.featured == featured:
        return work
    fields = {"status": target, "version": version + 1, "featured": featured}
    if action in ("approve", "reject", "remove"):
        fields["reason"] = reason
    if action == "approve":
        fields["published_at"] = timezone.now()
    if not Work.objects.filter(pk=work_id, status=expected, version=version).update(**fields):
        raise GalleryError("WORK_CONFLICT", "作品已更新，请刷新后再操作", 409)
    before = "featured" if work.featured else expected
    after = "featured" if featured else target
    AdminAction.objects.create(actor=actor, theme_id=work.theme_id, work=work, action=action,
                               before=before, after=after, reason=reason)
    work.refresh_from_db()
    return work


def jpeg_variant(photo, edge, byte_limit):
    from PIL.Image import Resampling

    resized = photo.copy()
    resized.thumbnail((edge, edge), Resampling.LANCZOS)
    while True:
        for quality in (88, 72, 55):
            stream = io.BytesIO()
            resized.save(stream, "JPEG", quality=quality, optimize=True)
            if stream.tell() <= byte_limit:
                return stream.getvalue()
        resized.thumbnail(tuple(max(1, side * 3 // 4) for side in resized.size), Resampling.LANCZOS)


def prepare_photo(raw):
    # Only a new submission needs the image codecs. Existing images are served from storage.
    try:
        from PIL import Image, ImageOps, UnidentifiedImageError
    except ImportError as error:
        logging.getLogger(__name__).exception("Gallery image codecs unavailable")
        raise GalleryError("IMAGE_PROCESSING_UNAVAILABLE", "暂时无法处理分享图", 503) from error
    try:
        with Image.open(io.BytesIO(raw), formats=["JPEG"]) as source:
            if source.width * source.height > MAX_PIXELS:
                raise GalleryError("IMAGE_TOO_LARGE", "分享图超过 800 万像素", 413)
            source.load()
            upright = ImageOps.exif_transpose(source).convert("RGB")
            upright.info.clear()
    except Image.DecompressionBombError:
        raise GalleryError("IMAGE_TOO_LARGE", "分享图超过 800 万像素", 413)
    except (UnidentifiedImageError, OSError, SyntaxError, ValueError):
        raise GalleryError("UNSUPPORTED_IMAGE", "请提供可完整解码的 JPEG 分享图", 415)
    return jpeg_variant(upright, 1600, 1024 * 1024), jpeg_variant(upright, 320, 64 * 1024)


def submit_work(author, theme_id, title, submission_id, raw, *, guest_visible=False):
    title = title.strip() if isinstance(title, str) else ""
    max_title = Work._meta.get_field("title").max_length
    if not 1 <= len(title) <= max_title:
        raise GalleryError("INVALID_WORK", f"标题须为 1 至 {max_title} 字")
    if len(raw) > MAX_UPLOAD:
        raise GalleryError("IMAGE_TOO_LARGE", "分享图超过 2 MiB", 413)
    # Hash the canonical fields and exact uploaded bytes before any lossy re-encoding.
    digest = hashlib.sha256(json.dumps([theme_id, title], ensure_ascii=False).encode("utf-8"))
    digest.update(b"\0")
    digest.update(raw)
    fingerprint = digest.hexdigest()
    prior = Work.objects.filter(author=author, client_submission_id=submission_id)

    def replay():
        existing = prior.first()
        if existing and (existing.fingerprint != fingerprint or existing.guest_visible != guest_visible):
            raise GalleryError("SUBMISSION_ID_CONFLICT", "此提交编号已用于其他内容", 409)
        return existing

    existing = replay()
    if existing:
        return existing, False
    display, thumb = prepare_photo(raw)
    with transaction.atomic():
        # SQLite BEGIN IMMEDIATE serializes this recheck with closing, retries and withdrawals.
        existing = replay()
        if existing:
            return existing, False
        if not Theme.objects.filter(pk=theme_id, status="open").exists():
            raise GalleryError("THEME_CLOSED", "此主题当前未征集，请重新选择主题", 409)
        work = Work.objects.create(author=author, theme_id=theme_id, title=title, status="pending",
                                   client_submission_id=submission_id, fingerprint=fingerprint, guest_visible=guest_visible)
        WorkMedia.objects.create(work=work, display=display, thumb=thumb)
        AdminAction.objects.create(actor=author, theme_id=theme_id, work=work, action="submit", after="pending")
        return work, True


@transaction.atomic
def withdraw_work(author, work_id):
    work = Work.objects.filter(pk=work_id, author=author).first()
    if work is None:
        raise work_not_found()
    if work.status == "withdrawn":
        return work
    before = work.status
    work.status = "withdrawn"
    work.featured = False
    work.reason = ""
    work.version += 1
    work.save(update_fields=["status", "featured", "reason", "version"])
    WorkMedia.objects.filter(work=work).delete()
    AdminAction.objects.create(actor=author, theme_id=work.theme_id, work=work, action="withdraw",
                               before=before, after="withdrawn")
    return work
