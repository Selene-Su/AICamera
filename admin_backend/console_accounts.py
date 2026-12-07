"""Account operations, cloud request drill-down and read-only audit."""
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from django.contrib import messages
from django.core.exceptions import PermissionDenied, ValidationError
from django.db.models import Count, OuterRef, Q, Subquery, Sum
from django.http import Http404
from django.shortcuts import get_object_or_404, redirect
from django.utils import timezone
from django.views.decorators.debug import sensitive_post_parameters

from .accounts import StateConflict, create_camera_account, reset_camera_password, set_cloud
from .console import WORK_STATES, THEME_STATES, page_for, screen, staff_page
from .models import Account, AdminAction, CloudRequest, Theme, Work

BEIJING = ZoneInfo("Asia/Shanghai")
ROUTES = {
    "/v1/composition": "云端构图", "/v1/composition/select": "联合选片",
    "/v1/filters": "滤镜推荐",
}
OUTCOMES = {
    "pending": "处理中", "success": "成功", "failed": "失败", "unknown": "结果未知",
    "denied": "权限拒绝", "degraded": "业务降级",
}
ACTIONS = {
    "approve": "审核通过", "reject": "驳回投稿", "feature": "设为精选", "unfeature": "取消精选",
    "remove": "下架作品", "withdraw": "撤回投稿", "submit": "提交作品",
    "create_theme": "新建主题", "edit_theme": "编辑草稿", "publish_theme": "发布主题", "close_theme": "截止征集",
    "create_account": "开通用户", "disable_cloud": "停用团队云", "enable_cloud": "恢复团队云",
    "reset_password": "重置相机账号密码",
}
STATES = {
    **THEME_STATES, **WORK_STATES, "featured": "精选", "enabled": "已启用",
    "disabled": "已停用", "active": "可登录",
}


def cloud_rows():
    return CloudRequest.objects.select_related("account").order_by("-created_at", "-pk")


def day_bounds(day):
    start = datetime.combine(day, time.min, tzinfo=BEIJING)
    return start, start + timedelta(days=1)


def daily_rows(day, field="created_at"):
    start, end = day_bounds(day)
    return cloud_rows().filter(**{field + "__gte": start, field + "__lt": end})


def describe_requests(rows):
    for row in rows:
        row.route_label = ROUTES.get(row.route, row.route)
        row.outcome_label = OUTCOMES.get(row.outcome, row.outcome)
    return rows


def audit_rows():
    return AdminAction.objects.select_related("actor", "target_account", "theme", "work").order_by("-created_at", "-pk")


def describe_actions(rows):
    for row in rows:
        row.action_label = ACTIONS.get(row.action, row.action)
        row.before_label = STATES.get(row.before, row.before)
        row.after_label = STATES.get(row.after, row.after)
    return rows


@staff_page()
def overview(request):
    today = timezone.localdate(timezone=BEIJING)
    values = {"today": today}
    if request.user.has_perm("admin_backend.view_cloudrequest"):
        attempts = daily_rows(today)
        values.update(attempts.aggregate(
            attempt_count=Count("pk"), calls=Sum("model_calls", default=0),
            unknown_count=Count("pk", filter=Q(model_calls__isnull=True))))
        values["active_count"] = daily_rows(today, "entered_at").values("account_id").distinct().order_by().count()
        values["recent"] = describe_requests(list(attempts[:7]))
    if request.user.has_perm("admin_backend.manage_themes"):
        values["open_count"] = Theme.objects.filter(status="open").count()
    if request.user.has_perm("admin_backend.review_works"):
        values["pending_count"] = Work.objects.filter(status="pending").count()
        values["published_count"] = Work.objects.filter(status="published").count()
    return screen(request, "overview", "overview", **values)


@staff_page("view_cloudrequest")
def requests(request):
    day_value = request.GET.get("day", "")
    scope = request.GET.get("scope", "")
    rows = cloud_rows()
    if day_value:
        try:
            day = date.fromisoformat(day_value)
            rows = daily_rows(day, "entered_at" if scope == "active" else "created_at")
        except (ValueError, OverflowError):
            return screen(request, "overview", "error", error="请选择有效日期。", status=400)
    if scope == "active":
        rows = rows.filter(entered_at__isnull=False)
    elif scope == "known":
        rows = rows.filter(model_calls__isnull=False)
    elif scope == "unknown":
        rows = rows.filter(model_calls__isnull=True)
    account = request.GET.get("account", "").strip()
    if account:
        rows = rows.filter(account__username=account)
    page = page_for(request, rows)
    describe_requests(page)
    return screen(request, "overview", "requests", title="云端请求", page=page)


