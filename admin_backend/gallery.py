import uuid
from datetime import datetime
from functools import wraps

from django.core import signing
from django.core.exceptions import RequestDataTooBig, TooManyFieldsSent, TooManyFilesSent
from django.db.models import OuterRef, Q, Subquery
from django.http import HttpResponse, JsonResponse
from django.http.multipartparser import MultiPartParserError
from django.urls import reverse
from django.views.decorators.csrf import csrf_exempt

from .auth import api_error, mobile_account
from .gallery_ops import MAX_UPLOAD, GalleryError, submit_work, withdraw_work, work_not_found
from .models import Theme, Work


PAGE_SIZE = 20


def gallery_endpoint(*methods, public_read=False, staff_read=False):
    """Guests may browse public GETs. Only designated review reads accept a staff cookie."""
    def decorate(view):
        @wraps(view)
        def wrapped(request, *args, **kwargs):
            account = mobile_account(request)
            has_credentials = "Authorization" in request.headers
            if account is None and staff_read and not has_credentials:
                user = request.user
                if user.is_authenticated and user.is_active and user.is_staff and user.has_perm("admin_backend.review_works"):
                    account = user
            try:
                anonymous_read = public_read and request.method == "GET" and not has_credentials
                if account is None and not anonymous_read:
                    raise GalleryError("AUTH_REQUIRED", "请先登录", 401)
                if request.method not in methods:
                    response = api_error("METHOD_NOT_ALLOWED", "不支持此请求方法", 405)
                    response["Allow"] = ", ".join(methods)
                else:
                    response = view(request, account, *args, **kwargs)
            except GalleryError as error:
                response = api_error(error.code, error.message, error.status)
            response["Cache-Control"] = "private, no-store"
            return response
        return csrf_exempt(wrapped)
    return decorate


def image_url(work_id, size):
    if work_id is None:
        return None
    return reverse("gallery_image", args=[work_id]) + "?size=" + size


def timestamp(value):
    return value.isoformat().replace("+00:00", "Z") if value is not None else None


def work_card(work, *, personal=False, detail=False):
    readable_id = work.pk if work.status != "withdrawn" else None
    item = {
        "id": work.pk, "theme_id": work.theme_id, "title": work.title, "featured": work.featured,
        "published_at": timestamp(work.published_at), "thumbnail_url": image_url(readable_id, "thumb"),
    }
    if detail:
        item["display_url"] = image_url(readable_id, "display")
    if personal:
        item.update(status=work.status, reason=work.reason, created_at=timestamp(work.created_at))
    return item


def published_works(account):
    rows = Work.objects.filter(status="published")
    return rows.filter(guest_visible=True) if account is None else rows


@gallery_endpoint("GET", public_read=True)
def themes(request, account):
    latest = published_works(account).filter(theme_id=OuterRef("pk")).order_by("-published_at", "-id")
    rows = Theme.objects.filter(status__in=["open", "closed"]).annotate(
        cover_id=Subquery(latest.values("pk")[:1])).order_by("-published_at", "-pk")
    return JsonResponse({"items": [
        {"id": theme.pk, "name": theme.name, "description": theme.description,
         "status": theme.status, "cover_thumbnail_url": image_url(theme.cover_id, "thumb")}
        for theme in rows
    ]})


def page(request, queryset, key, scope, *, personal=False):
    salt = "gallery-page:" + scope
    if "cursor" in request.GET:
        try:
            token = request.GET["cursor"]
            if len(token) > 512:
                raise ValueError
            instant, entry_id = signing.loads(token, salt=salt)
            instant = datetime.fromisoformat(instant)
        except (signing.BadSignature, TypeError, ValueError):
            raise GalleryError("INVALID_WORK", "翻页标记无效，请刷新列表")
        queryset = queryset.filter(Q(**{f"{key}__lt": instant}) | Q(**{key: instant, "pk__lt": entry_id}))
    rows = list(queryset.order_by("-" + key, "-id")[:PAGE_SIZE + 1])
    cursor = None
    if len(rows) > PAGE_SIZE:
        rows.pop()
        last = rows[-1]
        cursor = signing.dumps([getattr(last, key).isoformat(), last.pk], salt=salt)
    return JsonResponse({"items": [work_card(work, personal=personal) for work in rows], "next_cursor": cursor})


def theme_number(value):
    try:
        number = int(value)
        if not 0 < number < 2**63:
            raise ValueError
    except (ValueError, TypeError):
        raise GalleryError("INVALID_WORK", "请指定有效的主题编号")
    return number


