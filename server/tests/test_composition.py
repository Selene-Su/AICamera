import json
import unittest

from server.composition import Reference, covers, parse_assessment, plan
from server.tests.test_service import assessment, decision, photo_request
from server.validation import Invalid, ModelError


def selected_region():
    return photo_request() | {
        "selection_source": "region",
        "selection_scope": "part",
        "image_width": 160,
        "image_height": 120,
        "image_orientation": "upright",
        "mirrored": False,
        "render_capabilities": {
            "renderer_version": "cpu-lut-v1",
            "filters": [{"filter_id": "MUTED_NATURAL", "strength_min": .01,
                         "strength_max": 1, "strength_step": .01}],
        },
    }


def identified(box=None):
    return assessment() | {
        "subject_context": {"description": "左上角橙色物体", "scope": "part",
                            "subject_box": box or [.1, .19, .33, .4], "intent": "突出暖色纹理"},
        "filter_proposals": [{"filter_id": "MUTED_NATURAL", "strength": .37, "goal": "保留暖色纹理"}],
    }


class CompositionDeliveryTests(unittest.TestCase):
    def test_animal_labels_use_object_geometry(self):
        for label in ("animal", "pet"):
            with self.subTest(label=label):
                response = assessment(shot=label) | {"subject_kind": label}
                parsed = parse_assessment(response)
                self.assertEqual(parsed["subject_kind"], "object")
                self.assertEqual(parsed["proposals"][0]["shot_type"], "object")
                self.assertEqual(parsed["proposals"][0]["crop_rect"], response["proposals"][0]["crop_rect"])
        with self.assertRaises(ModelError):
            parse_assessment(assessment() | {"subject_kind": "unknown"})

    def test_long_subject_description_does_not_discard_valid_geometry(self):
        proposed = identified()
        description = "The warm object occupies the upper left and has a textured surface. " * 8
        proposed["subject_context"]["description"] = description
        result = plan(selected_region(), lambda stage, *_: proposed if stage == "composition_propose" else decision())
        self.assertEqual(result["reason_code"], "CANDIDATE_SELECTED")
        self.assertEqual(result["subject_context"]["description"], description[:240].strip())

    def test_region_locator_and_candidate_relative_subject_geometry(self):
        body = selected_region() | {"intent": "保留背景轮廓"}

        def call(stage, prompt, images):
            if stage == "composition_propose":
                self.assertEqual(len(images), 3)
                clean = images[0][1]
                locator = images[1][1]
                self.assertEqual(clean.size, locator.size)
                self.assertNotEqual(clean.tobytes(), locator.tobytes())
                return identified()
            self.assertEqual(stage, "composition_compare")
            metadata = json.loads(prompt.split("元数据：", 1)[1])
            self.assertEqual(metadata["subject_context"]["intent"], "保留背景轮廓")
            self.assertEqual(metadata["subject_context"]["intent_source"], "user")
            ids = [entry["candidate_id"] for entry in metadata["candidates"]]
            self.assertEqual(ids, [label.split(" ")[-1] for label, _ in images])
            original, chosen = metadata["candidates"][:2]
            self.assertEqual(original["subject_box_in_candidate"], body["subject_box"])
            self.assertEqual(chosen["subject_visible_fraction"], 1)
            self.assertNotEqual(chosen["anchor_in_candidate"], body["anchor"])
            return decision() | {"filter_proposals": []}

        result = plan(body, call)
        self.assertEqual(result["filter_proposals"], [])
        l, t, r, b = result["crop_rect"]
        x, y = body["anchor"]
        self.assertEqual(result["target_anchor"], [(x - l) / (r - l), (y - t) / (b - t)])
        self.assertEqual(result["target_zoom"], body["reference_zoom"] / (r - l))
        self.assertTrue(all(len(candidate["pixel_sha256"]) == 64 for candidate in result["candidates"]))

    def test_disjoint_subject_rejects_automatic_framing(self):
        def call(stage, prompt, images):
            self.assertEqual(stage, "composition_propose")
            return identified([.65, .65, .97, .97])

        result = plan(selected_region(), call)
        self.assertEqual(result["reason_code"], "SUBJECT_UNCERTAIN")
        self.assertIsNone(result["crop_rect"])
        self.assertIsNone(result["target_anchor"])
        self.assertEqual(result["filter_proposals"], [])

    def test_model_full_frame_requirement_does_not_block_legal_search(self):
        body = selected_region() | {"required_regions": [[.15, .21, .25, .38]]}
        proposed = identified()
        proposed["subject_context"]["required_regions"] = [[0, 0, 1, 1]]
        proposed["proposals"][0]["required_regions"] = [[0, 0, 1, 1]]

        def call(stage, prompt, images):
            return proposed if stage == "composition_propose" else decision()

        result = plan(body, call)
        self.assertTrue(any(row.get("reason") == "MODEL_REGION_IS_WHOLE_FRAME"
                            for row in result["candidate_audit"]))
        self.assertEqual(len(result["subject_context"]["protected_regions"]), 1)
        for candidate in result["candidates"]:
            self.assertTrue(covers(candidate["crop_rect"], body["subject_box"]))
            self.assertTrue(covers(candidate["crop_rect"], body["required_regions"][0]))
        self.assertGreaterEqual(len({round(c["crop_rect"][2] - c["crop_rect"][0], 2)
                                     for c in result["candidates"]}), 3)

    def test_upright_frame_metadata_must_match_uploaded_pixels(self):
        body = selected_region()
        for malformed in ({"image_width": 120}, {"mirrored": 0}, {"image_orientation": "rotated"}):
            with self.subTest(malformed=malformed), self.assertRaises(Invalid):
                Reference.read(body | malformed)