@staff_page("view_account")
def users(request):
    rows = Account.objects.filter(is_staff=False, is_superuser=False).order_by("username")
    if request.user.has_perm("admin_backend.view_cloudrequest"):
        latest = CloudRequest.objects.filter(account=OuterRef("pk"), entered_at__isnull=False).order_by("-entered_at")
        rows = rows.annotate(last_entered=Subquery(latest.values("entered_at")[:1]))
    search = request.GET.get("q", "").strip()
    if search:
        match = Q(username__icontains=search)
        if search.isascii() and search.isdecimal() and len(search) <= 18:
            match |= Q(pk=int(search))
        rows = rows.filter(match)
    flag = request.GET.get("cloud")
    if flag in ("enabled", "disabled"):
        rows = rows.filter(cloud_enabled=(flag == "enabled"))
    return screen(request, "users", "users", page=page_for(request, rows))


@sensitive_post_parameters("password")
@staff_page("add_account", ("GET", "POST"))
def account_new(request):
    error = ""
    if request.method == "POST":
        try:
            account = create_camera_account(request.user, request.POST.get("username", ""), request.POST.get("password", ""))
        except ValidationError as exc:
            error = " ".join(exc.messages)
        else:
            messages.success(request, "相机账号已开通。")
            if request.user.has_perm("admin_backend.view_account"):
                return redirect("console:account", account_id=account.pk)
            return redirect("console:account_new")
    return screen(request, "users", "account_new", error=error, status=400 if error else 200)


@staff_page("view_account", ("GET", "POST"))
def account_detail(request, account_id):
    account = get_object_or_404(Account, pk=account_id, is_staff=False, is_superuser=False)
    error, status = "", 200
    if request.method == "POST":
        if not request.user.has_perm("admin_backend.set_cloud"):
            raise PermissionDenied
        flag = request.POST.get("enabled", "")
        try:
            if flag not in ("yes", "no"):
                raise ValueError
            version = int(request.POST.get("version", ""))
            set_cloud(request.user, account.pk, flag == "yes", version, request.POST.get("reason", ""))
        except StateConflict:
            error, status = "云权限已更新，请核对最新状态后重试。", 409
        except (TypeError, ValueError):
            error, status = "云权限或状态版本无效，请刷新页面。", 400
        except ValidationError as exc:
            error, status = " ".join(exc.messages), 400
        else:
            messages.success(request, "团队云权限已保存。")
            return redirect("console:account", account_id=account.pk)
        account.refresh_from_db()
    return account_page(request, account, error, status)


def account_page(request, account, error="", status=200):
    context = {}
    if request.user.has_perm("admin_backend.view_cloudrequest"):
        context["recent"] = describe_requests(list(cloud_rows().filter(account=account)[:10]))
    if request.user.has_perm("admin_backend.view_adminaction"):
        context["actions"] = describe_actions(list(audit_rows().filter(target_account=account)[:10]))
    return screen(request, "users", "account", account=account, error=error, status=status, **context)


@sensitive_post_parameters("new_password", "confirmation")
@staff_page("view_account", ("POST",))
def account_password(request, account_id):
    try:
        reset_camera_password(request.user, account_id, request.POST.get("new_password", ""),
                              request.POST.get("confirmation", ""))
    except Account.DoesNotExist:
        raise Http404
    except ValidationError as exc:
        account = get_object_or_404(Account, pk=account_id, is_staff=False, is_superuser=False)
        return account_page(request, account, " ".join(exc.messages), 400)
    messages.success(request, "密码已重置，用户需要在手机上重新登录。")
    return redirect("console:account", account_id=account_id)


@staff_page("view_adminaction")
def audit(request):
    rows = audit_rows()
    account = request.GET.get("account", "").strip()
    if account:
        rows = rows.filter(target_account__username=account)
    page = page_for(request, rows)
    describe_actions(page)
    return screen(request, "audit", "audit", page=page)
