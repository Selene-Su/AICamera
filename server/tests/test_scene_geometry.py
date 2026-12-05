import json
import unittest
from unittest.mock import patch

from PIL import Image, ImageOps

from server.composition import Reference, covers, crop_preview, make_candidates, parse_assessment, plan
from server.scene_geometry import propose
from server.service import Service, fingerprint
from server.tests.test_service import Scripted, assessment, decision, jpeg, photo_request
from server.validation import Invalid


GEOMETRY = {"geometry_type": "horizontal_structure", "confidence": .9, "evidence": {"support": .95}}
RECT = [.13, .19, .80, .86]


def reference_body():
    with Image.new("RGB", (1280, 960), "#9cc3dc") as scene:
        scene.paste("#596e52", (0, 450, 1280, 960))
        scene.paste("#934338", (340, 300, 570, 450))
        encoded = jpeg(scene)
    return photo_request() | {
        "image_jpeg": encoded, "subject_box": [.27, .31, .44, .47], "anchor": [.35, .39],
        "reference_zoom": 1.6, "zoom_range": [.6, 4.0],
        "image_width": 1280, "image_height": 960, "image_orientation": "upright", "mirrored": False,
    }


def proposals(*rects):
    return assessment() | {"proposals": [{"crop_rect": box, "shot_type": "object", "required_regions": []}
                                         for box in rects]}


