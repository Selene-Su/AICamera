"""Shared staff authentication, page rendering and display labels."""
from functools import wraps

from django.contrib.admin.forms import AdminAuthenticationForm
from django.contrib.auth.views import LoginView, LogoutView, redirect_to_login
from django.core.paginator import Paginator
from django.shortcuts import render
from django.urls import reverse, reverse_lazy
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_http_methods

from .permissions import require_staff


class StaffLogin(LoginView):
    template_name = "console/login.html"
    authentication_form = AdminAuthenticationForm
    next_page = reverse_lazy("console:overview")


class StaffLogout(LogoutView):
    next_page = reverse_lazy("console:login")


def staff_page(permission=None, methods=("GET",)):
    def decorate(view):
        @never_cache
        @require_http_methods(methods)
        @wraps(view)
        def checked(request, *args, **kwargs):
            if not request.user.is_authenticated:
                return redirect_to_login(request.get_full_path(), reverse("console:login"))
            require_staff(request.user, permission)
            return view(request, *args, **kwargs)
        return checked
    return decorate


def page_for(request, rows):
    return Paginator(rows, 20).get_page(request.GET.get("page"))


PAGES = {
    "overview": ("概览", "查看团队云请求、内容运营与系统运行情况。"),
    "users": ("用户管理", "按用户名查找班级账号，管理团队云 AI 权限。"),
    "themes": ("主题管理", "发布主题后，学生可以投稿。截止后已发布作品仍可浏览。"),
    "reviews": ("投稿审核", "核对分享图、主题和标题，再将处理结果发给作者。"),
    "works": ("已发布作品", "筛选已发布内容，管理精选与下架。"),
    "audit": ("审计记录", "查看操作者、目标对象、变更结果和处理原因。"),
}


def screen(request, section, template, *, status=200, **context):
    title, description = PAGES[section]
    return render(request, "console/" + template + ".html", {
        "section": section, "title": title, "description": description, **context,
    }, status=status)


THEME_STATES = {"draft": "草稿", "open": "征集中", "closed": "已截止"}
WORK_STATES = {
    "pending": "待审核", "published": "已发布", "rejected": "未通过",
    "removed": "已下架", "withdrawn": "已撤回",
}
