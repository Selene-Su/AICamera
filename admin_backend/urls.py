from django.http import JsonResponse
from django.urls import include, path
from django.views.decorators.http import require_GET
from django.views.generic import RedirectView

from server.protocol import MODEL_NAME

from . import auth


@require_GET
def health(request):
    return JsonResponse({"status": "ok", "model": MODEL_NAME})


urlpatterns = [
    path("", RedirectView.as_view(pattern_name="console:overview", http_method_names=["get", "head"])),
    path("health", health),
    path("v1/auth/login", auth.login),
    path("v1/auth/me", auth.me),
    path("v1/auth/logout", auth.logout),
    path("v1/gallery/", include("admin_backend.gallery_urls")),
    path("admin/", include("admin_backend.console_urls")),
    path("", include("admin_backend.cloud_urls")),
]
