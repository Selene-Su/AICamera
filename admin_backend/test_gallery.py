import io
import sys
import uuid
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from unittest.mock import patch

from django.core.files.uploadedfile import SimpleUploadedFile
from django.db import close_old_connections
from django.test import Client, TestCase, TransactionTestCase, override_settings
from django.utils import timezone
from PIL import Image

from .gallery_ops import GalleryError, change_theme, create_theme, moderate_work, submit_work, withdraw_work
from .models import Account, AdminAction, Work, WorkMedia


BASE = "/v1/gallery"


def photo(size=(96, 64), exif=None):
    stream = io.BytesIO()
    Image.new("RGB", size, (215, 150, 60)).save(stream, "JPEG", exif=exif or b"")
    return stream.getvalue()


def signed_in(account):
    client = Client()
    login = client.post("/v1/auth/login", {"username": account.username, "password": "test-password-679"},
                        content_type="application/json")
    assert login.status_code == 200, login.content
    client.defaults["HTTP_AUTHORIZATION"] = "Bearer " + login.json()["access_token"]
    return client


def submit(client, theme, data, submission_id=None, title="校园黄昏", **fields):
    return client.post(BASE + "/works", {
        "image": SimpleUploadedFile("private-original.jpg", data, content_type="image/jpeg"),
        "client_submission_id": str(submission_id or uuid.uuid4()),
        "theme_id": str(theme.pk), "title": title, **fields,
    })


