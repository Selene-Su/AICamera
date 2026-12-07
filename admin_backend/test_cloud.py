from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from textwrap import dedent
import threading
from unittest.mock import patch

from django.db import OperationalError, connections
from django.test import Client, SimpleTestCase, TestCase, TransactionTestCase

from server.filters import blind_order
from server.service import Service
from server.tests.test_delivery import frame_request, proposal, request
from server.tests.test_service import Scripted, decision

from .models import Account, CloudRequest


PLAN = "/v1/composition"
SELECT = "/v1/composition/select"
FILTERS = "/v1/filters"
PASSWORD = "camera-test-password-51"


def sign_in(account):
    client = Client()
    login = client.post("/v1/auth/login", {"username": account.username, "password": PASSWORD},
                        content_type="application/json")
    assert login.status_code == 200, login.content
    client.defaults["HTTP_AUTHORIZATION"] = "Bearer " + login.json()["access_token"]
    return client


def post(client, route, body):
    return client.post(route, body, content_type="application/json")


class GatewayStartupTests(SimpleTestCase):
    def test_public_routes_start_without_the_inference_runtime(self):
        # A fresh process matters: this test suite has already imported the real AI service.
        probe = dedent("""
            import json
            import sys
            sys.modules.update(dict.fromkeys(("PIL", "server.__main__", "server.qwen", "server.service")))
            import django
            from django.core.management import call_command
            from django.test import Client

            django.setup()
            call_command("migrate", verbosity=0)
            client = Client()
            print(json.dumps([client.get("/health").json(), client.get("/v1/auth/me").status_code,
                              client.get("/v1/gallery/themes").json()]))
        """)
        with tempfile.TemporaryDirectory() as directory:
            env = os.environ | {"DJANGO_SETTINGS_MODULE": "admin_backend.settings", "AICAMERA_DATA_DIR": directory,
                                "AICAMERA_ALLOWED_HOSTS": "testserver"}
            result = subprocess.run([sys.executable, "-c", probe], cwd=Path(__file__).resolve().parent.parent,
                                    env=env, capture_output=True, timeout=60)
        self.assertEqual(result.returncode, 0, result.stderr.decode(errors="replace"))
        self.assertEqual(json.loads(result.stdout), [{"status": "ok", "model": "qwen3-vl-plus"}, 401, {"items": []}])


class TeamCloudTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.a = Account.objects.create_user("camera-a", password=PASSWORD)
        cls.b = Account.objects.create_user("camera-b", password=PASSWORD)

    def setUp(self):
        self.phone = sign_in(self.a)

    def test_retry_counts_two_http_attempts_and_two_actual_model_calls(self):
        self.phone.defaults["SCRIPT_NAME"] = "/camera"
        data = request(zoom_range=[1, 3], intent="private-photo-note")
        model = Scripted(proposal(), decision())
        with patch("admin_backend.cloud.get_service", return_value=Service(model)):
            first = post(self.phone, PLAN, data)
            repeated = post(self.phone, PLAN, data)
        self.assertEqual([first.status_code, repeated.status_code], [200, 200])
        self.assertEqual(first.json()["plan_id"], repeated.json()["plan_id"])
        rows = list(CloudRequest.objects.order_by("created_at"))
        self.assertEqual(len(rows), 2)
        self.assertEqual([(r.outcome, r.model_calls, r.cache_hit) for r in rows],
                         [("success", 2, False), ("success", 0, True)])
        self.assertEqual(len(model.calls), 2)
        self.assertNotEqual(rows[0].attempt_id, rows[1].attempt_id)
        for row in rows:
            self.assertEqual(row.route, PLAN)
            self.assertEqual((row.account_id, row.session_id, row.request_id, row.revision),
                             (self.a.pk, data["session_id"], data["request_id"], data["revision"]))
            self.assertIsNotNone(row.entered_at)
            self.assertGreaterEqual(row.elapsed_ms, 0)
        metadata = str(list(CloudRequest.objects.values()))
        for private in [data["image_jpeg"], data["intent"], self.phone.defaults["HTTP_AUTHORIZATION"]]:
            self.assertNotIn(private, metadata)

    def test_same_session_and_client_number_are_independent_and_plans_cannot_cross(self):
        other = sign_in(self.b)
        data = request()
        service = Service(Scripted(proposal(), proposal(), {"selected": [{"candidate_id": "P1", "reason": "暖色"}]}))
        with patch("admin_backend.cloud.get_service", return_value=service):
            a = post(self.phone, PLAN, data).json()
            b = post(other, PLAN, data | {"account_id": self.a.pk, "intent": "different"}).json()
            self.assertNotEqual(a["plan_id"], b["plan_id"])
            self.assertEqual((b["session_id"], b["request_id"]), (a["session_id"], a["request_id"]))
            for route in (FILTERS, SELECT):
                denied = post(other, route, frame_request(a) | {"account_id": self.a.pk})
                self.assertEqual((denied.status_code, denied.json()["reason_code"]), (409, "PLAN_STALE"))
            self.assertEqual(post(other, FILTERS, frame_request(b)).status_code, 200)
        # Process restart discards only the in-memory plan.
        with patch("admin_backend.cloud.get_service", return_value=Service(Scripted())):
            self.assertEqual(post(self.phone, FILTERS, frame_request(a)).status_code, 409)
        self.assertEqual(CloudRequest.objects.filter(account=self.b).count(), 4)

    def test_joint_selection_through_http_records_model_result(self):
        cap = {"renderer_version": "android-srgb-matrix-v2", "recipe_version": 2, "filters": [
            {"filter_id": "WARM_LIGHT", "look_id": "warm_soft", "family": "warm",
             "default_strength": .7, "strength_min": .001, "strength_max": 1, "strength_step": .001}]}
        model = Scripted(proposal())
        data = request(selection_strategy="joint", render_capabilities=cap, capture_short_side=2400,
                       zoom_range=[1, 4])
        with patch("admin_backend.cloud.get_service", return_value=Service(model)):
            draft = post(self.phone, PLAN, data).json()
            self.assertEqual(draft["decision"], "compare")
            body = frame_request(draft | {"target_zoom": data["reference_zoom"]})
            rows = body["candidates"]
            for row, crop in zip(rows, draft["candidates"], strict=True):
                row.update(crop_id=crop["candidate_id"], strength=0 if row["filter_id"] == "NATURAL" else .7)
            rows.append(rows[1] | {"crop_id": "c0"})
            body.update(source_sha256=draft["source_sha256"], renderer_version=cap["renderer_version"], recipe_version=2)
            order = blind_order(body["request_id"], [row["crop_id"] + "/" + row["filter_id"] for row in rows])
            winner = next(alias for alias, pair in order.items() if pair == "c0/WARM_LIGHT")
            model.outputs = iter([{"candidate_id": "P99", "reason": "无效"}, {"candidate_id": winner, "reason": "色温协调"}])
            self.assertEqual(post(self.phone, SELECT, body).status_code, 502)
            chosen = post(self.phone, SELECT, body)
            self.assertEqual(chosen.status_code, 200)
            self.assertEqual(chosen.json()["filter_id"], "WARM_LIGHT")
        self.assertEqual(list(CloudRequest.objects.filter(route=SELECT).order_by("pk")
                              .values_list("outcome", "model_calls")), [("failed", 1), ("success", 1)])

    def test_disable_blocks_all_routes_before_cache_then_same_token_resumes(self):
        service = Service(Scripted(proposal()))
        data = request()
        with patch("admin_backend.cloud.get_service", return_value=service):
            plan = post(self.phone, PLAN, data).json()
            Account.objects.filter(pk=self.a.pk).update(cloud_enabled=False)
            for route in (PLAN, FILTERS, SELECT):
                response = post(self.phone, route, data)
                self.assertEqual((response.status_code, response.json()["reason_code"]), (403, "CLOUD_DISABLED"))
            self.assertEqual(CloudRequest.objects.filter(account=self.a, outcome="denied", entered_at=None,
                                                        model_calls=0, cache_hit=False).count(), 3)
            Account.objects.filter(pk=self.a.pk).update(cloud_enabled=True)
            replay = post(self.phone, PLAN, data).json()
            self.assertTrue(replay["metrics"]["cache_hit"])
            self.assertEqual(replay["plan_id"], plan["plan_id"])

    def test_business_degradation_logged_for_http_200(self):
        with patch("admin_backend.cloud.get_service", return_value=Service(Scripted(proposal(), decision("unknown")))):
            result = post(self.phone, PLAN, request(zoom_range=[1, 3]))
        row = CloudRequest.objects.get()
        self.assertEqual((result.status_code, row.outcome, row.reason_code, row.model_calls),
                         (200, "degraded", "INVALID_MODEL_OUTPUT", 2))

    def test_unauthenticated_invalid_missing_provider_and_busy_requests(self):
        self.assertEqual(post(Client(), PLAN, {}).status_code, 401)
        self.assertFalse(CloudRequest.objects.exists())
        with patch.dict(os.environ, {"DASHSCOPE_API_KEY": ""}), patch("admin_backend.cloud._service", None):
            self.assertEqual(post(self.phone, PLAN, request()).status_code, 503)
        self.assertEqual(CloudRequest.objects.get().reason_code, "CLOUD_UNAVAILABLE")
        with patch.dict(sys.modules, {"server.service": None}), patch("admin_backend.cloud._service", None):
            with self.assertLogs("admin_backend.cloud", level="ERROR"):
                response = post(self.phone, PLAN, request())
            self.assertEqual((response.status_code, response.json()["reason_code"]), (503, "CLOUD_UNAVAILABLE"))
        with patch("admin_backend.cloud.get_service") as factory:
            for bad in ({}, request(revision=-1), {"session_id": "only-session"}, []):
                self.assertEqual(post(self.phone, PLAN, bad).status_code, 400)
            self.assertEqual(self.phone.post(PLAN, "[]", content_type="text/plain").status_code, 415)
            self.assertEqual(self.phone.generic("POST", PLAN, b"{}", content_type="application/json",
                                                CONTENT_LENGTH=str(24 * 1024 * 1024 + 1)).status_code, 413)
            with patch("django.http.HttpRequest.read", side_effect=TimeoutError):
                self.assertEqual(post(self.phone, PLAN, request()).status_code, 408)
            with patch("admin_backend.cloud.slots", threading.BoundedSemaphore(0)):
                self.assertEqual(post(self.phone, PLAN, request()).status_code, 503)
            factory.assert_not_called()
        self.assertFalse(CloudRequest.objects.exclude(model_calls=0).exists())
        self.assertFalse(CloudRequest.objects.exclude(entered_at=None).exists())

    def test_database_failure_does_not_repeat_model_and_unknown_counts_stay_unknown(self):
        data = request()
        model = Scripted(proposal())
        with patch("admin_backend.cloud.get_service", return_value=Service(model)):
            with patch.object(CloudRequest.objects, "create", side_effect=OperationalError):
                with self.assertLogs("admin_backend.cloud", level="ERROR"):
                    self.assertEqual(post(self.phone, PLAN, data).status_code, 503)
                self.assertEqual(len(model.calls), 0)
            with patch("django.db.models.query.QuerySet.update", side_effect=OperationalError):
                with self.assertLogs("admin_backend.cloud", level="ERROR") as captured:
                    result = post(self.phone, PLAN, data)
            self.assertEqual(result.status_code, 200)
            row = CloudRequest.objects.get()
            self.assertEqual((row.outcome, row.model_calls), ("pending", None))
            self.assertIn(str(row.attempt_id), captured.output[0])
            self.assertTrue(post(self.phone, PLAN, data).json()["metrics"]["cache_hit"])
            self.assertEqual(len(model.calls), 1)
        with patch("admin_backend.cloud.get_service", return_value=Service(Scripted())):
            with self.assertLogs("admin_backend.cloud", level="ERROR"):
                result = post(self.phone, PLAN, data)
        self.assertEqual(result.status_code, 500)
        self.assertIsNone(CloudRequest.objects.order_by("-pk").first().model_calls)


