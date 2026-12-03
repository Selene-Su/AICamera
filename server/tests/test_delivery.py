import base64
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
import hashlib
import io
import os
import threading
import time
import unittest
from urllib.error import HTTPError
from unittest.mock import patch

from PIL import Image

from server.filters import blind_order
from server.qwen import QwenClient
from server.service import Service
from server.tests.test_service import Scripted, assessment, decision, jpeg, photo_request
from server.validation import Invalid, ModelError, StalePlan


CAPABILITY = {"renderer_version": "cpu-lut-v1", "filters": [
    {"filter_id": "WARM_LIGHT", "strength_min": .01, "strength_max": 1, "strength_step": .01}]}


def request(**updates):
    return {**photo_request(), "session_id": "session-1", "request_id": "plan-1", "revision": 1,
            "zoom_range": [1.8, 1.8], "image_width": 160, "image_height": 120,
            "image_orientation": "upright", "mirrored": False, "selection_source": "region",
            "selection_scope": "part", "render_capabilities": CAPABILITY, **updates}


def proposal():
    return {**assessment(), "subject_context": {"description": "左边橙色矩形", "scope": "part",
             "subject_box": [.12, .2, .32, .39], "intent": "保留边角", "required_regions": []},
            "filter_proposals": [{"filter_id": "WARM_LIGHT", "strength": .344, "goal": "保留暖色"},
                                 {"filter_id": "UNSUPPORTED", "strength": .5, "goal": "不可执行"}]}


def frame_request(plan):
    source = hashlib.sha256(b"stable-camera-source").hexdigest()
    version = CAPABILITY["renderer_version"]
    photos = []
    for key, color, name, strength in (("base", "brown", "NATURAL", 0), ("warm", "orange", "WARM_LIGHT", .34),
                                       ("nearby", "red", "WARM_LIGHT", .46)):
        encoded = jpeg(Image.new("RGB", (40, 30), color))
        photos.append({"candidate_id": key, "filter_id": name, "strength": strength, "image_jpeg": encoded,
                       "source_frame_sha256": source, "renderer_version": version,
                       "image_sha256": hashlib.sha256(base64.b64decode(encoded)).hexdigest()})
    return {**{field: plan[field] for field in ("session_id", "revision", "subject_id", "reference_frame_id",
            "geometry_version", "plan_id")}, "request_id": "filter-1", "frame_id": "201",
            "actual_zoom": plan["target_zoom"], "stable": True, "source_frame_sha256": source,
            "subject_box": [.25, .3, .45, .5], "renderer_version": version, "candidates": photos}