class SceneGeometryTests(unittest.TestCase):
    def test_capture_pixel_budget_applies_to_model_and_program_at_nonunit_zoom(self):
        body = reference_body() | {"capture_short_side": 960}
        ref = Reference.read(body)
        checked = []
        crops = make_candidates(ref, parse_assessment(proposals([.2, .2, .55, .55])), checked)
        self.assertGreater(len(crops), 1)
        self.assertTrue(any(r.get("reason") == "PIXEL_BUDGET" for r in checked))
        for item in crops:
            left, _, right, _ = item["crop_rect"]
            self.assertGreaterEqual((right - left)*960/1.6 + 1e-6, 480)
        self.assertEqual(make_candidates(Reference.read(body | {"capture_short_side": 320}),
                                         parse_assessment(proposals())), [crops[0]])
        with self.assertRaises(Invalid):
            Reference.read(body | {"capture_short_side": -1})

    def test_replaces_only_last_program_when_full_and_compares_real_pixels(self):
        body = reference_body()
        raw = proposals([.16, .13, .56, .53], [.05, .12, .59, .66], [.09, .05, .89, .85])
        baseline = make_candidates(Reference.read(body), parse_assessment(raw))
        self.assertEqual(len(baseline), 6)
        self.assertEqual(baseline[-1]["source"], "program")
        stages = []

        def call(stage, prompt, images):
            stages.append(stage)
            if stage == "composition_propose":
                return raw
            key = baseline[-1]["candidate_id"]
            metadata = json.loads(prompt.split("元数据：", 1)[1])
            self.assertEqual(metadata["subject_context"]["subject_box"], body["subject_box"])
            self.assertEqual(metadata["candidates"][-1]["candidate_id"], key)
            self.assertEqual(metadata["candidates"][-1]["subject_visible_fraction"], 1)
            self.assertEqual(images[-1][0], f"候选 {key}")
            self.assertEqual(images[-1][1].tobytes(), crop_preview(Reference.read(body).image, RECT).tobytes())
            return decision(key)

        with patch("server.composition.propose", return_value=(RECT, GEOMETRY)):
            result = plan(body, call, geometry_enabled=True)
        self.assertEqual(stages, ["composition_propose", "composition_compare"])
        self.assertEqual([{k: v for k, v in c.items() if k != "pixel_sha256"} for c in result["candidates"][:-1]],
                         baseline[:-1])
        self.assertEqual(result["candidates"][-1]["source"], "scene_geometry")
        self.assertEqual(result["candidate_audit"][-1]["replaced_candidate"], baseline[-1])
        self.assertEqual(result["candidate_audit"][-1]["reason"], "REPLACED_PROGRAM")
        self.assertAlmostEqual(result["target_zoom"], 1.6 / (RECT[2] - RECT[0]))
        self.assertTrue(covers(result["crop_rect"], body["subject_box"]))

    def test_disabled_duplicate_and_edge_keep_baseline(self):
        body = reference_body()
        primary = [.11, .11, .70, .70]
        prepared = parse_assessment(proposals(primary))
        ref = Reference.read(body)
        with patch("server.composition.propose") as detect:
            baseline = make_candidates(ref, prepared)
            detect.assert_not_called()
        for rect, reason in ((baseline[1]["crop_rect"], "DUPLICATE"),
                             ([.27, .19, .93, .85], "SUBJECT_MARGIN"),
                             ([.28, .19, .94, .85], "PROTECTED_REGION"),
                             ([.15, .18, .67, .75], "CROP_GEOMETRY")):
            with self.subTest(reason=reason), patch("server.composition.propose", return_value=(rect, GEOMETRY)):
                audit = []
                self.assertEqual(make_candidates(ref, prepared, audit, geometry_enabled=True), baseline)
                self.assertEqual(audit[-1]["reason"], reason)

    def test_fixed_zoom_and_small_images_are_not_probed(self):
        prepared = parse_assessment(proposals())
        for body, reason in ((reference_body() | {"zoom_range": [1.6, 1.6]}, "NO_CROP_SLACK"),
                             (photo_request(), "CROP_RESOLUTION")):
            with self.subTest(reason=reason), patch("server.composition.propose") as detect:
                ref = Reference.read(body)
                audit = []
                self.assertEqual(make_candidates(ref, prepared, audit, geometry_enabled=True),
                                 make_candidates(ref, prepared))
                detect.assert_not_called()
                self.assertEqual(audit[-1]["reason"], reason)

    def test_reference_pixels_and_mirrored_coordinates_produce_mirrored_geometry(self):
        body = reference_body()
        ref = Reference.read(body)
        with ImageOps.mirror(ref.image) as mirrored:
            mirrored_image = jpeg(mirrored)
        l, t, r, b = ref.subject
        opposite = Reference.read(body | {"image_jpeg": mirrored_image, "subject_box": [1-r, t, 1-l, b],
                                          "anchor": [1-ref.anchor[0], ref.anchor[1]], "mirrored": True})
        accepted = []
        for frame in (ref, opposite):
            audit = []
            candidates = make_candidates(frame, parse_assessment(proposals()), audit, geometry_enabled=True)
            geometry = next((c for c in candidates if c.get("source") == "scene_geometry"), None)
            self.assertIsNotNone(geometry, audit[-1])
            self.assertTrue(covers(geometry["crop_rect"], frame.subject))
            self.assertIn("evidence", geometry)
            accepted.append(geometry["crop_rect"])
        l, t, r, b = accepted[0]
        self.assertEqual([round(v, 4) for v in accepted[1]], [round(v, 4) for v in (1-r, t, 1-l, b)])

    def test_repeated_stripes_and_flat_images_have_no_scene_boundary(self):
        subject = [.28, .31, .44, .47]
        with Image.new("RGB", (960, 720), "#7a7a7a") as scene:
            rect, audit = propose(scene, subject, subject, .5)
            self.assertIsNone(rect)
            self.assertEqual(audit["reason"], "NO_COHERENT_HORIZONTAL_BOUNDARY")
            scene.paste("#242424", (0, 240, 960, 475))
            rect, audit = propose(scene, subject, subject, .5)
            self.assertIsNone(rect)
            self.assertEqual(audit["reason"], "AMBIGUOUS_HORIZONTAL_BOUNDARY")

    def test_flag_is_part_of_composition_cache_identity(self):
        route = "/v1/composition"
        body = reference_body() | {"session_id": "geom-run", "request_id": "paired", "revision": 1}
        self.assertNotEqual(fingerprint(route, body), fingerprint(route, body, geometry_enabled=True))
        self.assertEqual(fingerprint("/v1/filters", body), fingerprint("/v1/filters", body, geometry_enabled=True))
        service = Service(Scripted(proposals(), decision()))
        initial = service.run(route, body)
        self.assertEqual(service.run(route, body)["plan_id"], initial["plan_id"])
        # Configuration is per process. A preserved request record may never serve the other arm.
        service._geometry_enabled = True
        with self.assertRaisesRegex(Invalid, "different payload"):
            service.run(route, body)


if __name__ == "__main__":
    unittest.main()