class TeamAdmissionTests(TransactionTestCase):
    def test_inflight_work_survives_disable_while_new_requests_see_the_latest_state(self):
        account = Account.objects.create_user("camera-concurrency", password=PASSWORD)
        phone = sign_in(account)
        token = phone.defaults["HTTP_AUTHORIZATION"]
        entered, release = threading.Event(), threading.Event()

        class BlockingModel:
            def complete(self, prompt, images):
                entered.set()
                if not release.wait(10):
                    raise AssertionError("timed out waiting for concurrent request")
                return proposal()

        def send_first():
            try:
                worker_phone = Client(HTTP_AUTHORIZATION=token)
                return post(worker_phone, PLAN, request())
            finally:
                connections.close_all()

        with patch("admin_backend.cloud.slots", threading.BoundedSemaphore(1)), \
                patch("admin_backend.cloud.get_service", return_value=Service(BlockingModel())), \
                ThreadPoolExecutor(1) as pool:
            first = pool.submit(send_first)
            try:
                self.assertTrue(entered.wait(10))
                # The pending row is visible to another connection while the model runs.
                self.assertTrue(CloudRequest.objects.filter(outcome="pending", entered_at__isnull=False).exists())
                self.assertEqual(post(phone, PLAN, request()).json()["reason_code"], "BACKEND_BUSY")
                Account.objects.filter(pk=account.pk).update(cloud_enabled=False)
                self.assertEqual(post(phone, PLAN, request()).json()["reason_code"], "CLOUD_DISABLED")
            finally:
                release.set()
            self.assertEqual(first.result(timeout=10).status_code, 200)
        attempts = CloudRequest.objects.order_by("pk").values_list("outcome", "model_calls")
        self.assertEqual(list(attempts), [("success", 1), ("failed", 0), ("denied", 0)])