class DeliveryTests(unittest.TestCase):
    def test_current_catalog_reaches_planner_and_keeps_subpercent_strength(self):
        entry = {"filter_id": "WARM_LIGHT", "look_id": "warm_soft", "family": "warm", "default_strength": .70,
                 "strength_min": .001, "strength_max": 1, "strength_step": .001}
        capabilities = {"renderer_version": "android-srgb-matrix-v2", "recipe_version": 2, "filters": [entry]}
        client = Scripted(proposal())
        plan = Service(client).run("/v1/composition", request(render_capabilities=capabilities))
        self.assertIn("warm_soft", client.calls[0][0])
        self.assertEqual(plan["filter_proposals"][0]["strength"], .344)

    def test_severe_added_clipping_excludes_styled_trials_before_refine(self):
        version = "android-srgb-matrix-v2"
        service = Service(Scripted(proposal()))
        cap = {**CAPABILITY, "renderer_version": version, "recipe_version": 2}
        plan = service.run("/v1/composition", request(render_capabilities=cap))
        body = frame_request(plan)
        body["renderer_version"] = version
        for trial, level in zip(body["candidates"], (25, 0, 253)):
            encoded = jpeg(Image.new("RGB", (40, 30), (level,) * 3))
            trial.update(image_jpeg=encoded, renderer_version=version,
                         image_sha256=hashlib.sha256(base64.b64decode(encoded)).hexdigest())
        result = service.run("/v1/filters", body)
        self.assertEqual(result["reason_code"], "ORIGINAL_ONLY")
        self.assertEqual(result["metrics"]["calls"], 0)
        self.assertEqual(result["selected"][0]["filter_id"], "NATURAL")
        self.assertEqual(result["rejected_trials"]["warm"]["shadow_fraction"], 1)
        self.assertEqual(result["rejected_trials"]["nearby"]["highlight_fraction"], 1)

    def test_already_dark_or_single_code_value_differences_survive(self):
        from server.filters import clipping_rejections
        with Image.new("RGB", (24, 20), (2, 2, 2)) as night, Image.new("RGB", (24, 20)) as black:
            self.assertFalse(clipping_rejections({"base": night, "variant": black}, "base"))
        with Image.new("RGB", (24, 20), (6, 6, 6)) as dark, Image.new("RGB", (24, 20), (5, 5, 5)) as near:
            self.assertFalse(clipping_rejections({"base": dark, "variant": near}, "base"))

    def test_only_original_skips_comparison_and_preserves_draft_and_anchor(self):
        client = Scripted(proposal())
        data = request()
        plan = Service(client).run("/v1/composition", data)
        self.assertEqual(plan["metrics"]["calls"], 1)
        self.assertEqual(plan["compared_candidate_ids"], [])
        self.assertEqual((plan["decision"], plan["reason_code"], plan["candidate_id"]),
                         ("keep", "DEVICE_LIMITED", "c0"))
        self.assertEqual(plan["target_anchor"], data["anchor"])
        self.assertEqual(plan["target_zoom"], data["reference_zoom"])
        self.assertEqual(plan["filter_proposals"], [{"filter_id": "WARM_LIGHT", "strength": .34, "goal": "保留暖色"}])
        images = client.calls[0][1]
        self.assertEqual(len(images), 3)
        self.assertNotEqual(images[0][1].tobytes(), images[1][1].tobytes())

    def test_new_frame_checks_fingerprints_and_actual_zoom_then_resolves_exact_trial(self):
        order = blind_order("201", ["base", "warm", "nearby"])
        nearby = next(alias for alias, name in order.items() if name == "nearby")
        client = Scripted(proposal(), {"selected": [{"candidate_id": nearby, "strength": .2, "reason": "保留暖色"}]})
        service = Service(client)
        plan = service.run("/v1/composition", request())
        data = frame_request(plan)
        for invalid in ({"actual_zoom": 1.75}, {"stable": False}, {"renderer_version": "wrong"},
                        {"source_frame_sha256": "a" * 64},
                        {"candidates": [data["candidates"][0], data["candidates"][1] | {"image_sha256": "a" * 64}]}):
            with self.subTest(invalid=invalid), self.assertRaises(Invalid) as error:
                service.run("/v1/filters", data | invalid)
            self.assertEqual(error.exception.metrics["calls"], 0)
        reply = service.run("/v1/filters", data)
        self.assertEqual(reply["metrics"]["calls"], 1)
        self.assertEqual(reply["presentation_order"], order)
        self.assertEqual(reply["selected"], [{"candidate_id": "nearby", "filter_id": "WARM_LIGHT",
                                             "strength": .46, "reason": "保留暖色"}])
        self.assertIn("左边橙色矩形", client.calls[-1][0])
        self.assertIn("[0.25, 0.3, 0.45, 0.5]", client.calls[-1][0])
        self.assertEqual(reply["renderer_version"], data["renderer_version"])
        self.assertEqual(reply["frame_id"], data["frame_id"])

    def test_malformed_model_choice_degrades_and_never_mints_a_usable_plan(self):
        service = Service(Scripted(proposal(), decision("unknown")))
        plan = service.run("/v1/composition", request(zoom_range=[1, 3]))
        self.assertEqual(plan["metrics"]["calls"], 2)
        self.assertEqual((plan["decision"], plan["reason_code"], plan["crop_rect"]),
                         ("keep", "INVALID_MODEL_OUTPUT", [0, 0, 1, 1]))
        self.assertEqual(plan["filter_proposals"], [])
        with self.assertRaises(StalePlan):
            service.run("/v1/filters", frame_request(plan))

    def test_filter_model_error_and_missing_plan_have_distinct_recovery(self):
        client = Scripted(proposal(), {"selected": [{"candidate_id": "P999", "reason": "不存在"}]})
        service = Service(client)
        plan = service.run("/v1/composition", request())
        data = frame_request(plan)
        reply = service.run("/v1/filters", data)
        self.assertEqual(reply["reason_code"], "INVALID_MODEL_OUTPUT")
        self.assertEqual(reply["selected"], [])
        self.assertEqual(reply["metrics"]["calls"], 1)
        with self.assertRaises(StalePlan) as error:
            Service(Scripted()).run("/v1/filters", data)
        self.assertEqual(error.exception.reason_code, "PLAN_STALE")

    def test_duplicate_request_reuses_completed_result_and_disallows_changed_payload(self):
        service = Service(Scripted(proposal()))
        data = request()
        first = service.run("/v1/composition", data)
        repeated = service.run("/v1/composition", data)
        self.assertEqual(repeated["plan_id"], first["plan_id"])
        self.assertTrue(repeated["metrics"]["cache_hit"])
        self.assertEqual(repeated["metrics"]["calls"], 0)
        with self.assertRaises(Invalid):
            service.run("/v1/composition", data | {"anchor": [.22, .26]})
        with self.assertRaises(Invalid):
            service.run("/v1/composition", data | {"revision": 2})
        self.assertEqual(service.run("/v1/composition", data)["plan_id"], first["plan_id"])

    def test_slow_old_request_cannot_register_a_plan_after_new_revision(self):
        entered = threading.Event()
        release = threading.Event()

        class Delayed:
            def complete(self, prompt, _):
                if "slow-target" in prompt:
                    entered.set()
                    if not release.wait(2):
                        raise AssertionError("test failed to release planner")
                return proposal()

        service = Service(Delayed())
        with ThreadPoolExecutor(2) as pool:
            old = pool.submit(service.run, "/v1/composition", request(subject_label="slow-target"))
            try:
                self.assertTrue(entered.wait(2))
                with self.assertRaises(Invalid):
                    service.run("/v1/composition", request(revision=2, request_id="broken", image_width=1))
                new = service.run("/v1/composition", request(revision=2, request_id="plan-2"))
            finally:
                release.set()
            with self.assertRaises(StalePlan) as error:
                old.result(timeout=2)
        self.assertEqual(error.exception.reason_code, "REQUEST_SUPERSEDED")
        self.assertEqual(new["revision"], 2)
        self.assertEqual(service.run("/v1/composition", request(revision=2, request_id="plan-2"))["plan_id"],
                         new["plan_id"])

    def test_composition_cache_cannot_return_an_evicted_plan(self):
        service = Service(Scripted(proposal()))
        data = request()
        first = service.run("/v1/composition", data)
        service._plans.pop(first["plan_id"])
        with self.assertRaises(StalePlan) as error:
            service.run("/v1/composition", data)
        self.assertEqual(error.exception.reason_code, "PLAN_STALE")

    def test_filter_result_cannot_commit_after_its_plan_expires(self):
        entered = threading.Event()
        release = threading.Event()

        class Delayed:
            def complete(self, prompt, _):
                if "同一稳定帧" not in prompt:
                    return proposal()
                entered.set()
                if not release.wait(2):
                    raise AssertionError("test failed to release filter comparison")
                return {"selected": [{"candidate_id": "P1", "reason": "保留纹理"}]}

        service = Service(Delayed())
        plan = service.run("/v1/composition", request())
        with ThreadPoolExecutor(1) as pool:
            pending = pool.submit(service.run, "/v1/filters", frame_request(plan))
            try:
                self.assertTrue(entered.wait(2))
                with service._state:
                    service._plans[plan["plan_id"]] = replace(service._plans[plan["plan_id"]], expires=0)
            finally:
                release.set()
            with self.assertRaises(StalePlan) as error:
                pending.result(timeout=2)
        self.assertEqual(error.exception.reason_code, "PLAN_STALE")

    def test_total_budget_rejects_model_response_that_arrives_late(self):
        class Slow:
            def complete(self, *_):
                time.sleep(.12)
                return proposal()

        plan = Service(Slow(), composition_timeout=.09).run("/v1/composition", request())
        self.assertEqual(plan["reason_code"], "UPSTREAM_TIMEOUT")
        self.assertEqual(plan["metrics"]["calls"], 1)

    def test_upstream_rate_limit_is_classified_for_recovery(self):
        with patch.dict(os.environ, {"DASHSCOPE_API_KEY": "test-only"}):
            client = QwenClient()
        provider_error = HTTPError(client.url, 429, "rate limit", {}, io.BytesIO(b'{"error":{"code":"limit"}}'))
        with patch("urllib.request.urlopen", side_effect=provider_error):
            plan = Service(client).run("/v1/composition", request())
        self.assertEqual(plan["reason_code"], "UPSTREAM_RATE_LIMITED")
        self.assertEqual(plan["metrics"]["calls"], 1)

    def test_provider_auth_failure_reaches_phone_without_copying_provider_message(self):
        with patch.dict(os.environ, {"DASHSCOPE_API_KEY": "test-only"}):
            client = QwenClient()
        denied = HTTPError(client.url, 403, "forbidden", {}, io.BytesIO(b'{"error":{"message":"private"}}'))
        with patch("urllib.request.urlopen", side_effect=denied):
            plan = Service(client).run("/v1/composition", request())
        self.assertEqual(plan["reason_code"], "UPSTREAM_UNAVAILABLE")
        self.assertIn("权限", plan["reason"])
        self.assertNotIn("private", plan["reason"])


if __name__ == "__main__":
    unittest.main()
