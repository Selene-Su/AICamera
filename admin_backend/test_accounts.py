import hashlib
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from threading import Barrier
from unittest.mock import patch

from django.contrib.auth.models import Permission
from django.core.cache import cache
from django.core.exceptions import PermissionDenied, ValidationError
from django.core.management import call_command
from django.db import close_old_connections, connections, DatabaseError
from django.test import TestCase, TransactionTestCase, override_settings
from django.utils import timezone

from .accounts import StateConflict, create_camera_account, set_cloud
from .models import Account, AdminAction, MobileSession


@override_settings(PASSWORD_HASHERS=["django.contrib.auth.hashers.MD5PasswordHasher"])
class AccountsTests(TestCase):
    def setUp(self):
        self.staff = Account.objects.create_superuser("lead", password="Lead-test-35491")
        self.phone = Account.objects.create_user("camera-a", password="Phone-test-72839")
        cache.clear()

    def login(self, username="camera-a", password="Phone-test-72839"):
        return self.client.post("/v1/auth/login", {"username": username, "password": password},
                                content_type="application/json")

    def test_sessions_hash_expiry_logout_and_live_permissions(self):
        first = self.login()
        self.assertEqual(first.status_code, 200)
        self.assertEqual(first["Cache-Control"], "private, no-store")
        raw = first.json()["access_token"]
        other = self.login().json()["access_token"]
        auth = {"HTTP_AUTHORIZATION": "Bearer " + raw}
        auth2 = {"HTTP_AUTHORIZATION": "Bearer " + other}
        self.assertNotEqual(raw, other)
        self.assertTrue(MobileSession.objects.filter(token_digest=hashlib.sha256(raw.encode()).hexdigest()).exists())
        set_cloud(self.staff, self.phone.pk, False, self.phone.cloud_version)
        self.assertFalse(self.client.get("/v1/auth/me", **auth).json()["user"]["cloud_enabled"])
        self.assertEqual(self.client.post("/v1/auth/logout", **auth).status_code, 204)
        self.assertEqual(self.client.get("/v1/auth/me", **auth).status_code, 401)
        self.assertEqual(self.client.get("/v1/auth/me", **auth2).status_code, 200)
        MobileSession.objects.update(expires_at=timezone.now() - timedelta(seconds=1))
        self.assertEqual(self.client.get("/v1/auth/me", **auth2).status_code, 401)

    def test_failed_login_throttle_inactive_and_staff(self):
        denied = self.login("lead", "Lead-test-35491")
        self.assertEqual((denied.status_code, denied.json()["reason_code"]), (401, "INVALID_CREDENTIALS"))
        self.assertEqual(self.login(password="wrong").json()["reason_code"], "INVALID_CREDENTIALS")
        raw = self.login().json()["access_token"]
        Account.objects.filter(pk=self.phone.pk).update(is_active=False)
        self.assertEqual(self.client.get("/v1/auth/me", HTTP_AUTHORIZATION="Bearer " + raw).status_code, 401)
        self.assertEqual(self.login().status_code, 401)
        for _ in range(8):
            self.assertEqual(self.login("nonexistent").status_code, 401)
        self.assertEqual(self.login("nonexistent").status_code, 429)

    def test_success_resets_consecutive_failures_for_this_login(self):
        for _ in range(7):
            self.assertEqual(self.login(password="wrong").status_code, 401)
        self.assertEqual(self.login().status_code, 200)
        self.assertEqual(self.login(password="wrong").status_code, 401)
        self.assertEqual(self.login().status_code, 200)

    def test_account_creation_requires_valid_password_and_audit_commit(self):
        with self.assertRaises(PermissionDenied):
            create_camera_account(self.phone, "another", "Strong-random-651")
        with self.assertRaises(ValidationError):
            create_camera_account(self.staff, "another", "123")
        with patch.object(AdminAction.objects, "create", side_effect=DatabaseError("unavailable")), self.assertRaises(DatabaseError):
            create_camera_account(self.staff, "another", "Strong-random-651")
        self.assertFalse(Account.objects.filter(username="another").exists())
        added = create_camera_account(self.staff, "another", "Strong-random-651")
        self.assertFalse(added.is_staff)
        self.assertTrue(added.check_password("Strong-random-651"))
        self.assertEqual(AdminAction.objects.get().target_account_id, added.pk)
        with self.assertRaises(ValidationError):
            create_camera_account(self.staff, "another", "Strong-random-651")

    def test_version_conflict_idempotency_staff_protection(self):
        version = self.phone.cloud_version
        set_cloud(self.staff, self.phone.pk, False, version, "暂停测试")
        set_cloud(self.staff, self.phone.pk, False, version)
        with self.assertRaises(StateConflict):
            set_cloud(self.staff, self.phone.pk, True, version)
        self.assertEqual(AdminAction.objects.count(), 1)
        with self.assertRaises(Account.DoesNotExist):
            set_cloud(self.staff, self.staff.pk, False, version)
        permission = Permission.objects.get(codename="view_account", content_type__app_label="admin_backend")
        viewer = Account.objects.create_user("viewer", is_staff=True)
        viewer.user_permissions.add(permission)
        with self.assertRaises(PermissionDenied):
            set_cloud(viewer, self.phone.pk, True, version + 1)

    def test_limited_staff_provisioning(self):
        with patch("admin_backend.management.commands.createoperator.getpass", return_value="Random-staff-156643"):
            call_command("createoperator", "reviewer", "review", verbosity=0)
        staff = Account.objects.get(username="reviewer")
        self.assertTrue(staff.is_staff)
        self.assertTrue(staff.has_perm("admin_backend.review_works"))
        self.assertFalse(staff.has_perm("admin_backend.set_cloud"))
        self.assertFalse(staff.is_superuser)


class AccountConcurrencyTests(TransactionTestCase):
    def test_concurrent_toggles_leave_one_matching_audit(self):
        staff = Account.objects.create_superuser("ops")
        phone = Account.objects.create_user("camera")
        gate = Barrier(2)
        def disable():
            close_old_connections()
            try:
                actor = Account.objects.get(pk=staff.pk)
                gate.wait(timeout=5)
                return set_cloud(actor, phone.pk, False, phone.cloud_version).cloud_version
            finally:
                connections.close_all()
        with ThreadPoolExecutor(2) as workers:
            values = list(workers.map(lambda _: disable(), range(2)))
        phone.refresh_from_db()
        self.assertEqual(values, [phone.cloud_version, phone.cloud_version])
        self.assertFalse(phone.cloud_enabled)
        self.assertEqual(AdminAction.objects.filter(target_account=phone, action="disable_cloud").count(), 1)