def upload(request, author):
    if request.content_type != "multipart/form-data":
        raise GalleryError("UNSUPPORTED_IMAGE", "请使用 multipart/form-data 提交 JPEG", 415)
    try:
        length = int(request.META.get("CONTENT_LENGTH") or 0)
    except ValueError:
        raise GalleryError("INVALID_WORK", "无效的上传长度")
    if length > MAX_UPLOAD + 64 * 1024:
        raise GalleryError("IMAGE_TOO_LARGE", "分享图超过 2 MiB", 413)
    try:
        fields, files = request.POST, request.FILES
    except RequestDataTooBig:
        raise GalleryError("IMAGE_TOO_LARGE", "上传数据过大", 413)
    except (MultiPartParserError, TooManyFieldsSent, TooManyFilesSent):
        raise GalleryError("INVALID_WORK", "无效的投稿表单")
    if set(files) != {"image"} or len(files.getlist("image")) != 1:
        raise GalleryError("INVALID_WORK", "每次投稿需要一张分享图")
    required = {"theme_id", "title", "client_submission_id"}
    if set(fields) not in (required, required | {"audience"}) or any(len(fields.getlist(k)) != 1 for k in fields):
        raise GalleryError("INVALID_WORK", "投稿表单字段无效")
    audience = fields.get("audience", "members")
    if audience not in ("members", "public"):
        raise GalleryError("INVALID_WORK", "可见范围须为 members 或 public")
    title = fields["title"].strip()
    if not 1 <= len(title) <= 60:
        raise GalleryError("INVALID_WORK", "标题须为 1 至 60 字")
    try:
        submission_id = uuid.UUID(fields["client_submission_id"])
    except ValueError:
        raise GalleryError("INVALID_WORK", "请提供有效的 UUID 提交编号")
    theme_id = theme_number(fields["theme_id"])
    image = files["image"]
    if image.size > MAX_UPLOAD:
        raise GalleryError("IMAGE_TOO_LARGE", "分享图超过 2 MiB", 413)
    work, created = submit_work(author, theme_id, title, submission_id, image.read(MAX_UPLOAD + 1),
                                guest_visible=audience == "public")
    return JsonResponse({"id": work.pk, "status": work.status}, status=201 if created else 200)


@gallery_endpoint("GET", "POST", public_read=True)
def works(request, account):
    if request.method == "POST":
        return upload(request, account)
    rows = published_works(account)
    theme_id = None
    if "theme_id" in request.GET:
        theme_id = theme_number(request.GET["theme_id"])
        rows = rows.filter(theme_id=theme_id)
    featured = request.GET.get("featured", "false")
    if featured not in ("true", "false"):
        raise GalleryError("INVALID_WORK", "精选条件须为 true 或 false")
    if featured == "true":
        rows = rows.filter(featured=True)
    return page(request, rows, "published_at", f"works:{theme_id}:{featured}")


@gallery_endpoint("GET")
def my_works(request, account):
    return page(request, Work.objects.filter(author=account), "created_at", f"mine:{account.pk}", personal=True)


def readable_works(account):
    if account is None:
        return published_works(account)
    if account.is_staff:
        return Work.objects.all()
    return published_works(account) | Work.objects.filter(author=account)


@gallery_endpoint("GET", public_read=True, staff_read=True)
def work_detail(request, account, work_id):
    work = readable_works(account).filter(pk=work_id).first()
    if work is None:
        raise work_not_found()
    personal = account is not None and (account.is_staff or work.author_id == account.pk)
    return JsonResponse(work_card(work, personal=personal, detail=True))


@gallery_endpoint("GET", public_read=True, staff_read=True)
def work_image(request, account, work_id):
    size = request.GET.get("size", "display")
    if size not in ("thumb", "display"):
        raise GalleryError("INVALID_WORK", "图片尺寸须为 thumb 或 display")
    rows = readable_works(account).filter(pk=work_id).exclude(status="withdrawn")
    # Authorize and fetch just the requested JPEG in a single database snapshot.
    content = rows.values_list("media__" + size, flat=True).first()
    if content is None:
        raise work_not_found()
    return HttpResponse(content, content_type="image/jpeg")


@gallery_endpoint("POST")
def withdraw(request, account, work_id):
    work = withdraw_work(account, work_id)
    return JsonResponse({"id": work.pk, "status": work.status})