@override_settings(PASSWORD_HASHERS=["django.contrib.auth.hashers.MD5PasswordHasher"])
class GalleryFlowTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.a = Account.objects.create_user("student-a", password="test-password-679")
        cls.b = Account.objects.create_user("student-b", password="test-password-679")
        cls.staff = Account.objects.create_superuser("reviewer", password="staff-password-679")
        cls.theme = create_theme(cls.staff, "校园黄昏", "日落后的校园")
        change_theme(cls.staff, cls.theme.pk, "publish")

    def setUp(self):
        self.author = signed_in(self.a)
        self.reader = signed_in(self.b)

    def test_submission_rules_are_shared_by_python_and_mobile_callers(self):
        raw, key = photo(), uuid.uuid4()
        for title in (None, "   ", "字" * 61):
            with self.subTest(title=title):
                with self.assertRaises(GalleryError) as caught:
                    submit_work(self.a, self.theme.pk, title, key, raw)
                self.assertEqual(caught.exception.code, "INVALID_WORK")
        self.assertFalse(Work.objects.exists())

        work, created = submit_work(self.a, self.theme.pk, "  晚霞  ", key, raw)
        self.assertTrue(created)
        self.assertEqual(work.title, "晚霞")
        retry = submit(self.author, self.theme, raw, key, title="晚霞")
        self.assertEqual(retry.status_code, 200)
        self.assertEqual(retry.json()["id"], work.pk)
        self.assertEqual(AdminAction.objects.filter(work=work, action="submit").count(), 1)

    def test_missing_image_codecs_only_block_new_uploads(self):
        raw, key = photo(), uuid.uuid4()
        original = submit(self.author, self.theme, raw, key).json()
        with patch.dict(sys.modules, {"PIL": None}):
            with self.assertLogs("admin_backend.gallery_ops", level="ERROR"):
                failed = submit(self.author, self.theme, raw)
            self.assertEqual((failed.status_code, failed.json()["reason_code"]), (503, "IMAGE_PROCESSING_UNAVAILABLE"))
            self.assertEqual(self.author.get("/v1/auth/me").status_code, 200)
            self.assertEqual(self.author.get(f"{BASE}/works/{original['id']}/image").status_code, 200)
            retry = submit(self.author, self.theme, raw, key)
            self.assertEqual((retry.status_code, retry.json()), (200, original))
        self.assertEqual(Work.objects.count(), 1)
        self.assertEqual(AdminAction.objects.filter(action="submit").count(), 1)

    def test_guest_reads_approved_public_works_only(self):
        guest = Client()
        raw, key = photo(), uuid.uuid4()
        public_id = submit(self.author, self.theme, raw, key, audience="public").json()["id"]
        self.assertEqual(submit(self.author, self.theme, raw, key, audience="public").status_code, 200)
        self.assertEqual(submit(self.author, self.theme, raw, key).status_code, 409)
        self.assertEqual(submit(self.author, self.theme, raw, audience="invalid").status_code, 400)
        legacy_id = submit(self.author, self.theme, raw).json()["id"]
        public = f"{BASE}/works/{public_id}"
        legacy = f"{BASE}/works/{legacy_id}"
        self.assertEqual(guest.get(public).status_code, 404)
        self.assertEqual(guest.get(public + "/image").status_code, 404)
        self.assertEqual(guest.get(BASE + "/me/works").status_code, 401)
        self.assertEqual(submit(guest, self.theme, raw).status_code, 401)
        self.assertEqual(guest.post(public + "/withdraw").status_code, 401)
        for work_id in (public_id, legacy_id):
            moderate_work(self.staff, work_id, "approve", Work.objects.get(pk=work_id).version)
        self.assertEqual(guest.get(BASE + "/themes").json()["items"][0]["cover_thumbnail_url"], public + "/image?size=thumb")
        self.assertEqual(self.reader.get(BASE + "/themes").json()["items"][0]["cover_thumbnail_url"], legacy + "/image?size=thumb")
        self.assertEqual([row["id"] for row in guest.get(BASE + "/works").json()["items"]], [public_id])
        self.assertNotIn("reason", guest.get(public).json())
        for path in (public, public + "/image?size=thumb", public + "/image?size=display"):
            self.assertEqual(guest.get(path).status_code, 200)
            self.assertEqual(guest.get(path, HTTP_AUTHORIZATION="Bearer invalid").status_code, 401)
        for path in (legacy, legacy + "/image?size=thumb", legacy + "/image?size=display"):
            self.assertEqual(guest.get(path).status_code, 404)
            self.assertEqual(self.reader.get(path).status_code, 200)
        self.author.post(public + "/withdraw")
        self.assertIsNone(guest.get(BASE + "/themes").json()["items"][0]["cover_thumbnail_url"])
        self.assertEqual(guest.get(public + "/image?size=thumb").status_code, 404)
        self.assertEqual(guest.get(public + "/image?size=display").status_code, 404)

    def test_two_accounts_one_photo_through_withdrawal(self):
        uploaded = submit(self.author, self.theme, photo())
        self.assertEqual(uploaded.status_code, 201, uploaded.content)
        work_id = uploaded.json()["id"]
        self.assertEqual(uploaded.json()["status"], "pending")
        detail = f"{BASE}/works/{work_id}"
        thumb = detail + "/image?size=thumb"
        self.assertEqual(self.reader.get(BASE + "/works").json()["items"], [])
        self.assertEqual(self.reader.get(thumb).status_code, 404)
        self.assertEqual(self.reader.get(detail).status_code, 404)
        self.assertEqual(self.reader.post(detail + "/withdraw").status_code, 404)
        staff_browser = Client()
        staff_browser.force_login(self.staff)
        self.assertEqual(staff_browser.get(thumb).status_code, 200)
        moderate_work(self.staff, work_id, "approve", Work.objects.get(pk=work_id).version)
        self.assertEqual(self.reader.get(BASE + "/themes").json()["items"][0]["cover_thumbnail_url"], thumb)
        self.assertEqual(self.reader.get(BASE + "/works").json()["items"][0]["id"], work_id)
        display = self.reader.get(detail).json()["display_url"]
        image = self.reader.get(display)
        self.assertEqual(image.status_code, 200)
        self.assertEqual(Image.open(io.BytesIO(image.content)).size, (96, 64))
        self.assertIn("no-store", image["Cache-Control"])
        self.assertEqual(self.author.post(detail + "/withdraw").json()["status"], "withdrawn")
        self.assertEqual(self.reader.get(BASE + "/works").json()["items"], [])
        self.assertIsNone(self.reader.get(BASE + "/themes").json()["items"][0]["cover_thumbnail_url"])
        for url in (thumb, display):
            for client in (self.author, self.reader, staff_browser):
                self.assertEqual(client.get(url).status_code, 404)
        self.assertFalse(WorkMedia.objects.filter(work_id=work_id).exists())
        record = self.author.get(BASE + "/me/works").json()["items"][0]
        self.assertEqual(record["status"], "withdrawn")
        self.assertIsNone(record["thumbnail_url"])

    def test_retry_of_original_survives_closing_and_withdrawal(self):
        raw, key = photo(), uuid.uuid4()
        path = BASE + "/works/"
        first = submit(self.author, self.theme, raw, key).json()
        self.assertEqual(submit(self.reader, self.theme, raw, key).status_code, 201)
        change_theme(self.staff, self.theme.pk, "close")
        self.assertEqual(submit(self.author, self.theme, raw, key).json(), first)
        self.assertEqual(submit(self.author, self.theme, raw).json()["reason_code"], "THEME_CLOSED")
        moderate_work(self.staff, first["id"], "approve", Work.objects.get(pk=first["id"]).version)
        self.assertEqual(self.reader.get(path + str(first["id"])).status_code, 200)
        url = path + str(first["id"]) + "/withdraw"
        self.assertEqual(self.author.post(url).json(), self.author.post(url).json())
        replay = submit(self.author, self.theme, raw, key)
        self.assertEqual(replay.status_code, 200)
        self.assertEqual(replay.json(), {"id": first["id"], "status": "withdrawn"})
        for changed_raw, changed_title in [(raw, "更改"), (photo((32, 32)), "校园黄昏")]:
            conflict = submit(self.author, self.theme, changed_raw, key, changed_title)
            self.assertEqual(conflict.status_code, 409)
            self.assertEqual(conflict.json()["reason_code"], "SUBMISSION_ID_CONFLICT")
        self.assertEqual(Work.objects.count(), 2)
        self.assertEqual(AdminAction.objects.filter(action="withdraw").count(), 1)

    def test_reason_visibility_feature_and_removal(self):
        raw = photo()
        work = Work.objects.get(pk=submit(self.author, self.theme, raw).json()["id"])
        url = f"{BASE}/works/{work.pk}"
        with self.assertRaises(GalleryError):
            moderate_work(self.staff, work.pk, "reject", work.version)
        work = moderate_work(self.staff, work.pk, "reject", work.version, reason="偏离主题")
        self.assertEqual(self.author.get(url).json()["reason"], "偏离主题")
        self.assertEqual(self.reader.get(url).status_code, 404)
        work = Work.objects.get(pk=submit(self.author, self.theme, raw).json()["id"])
        url = f"{BASE}/works/{work.pk}"
        work = moderate_work(self.staff, work.pk, "approve", work.version)
        for action, count in (("feature", 1), ("unfeature", 0), ("feature", 1)):
            work = moderate_work(self.staff, work.pk, action, work.version)
            self.assertEqual(len(self.reader.get(BASE + "/works?featured=true").json()["items"]), count)
        with self.assertRaises(GalleryError):
            moderate_work(self.staff, work.pk, "remove", work.version, reason="  ")
        work = moderate_work(self.staff, work.pk, "remove", work.version, reason="作者请求下架")
        self.assertFalse(work.featured)
        self.assertEqual(self.author.get(url).json()["reason"], "作者请求下架")
        self.assertEqual(self.reader.get(url + "/image?size=display").status_code, 404)
        self.assertEqual(self.author.get(url + "/image?size=display").status_code, 200)

    def test_reencoding_dimensions_orientation_and_metadata(self):
        exif = Image.Exif()
        exif[274], exif[270] = 6, "private annotation"
        item = submit(self.author, self.theme, photo((2000, 1000), exif)).json()
        for size, dimensions, limit in (("thumb", (160, 320), 64 * 1024), ("display", (800, 1600), 1024 * 1024)):
            result = self.author.get(f"{BASE}/works/{item['id']}/image?size={size}")
            with Image.open(io.BytesIO(result.content)) as actual:
                self.assertEqual(actual.format, "JPEG")
                self.assertEqual(actual.size, dimensions)
                self.assertFalse(actual.getexif())
            self.assertLessEqual(len(result.content), limit)

    def test_invalid_uploads_and_draft_visibility(self):
        raw = photo()
        draft = create_theme(self.staff, "未发布", "")
        self.assertNotIn(draft.pk, [t["id"] for t in self.author.get(BASE + "/themes").json()["items"]])
        self.assertEqual(submit(self.author, draft, raw).json()["reason_code"], "THEME_CLOSED")
        for data, error, status in [
            (b"not an image", "UNSUPPORTED_IMAGE", 415), (raw[:len(raw)//2], "UNSUPPORTED_IMAGE", 415),
            (raw.ljust(2 * 1024 * 1024 + 1, b"x"), "IMAGE_TOO_LARGE", 413),
            (photo((4000, 2001)), "IMAGE_TOO_LARGE", 413),
        ]:
            response = submit(self.author, self.theme, data)
            self.assertEqual((response.status_code, response.json()["reason_code"]), (status, error))
        for title in (" ", "字" * 61):
            self.assertEqual(submit(self.author, self.theme, raw, title=title).status_code, 400)
        self.assertEqual(submit(self.author, self.theme, raw, "invalid-key").status_code, 400)
        self.assertFalse(Work.objects.exists())

    def test_permissions_and_web_session_boundary(self):
        work_id = submit(self.author, self.theme, photo()).json()["id"]
        url = f"{BASE}/works/{work_id}/image?size=display"
        session = Client()
        self.assertEqual(session.get(url).status_code, 404)
        session.force_login(self.a)
        self.assertEqual(session.get(url).status_code, 404)
        ordinary_staff = Account.objects.create_user("limited-staff", is_staff=True)
        session.force_login(ordinary_staff)
        self.assertEqual(session.get(url).status_code, 404)
        with self.assertRaises(GalleryError):
            moderate_work(ordinary_staff, work_id, "approve", Work.objects.get(pk=work_id).version)
        session.force_login(self.staff)
        self.assertEqual(session.get(url, HTTP_AUTHORIZATION="Bearer invalid").status_code, 401)
        self.assertEqual(session.post(f"{BASE}/works/{work_id}/withdraw").status_code, 401)
        self.a.cloud_enabled = False
        self.a.save(update_fields=["cloud_enabled"])
        self.assertEqual(self.author.get(url).status_code, 200)
        self.assertEqual(submit(self.author, self.theme, photo()).status_code, 201)

    def test_keyset_pages_with_tied_timestamps_and_cover_updates(self):
        now = timezone.now()
        ids = []
        for i in range(23):
            work = Work.objects.create(author=self.a, theme=self.theme, title=str(i), status="published",
                                       published_at=now, client_submission_id=uuid.uuid4(), fingerprint="a" * 64)
            ids.append(work.pk)
        first = self.reader.get(BASE + "/works", {"theme_id": self.theme.pk}).json()
        self.assertEqual([item["id"] for item in first["items"]], ids[::-1][:20])
        second = self.reader.get(BASE + "/works", {"theme_id": self.theme.pk, "cursor": first["next_cursor"]}).json()
        self.assertEqual([item["id"] for item in second["items"]], ids[::-1][20:])
        self.assertIsNone(second["next_cursor"])
        self.assertEqual(self.reader.get(BASE + "/works", {"cursor": "invalid"}).status_code, 400)
        mine = self.author.get(BASE + "/me/works").json()
        self.assertEqual(len(self.author.get(BASE + "/me/works", {"cursor": mine["next_cursor"]}).json()["items"]), 3)
        self.assertEqual(self.reader.get(BASE + "/me/works", {"cursor": mine["next_cursor"]}).status_code, 400)
        withdraw_work(self.a, ids[-1])
        self.assertEqual(self.reader.get(BASE + "/themes").json()["items"][0]["cover_thumbnail_url"],
                         f"{BASE}/works/{ids[-2]}/image?size=thumb")

    def test_rollback_media_and_audit(self):
        with patch.object(WorkMedia.objects, "create", side_effect=RuntimeError("media")), self.assertRaises(RuntimeError):
            submit_work(self.a, self.theme.pk, "标题", uuid.uuid4(), photo())
        self.assertFalse(Work.objects.exists())
        work, _ = submit_work(self.a, self.theme.pk, "标题", uuid.uuid4(), photo())
        with patch.object(AdminAction.objects, "create", side_effect=RuntimeError("audit")), self.assertRaises(RuntimeError):
            moderate_work(self.staff, work.pk, "approve", work.version)
        work.refresh_from_db()
        self.assertEqual(work.status, "pending")


class GalleryConcurrencyTests(TransactionTestCase):
    def setUp(self):
        self.author = Account.objects.create_user("a")
        self.staff = Account.objects.create_user("s", is_superuser=True, is_staff=True)
        self.theme = create_theme(self.staff, "校园", "")
        change_theme(self.staff, self.theme.pk, "publish")
        self.raw, self.key = photo(), uuid.uuid4()

    @staticmethod
    def race(left, right):
        gate = Barrier(2, timeout=10)

        def run(operation):
            close_old_connections()
            try:
                gate.wait()
                return operation()
            except GalleryError as error:
                return error.status
            finally:
                close_old_connections()

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = [pool.submit(run, op) for op in (left, right)]
            return [result.result(timeout=25) for result in results]

    def submit(self):
        return submit_work(self.author, self.theme.pk, "标题", self.key, self.raw)

    def test_two_uploads_and_two_reviewers(self):
        results = self.race(self.submit, self.submit)
        self.assertCountEqual([created for _, created in results], [True, False])
        self.assertEqual(WorkMedia.objects.count(), 1)
        work = Work.objects.get()
        second_staff = Account.objects.create_user("s2", is_superuser=True, is_staff=True)
        results = self.race(lambda: moderate_work(self.staff, work.pk, "approve", work.version),
                            lambda: moderate_work(second_staff, work.pk, "reject", work.version, "原因"))
        self.assertEqual(results.count(409), 1)
        self.assertEqual(AdminAction.objects.filter(work=work, action="submit").count(), 1)
        self.assertEqual(AdminAction.objects.filter(work=work, action__in=("approve", "reject")).count(), 1)
        work.refresh_from_db()
        self.assertIn(work.status, ("published", "rejected"))

    def test_concurrent_review_and_withdrawal(self):
        work, _ = self.submit()
        self.race(lambda: moderate_work(self.staff, work.pk, "approve", work.version),
                  lambda: withdraw_work(self.author, work.pk))
        work.refresh_from_db()
        self.assertEqual(work.status, "withdrawn")
        self.assertFalse(WorkMedia.objects.exists())
        self.assertEqual(AdminAction.objects.filter(work=work).latest("pk").action, "withdraw")
