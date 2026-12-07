from django.urls import path

from . import console, console_accounts, console_gallery

app_name = "console"

urlpatterns = [
    path("", console_accounts.overview, name="overview"),
    path("login/", console.StaffLogin.as_view(), name="login"),
    path("logout/", console.StaffLogout.as_view(), name="logout"),
    path("users/", console_accounts.users, name="users"),
    path("users/new/", console_accounts.account_new, name="account_new"),
    path("users/<int:account_id>/", console_accounts.account_detail, name="account"),
    path("users/<int:account_id>/password/", console_accounts.account_password, name="account_password"),
    path("requests/", console_accounts.requests, name="requests"),
    path("themes/", console_gallery.themes, name="themes"),
    path("themes/<int:theme_id>/", console_gallery.themes, name="theme"),
    path("reviews/", console_gallery.work_queue, name="reviews"),
    path("reviews/<int:work_id>/", console_gallery.work_queue, name="review"),
    path("works/", console_gallery.work_queue, {"published": True}, name="works"),
    path("works/<int:work_id>/", console_gallery.work_queue, {"published": True}, name="work"),
    path("audit/", console_accounts.audit, name="audit"),
]
