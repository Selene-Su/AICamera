import uuid
from datetime import datetime
from zoneinfo import ZoneInfo
from unittest.mock import patch

from django.contrib.auth.models import Permission
from django.test import Client, TestCase
from django.urls import reverse

from .models import Account, AdminAction, CloudRequest, Theme, Work


class StaffConsoleTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.staff = Account.objects.create_superuser("staff", password="test-login-1234")
        cls.student = Account.objects.create_user("student", password="test-login-4321")
        cls.limited = Account.objects.create_user("operator", is_staff=True)
        cls.theme = Theme.objects.create(name="校园黄昏", status="open")
        cls.work = Work.objects.create(author=cls.student, theme=cls.theme, title="窗外",
                                      client_submission_id=uuid.uuid4(), fingerprint="a" * 64)

    def test_browser_session_login_csrf_and_logout(self):
        client = Client(enforce_csrf_checks=True)
        self.assertRedirects(client.get("/"), "/admin/", fetch_redirect_response=False)
        self.assertRedirects(client.get("/admin/"), "/admin/login/?next=/admin/")
        login = reverse("console:login")
        destination = "/admin/reviews/?status=pending"
        self.assertContains(client.get(login, {"next": destination}), "普通用户请在 AI 相机应用内")
        credentials = {"username": self.student.username, "password": "test-login-4321"}
        self.assertEqual(client.post(login, credentials).status_code, 403)
        credentials["csrfmiddlewaretoken"] = client.cookies["csrftoken"].value
        self.assertContains(client.post(login, credentials), "无法登录")
        credentials.update(username="staff", password="test-login-1234", next=destination)
        self.assertRedirects(client.post(login, credentials), destination)
        self.assertEqual(client.get("/admin/logout/").status_code, 405)
        self.assertEqual(client.post("/admin/themes/", {"name": "X"}).status_code, 403)
        self.assertEqual(client.post("/admin/logout/", {"csrfmiddlewaretoken": client.cookies["csrftoken"].value}).status_code, 302)
        self.assertEqual(client.get("/admin/reviews/").status_code, 302)

    def test_staff_permissions_and_roster_boundaries(self):
        self.client.force_login(self.student)
        self.assertEqual(self.client.get("/admin/").status_code, 403)
        self.client.force_login(self.limited)
        self.limited.user_permissions.add(Permission.objects.get(codename="view_account"))
        response = self.client.get("/admin/users/")
        self.assertContains(response, "student")
        self.assertNotContains(response, "开通用户")
        self.assertNotContains(response, "最近云端使用")
        self.assertNotContains(self.client.get("/admin/"), "云端活跃账号")
        for page in ("themes", "reviews", "works", "audit", "requests", "account_new"):
            self.assertEqual(self.client.get(reverse("console:" + page)).status_code, 403)
        self.assertEqual(self.client.get(reverse("console:account", args=[self.staff.pk])).status_code, 404)
        response = self.client.post(reverse("console:account", args=[self.student.pk]), {"enabled": "no", "version": 1})
        self.assertEqual(response.status_code, 403)
        self.student.refresh_from_db()
        self.assertTrue(self.student.cloud_enabled)

    def test_operational_forms_and_stale_review(self):
        self.client.force_login(self.staff)
        self.client.post("/admin/themes/", {"name": "静物", "description": "完整画幅"}, follow=True)
        theme = Theme.objects.get(name="静物")
        self.assertEqual(theme.status, "draft")
        theme_url = reverse("console:theme", args=[theme.pk])
        self.assertContains(self.client.get(theme_url), "完整画幅")
        self.client.post(theme_url, {"action": "edit", "name": "窗边静物", "description": "保留原始画幅"})
        self.assertContains(self.client.get(theme_url), "保留原始画幅")
        self.client.post(theme_url, {"action": "publish"})
        self.assertEqual(self.client.post(theme_url, {"action": "edit", "name": "过期窗口"}).status_code, 409)
        self.client.post(theme_url, {"action": "close"})
        theme.refresh_from_db()
        self.assertEqual(theme.status, "closed")
        review_url = reverse("console:review", args=[self.work.pk])
        response = self.client.get(review_url)
        self.assertContains(response, f"/v1/gallery/works/{self.work.pk}/image?size=display")
        self.assertEqual(self.client.post(review_url, {"action": "reject", "version": 1}).status_code, 400)
        self.assertEqual(self.client.post(review_url, {"action": "approve", "version": 1}).status_code, 302)
        self.assertEqual(self.client.post(review_url, {"action": "reject", "version": 1, "reason": "迟到的处理"}).status_code, 409)
        work_url = reverse("console:work", args=[self.work.pk])
        self.client.post(work_url, {"action": "feature", "version": 2})
        self.assertContains(self.client.get("/admin/works/?featured=yes"), self.work.title)
        self.client.post(work_url, {"action": "remove", "version": 3, "reason": "不符合主题"})
        self.assertNotContains(self.client.get("/admin/works/"), self.work.title)
        self.assertContains(self.client.get("/admin/audit/"), "不符合主题")
        self.assertContains(self.client.get("/admin/reviews/?status=removed"), self.work.title)

    def test_open_and_toggle_account_with_audit(self):
        self.client.force_login(self.staff)
        self.assertContains(self.client.post("/admin/users/new/", {"username": "camera", "password": "123"}), "初始密码", status_code=400)
        response = self.client.post("/admin/users/new/", {"username": "camera", "password": "some-difficult-pass-1", "is_staff": "1"})
        account = Account.objects.get(username="camera")
        self.assertFalse(account.is_staff)
        self.assertTrue(account.check_password("some-difficult-pass-1"))
        self.assertRedirects(response, reverse("console:account", args=[account.pk]))
        detail = response.url
        for _ in range(2):
            self.assertEqual(self.client.post(detail, {"enabled": "no", "version": 1}).status_code, 302)
        self.assertEqual(self.client.post(detail, {"enabled": "yes", "version": 1}).status_code, 409)
        self.assertEqual(self.client.post(detail, {"enabled": "yes", "version": 2}).status_code, 302)
        self.assertEqual(AdminAction.objects.filter(target_account=account).count(), 3)
        self.assertNotContains(self.client.get("/admin/users/?cloud=disabled"), "查看账号")
        self.assertContains(self.client.get(detail), "恢复团队云")

    def test_beijing_daily_aggregation_and_drill_down(self):
        self.client.force_login(self.staff)
        boundary = datetime(2026, 5, 6, 16, 0, tzinfo=ZoneInfo("UTC"))
        before = boundary.replace(hour=15, minute=59)
        for moment, entered, calls, result, cache in [
            (before, before, 10, "success", False), (boundary, boundary, 2, "success", False),
            (boundary, boundary, 0, "success", True), (boundary, None, 0, "denied", False),
            (boundary, None, None, "unknown", False),
        ]:
            row = CloudRequest.objects.create(account=self.student, route="/v1/composition", entered_at=entered,
                                              model_calls=calls, cache_hit=cache, outcome=result)
            CloudRequest.objects.filter(pk=row.pk).update(created_at=moment)
        with patch("admin_backend.console_accounts.timezone.localdate", return_value=boundary.astimezone(ZoneInfo("Asia/Shanghai")).date()):
            response = self.client.get("/admin/")
        self.assertEqual(response.context["attempt_count"], 4)
        self.assertEqual(response.context["calls"], 2)
        self.assertEqual(response.context["active_count"], 1)
        self.assertEqual(response.context["unknown_count"], 1)
        for scope, count in [("", 4), ("active", 2), ("known", 3), ("unknown", 1)]:
            response = self.client.get("/admin/requests/", {"day": "2026-05-07", "scope": scope})
            self.assertEqual(response.context["page"].paginator.count, count)

    def test_roster_pagination_keeps_filter(self):
        self.client.force_login(self.staff)
        Account.objects.bulk_create([Account(username="test" + str(i), cloud_enabled=False) for i in range(22)])
        response = self.client.get("/admin/users/?cloud=disabled&q=test")
        self.assertContains(response, "cloud=disabled&amp;q=test&amp;page=2")
        self.assertEqual(len(response.context["page"]), 20)
        response = self.client.get("/admin/users/?cloud=disabled&q=test&page=2")
        self.assertEqual(len(response.context["page"]), 2)
