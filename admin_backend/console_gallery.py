"""Staff views for gallery themes, moderation and published works."""
from django.contrib import messages
from django.shortcuts import get_object_or_404, redirect

from .console import THEME_STATES, WORK_STATES, page_for, screen, staff_page
from .gallery_ops import GalleryError, change_theme, create_theme, moderate_work, update_draft
from .models import Theme, Work


@staff_page("manage_themes", ("GET", "POST"))
def themes(request, theme_id=None):
    selected = get_object_or_404(Theme, pk=theme_id) if theme_id else None
    error, status = "", 200
    if request.method == "POST":
        try:
            if selected is None:
                selected = create_theme(request.user, request.POST.get("name", ""), request.POST.get("description", ""))
                messages.success(request, "草稿已保存，请预览后发布。")
            elif request.POST.get("action") == "edit":
                selected = update_draft(request.user, selected.pk, request.POST.get("name", ""),
                                        request.POST.get("description", ""))
                messages.success(request, "草稿已更新。")
            else:
                selected = change_theme(request.user, selected.pk, request.POST.get("action", ""))
                messages.success(request, "主题状态已更新。")
            return redirect("console:theme", theme_id=selected.pk)
        except GalleryError as exc:
            error, status = exc.message, exc.status
            if selected:
                selected.refresh_from_db()
    rows = page_for(request, Theme.objects.order_by("-pk"))
    for item in rows:
        item.state_label = THEME_STATES[item.status]
    return screen(request, "themes", "themes", selected=selected, page=rows,
                  state_label=THEME_STATES[selected.status] if selected else "",
                  error=error, status=status)


def work_filters(request, published):
    rows = Work.objects.select_related("theme", "author")
    if published:
        rows = rows.filter(status="published").order_by("-published_at", "-pk")
        flag = request.GET.get("featured")
        if flag in ("yes", "no"):
            rows = rows.filter(featured=(flag == "yes"))
    else:
        rows = rows.order_by("-created_at", "-pk")
        state = request.GET.get("status", "pending")
        if state in WORK_STATES:
            rows = rows.filter(status=state)
    theme = request.GET.get("theme", "")
    if theme.isascii() and theme.isdecimal() and len(theme) <= 18:
        rows = rows.filter(theme_id=int(theme))
    author = request.GET.get("author", "").strip()
    if author:
        rows = rows.filter(author__username__icontains=author)
    return rows


@staff_page("review_works", ("GET", "POST"))
def work_queue(request, work_id=None, published=False):
    section = "works" if published else "reviews"
    rows = work_filters(request, published)
    selection = Work.objects.select_related("theme", "author")
    selected = get_object_or_404(selection, pk=work_id) if work_id else None
    error, status = "", 200
    if request.method == "POST":
        if not selected:
            return screen(request, section, "error", error="请选择要处理的作品。", status=400)
        allowed = ("feature", "unfeature", "remove") if published else ("approve", "reject")
        action = request.POST.get("action")
        try:
            version = int(request.POST.get("version", ""))
            if action not in allowed:
                raise ValueError
        except (ValueError, TypeError):
            return screen(request, section, "error", error="操作或状态版本无效，请重新打开作品。", status=400)
        try:
            moderate_work(request.user, selected.pk, action, version, request.POST.get("reason", ""))
        except GalleryError as exc:
            error, status = exc.message, exc.status
            selected.refresh_from_db()
        else:
            messages.success(request, "作品处理结果已保存。")
            return redirect("console:" + section)

    page = page_for(request, rows)
    for item in page:
        item.state_label = WORK_STATES[item.status]
    if not published and selected is None and page.object_list:
        selected = page.object_list[0]
    if selected:
        selected.state_label = WORK_STATES[selected.status]
    return screen(request, section, "works", page=page, selected=selected, error=error, status=status,
                  themes=Theme.objects.order_by("name"), states=WORK_STATES.items(),
                  state_filter=request.GET.get("status", "pending"))
