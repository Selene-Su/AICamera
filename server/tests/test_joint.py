import unittest
from server.filters import blind_order
from server.service import Service
from server.tests.test_delivery import frame_request, proposal, request
from server.tests.test_service import Scripted
from server.validation import Invalid, ModelError, StalePlan


class JointTests(unittest.TestCase):
    def setUp(self):
        self.client = Scripted(proposal())
        self.service = Service(self.client)
        cap = {"renderer_version": "android-srgb-matrix-v2", "recipe_version": 2, "filters": [
            {"filter_id": "WARM_LIGHT", "look_id": "warm_soft", "family": "warm", "default_strength": .7,
             "strength_min": .001, "strength_max": 1, "strength_step": .001}]}
        self.data = request(selection_strategy="joint", render_capabilities=cap,
                            capture_short_side=2400, zoom_range=[1, 4])
        self.draft = self.service.run("/v1/composition", self.data)
        self.assertEqual("compare", self.draft["decision"])
        self.assertEqual(3, len(self.draft["candidates"]))
        self.assertNotIn("target_zoom", self.draft)
        self.select = frame_request(self.draft | {"target_zoom": self.data["reference_zoom"]})
        rows = self.select["candidates"]
        for row, crop in zip(rows, self.draft["candidates"], strict=True):
            row["crop_id"] = crop["candidate_id"]
            row["strength"] = 0 if row["filter_id"] == "NATURAL" else .7
        rows.append(rows[1] | {"crop_id": "c0"})
        self.select.update(source_sha256=self.draft["source_sha256"], renderer_version=cap["renderer_version"], recipe_version=2)
        self.order = blind_order(self.select["request_id"], [r["crop_id"] + "/" + r["filter_id"] for r in rows])

    def test_c0_with_look_keeps_view_and_resolves_uploaded_alias(self):
        alias = next(k for k, v in self.order.items() if v == "c0/WARM_LIGHT")
        self.client.outputs = iter([{"candidate_id": alias, "reason": "杯身的暖色层次清楚"}])
        answer = self.service.run("/v1/composition/select", self.select)
        self.assertEqual(("keep", "WARM_LIGHT", self.data["reference_zoom"], self.data["anchor"]),
                         (answer["decision"], answer["filter_id"], answer["target_zoom"], answer["target_anchor"]))
        self.assertNotEqual(self.draft["plan_id"], answer["plan_id"])
        self.assertTrue(self.service.run("/v1/composition/select", self.select)["metrics"]["cache_hit"])

    def test_unknown_alias_missing_coverage_and_stale_sources(self):
        path = "/v1/composition/select"
        for updates in ({"recipe_version": 1}, {"source_sha256": "a"*64}, {"candidates": self.select["candidates"][:1]}):
            with self.assertRaises(Invalid):
                self.service.run(path, self.select | updates)
        with self.assertRaises(StalePlan):
            self.service.run("/v1/filters", frame_request(self.draft | {"target_zoom": self.data["reference_zoom"]}))
        self.client.outputs = iter([{"candidate_id": "P99", "reason": "未曾发送"}, proposal()])
        with self.assertRaises(ModelError):
            self.service.run(path, self.select)
        self.service.run("/v1/composition", self.data | {"revision": 2, "request_id": "new"})
        with self.assertRaises(StalePlan):
            self.service.run(path, self.select)
