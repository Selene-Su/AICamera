import uuid
from datetime import datetime
from zoneinfo import ZoneInfo
from unittest.mock import patch

from django.contrib.auth.models import Permission
from django.core.cache import cache
from django.core.management import call_command
from django.test import Client, TestCase, override_settings
from django.test.utils import override_script_prefix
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
        detail = reverse("console:account", args=[self.student.pk])
        self.assertNotContains(self.client.get(detail), "确认重置密码")
        self.assertEqual(self.client.post(reverse("console:account_password", args=[self.student.pk]),
                                          {"new_password": "Unauthorised-421", "confirmation": "Unauthorised-421"}).status_code, 403)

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

    @override_script_prefix("/camera")
    def test_review_and_published_images_use_the_deployment_prefix(self):
        self.client.force_login(self.staff)
        image = f"/camera/v1/gallery/works/{self.work.pk}/image"
        for status, section in (("pending", "reviews"), ("published", "works")):
            with self.subTest(section=section):
                self.work.status = status
                self.work.save(update_fields=["status"])
                # PATH_INFO is relative to the WSGI mount, just as it is for an image request.
                response = self.client.get(f"/admin/{section}/{self.work.pk}/", SCRIPT_NAME="/camera")
                self.assertContains(response, f'src="{image}?size=thumb"')
                self.assertContains(response, f'src="{image}?size=display"')
                self.assertContains(response, f'href="{image}?size=display"')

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

    @override_settings(PASSWORD_HASHERS=["django.contrib.auth.hashers.MD5PasswordHasher"])
    def test_account_operator_resets_password_and_only_target_phone_sessions(self):
        cache.clear()
        with patch("admin_backend.management.commands.createoperator.getpass", return_value="Operator-581216"):
            call_command("createoperator", "account-operator", "accounts", verbosity=0)
        operator = Account.objects.get(username="account-operator")
        target = Account.objects.create_user("target", password="Original-14869")
        other = Account.objects.create_user("other", password="Unchanged-32945")
        password = {"new_password": "Replacement-46182", "confirmation": "Replacement-46182"}
        detail = reverse("console:account", args=[target.pk])
        action = reverse("console:account_password", args=[target.pk])
        phone = Client()

        def sign_in(username, value):
            return phone.post("/v1/auth/login", {"username": username, "password": value},
                              content_type="application/json")

        def session_status(raw):
            return phone.get("/v1/auth/me", HTTP_AUTHORIZATION="Bearer " + raw).status_code

        old = [sign_in(target.username, "Original-14869").json()["access_token"] for _ in range(2)]
        unaffected = sign_in(other.username, "Unchanged-32945").json()["access_token"]
        web = Client(enforce_csrf_checks=True)
        web.force_login(operator)
        self.assertContains(web.get(detail), "确认重置密码")
        self.assertEqual(web.get(action).status_code, 405)
        self.assertEqual(web.post(action, password).status_code, 403)
        csrf = {"csrfmiddlewaretoken": web.cookies["csrftoken"].value}
        mismatch = web.post(action, csrf | password | {"confirmation": "Different-1415"})
        self.assertContains(mismatch, "两次输入的新密码不同", status_code=400)
        self.assertNotContains(mismatch, password["new_password"], status_code=400)
        weak = web.post(action, csrf | {"new_password": "123", "confirmation": "123"})
        self.assertEqual(weak.status_code, 400)
        self.assertEqual(session_status(old[0]), 200)
        self.assertEqual(web.post(reverse("console:account_password", args=[self.staff.pk]), csrf | password).status_code, 404)
        self.assertRedirects(web.post(action, csrf | password), detail)
        self.assertEqual([session_status(token) for token in old], [401, 401])
        self.assertEqual(session_status(unaffected), 200)
        self.assertEqual(sign_in(target.username, "Original-14869").status_code, 401)
        self.assertEqual(sign_in(target.username, password["new_password"]).status_code, 200)
        entry = AdminAction.objects.get(action="reset_password", actor=operator, target_account=target)
        self.assertEqual((entry.before, entry.after, entry.reason), ("", "", ""))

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
