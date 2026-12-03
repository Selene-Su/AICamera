import base64
import io
import json
import os
import threading
import unittest
from urllib import error, request
from unittest.mock import patch

from PIL import Image

from server.__main__ import Handler, ThreadingHTTPServer
from server.composition import Reference, covers, crop_preview, make_candidates, parse_assessment
from server.filters import blind_order
from server.qwen import QwenClient
from server.service import Service
from server.validation import Invalid, ModelError, StalePlan


def jpeg(image):
    output = io.BytesIO()
    image.save(output, "JPEG")
    return base64.b64encode(output.getvalue()).decode("ascii")


def photo_request():
    image = Image.new("RGB", (160, 120), "black")
    image.paste("orange", (0, 0, 60, 50))
    return {"subject_id": "track_1", "reference_frame_id": "101", "geometry_version": "p1",
            "photo_aspect": 4/3, "zoom_range": [0.6, 6], "reference_zoom": 1.8,
            "subject_box": [.12, .2, .32, .39], "anchor": [.21, .27], "image_jpeg": jpeg(image)}


def assessment(rect=None, shot="object"):
    return {"decision": "refine", "subject_kind": "object", "head_box": None,
            "scene": "暖色主体与暗处背景", "proposals": [
                {"shot_type": shot, "crop_rect": rect or [.05, .1, .55, .65], "required_regions": []}]}


def decision(candidate_id="c1", action="refine"):
    return {"decision": action, "candidate_id": candidate_id, "reason": "保留主体与前景的联系"}


class Scripted:
    def __init__(self, *outputs):
        self.outputs = iter(outputs)
        self.calls = []

    def complete(self, prompt, images):
        self.calls.append((prompt, images))
        return next(self.outputs)


def filters_for(body, plan_id):
    natural = {"candidate_id": "base", "filter_id": "NATURAL", "strength": 0,
               "image_jpeg": body["image_jpeg"]}
    warm = {"candidate_id": "warm", "filter_id": "WARM_LIGHT", "strength": .7,
            "image_jpeg": jpeg(Image.new("RGB", (160, 120), "orange"))}
    return {**{k: body[k] for k in ("subject_id", "geometry_version", "reference_frame_id")},
            "plan_id": plan_id, "frame_id": "204", "candidates": [natural, warm]}


class CompositionTests(unittest.TestCase):
    def test_off_center_and_non_one_zoom_use_same_real_crop(self):
        client = Scripted(assessment(), decision())
        body = photo_request()
        result = Service(client).run("/v1/composition", body)
        l, t, r, b = result["crop_rect"]
        self.assertAlmostEqual(r - l, b - t)
        self.assertNotEqual(result["center"], [.5, .5])
        self.assertNotEqual(result["center"], body["anchor"])
        self.assertEqual(result["center"], [(r+l)/2, (t+b)/2])
        self.assertAlmostEqual(result["target_zoom"], 1.8/(r-l))
        self.assertEqual(result["metrics"]["calls"], 2)
        ref = Reference.read(body)
        inspected = client.calls[1][1][1][1]
        self.assertEqual(inspected.tobytes(), crop_preview(ref.image, result["crop_rect"]).tobytes())
        self.assertNotEqual(inspected.tobytes(), client.calls[1][1][0][1].tobytes())

    def test_unreachable_crop_has_replacement_geometry(self):
        body = photo_request()
        body["zoom_range"][1] = 2.5
        ref = Reference.read(body)
        candidates = make_candidates(ref, parse_assessment(assessment()))
        self.assertGreater(len(candidates), 1)
        for candidate in candidates:
            l, t, r, b = candidate["crop_rect"]
            self.assertAlmostEqual(r-l, b-t)
            self.assertLessEqual(ref.zoom/(r-l), 2.5 + 1e-6)
            self.assertTrue(covers([l,t,r,b], ref.subject))

    def test_half_body_can_exclude_legs_but_protects_head_and_anchor(self):
        body = photo_request() | {"subject_box": [.16,.14,.48,.96]}
        ref = Reference.read(body)
        proposal = assessment([.02,.02,.67,.67], "half_body")
        proposal.update(subject_kind="person", head_box=[.25,.14,.4,.25])
        proposal["proposals"][0]["required_regions"] = [[.15,.27,.46,.57]]
        self.assertGreater(len(make_candidates(ref, parse_assessment(proposal))), 1)
        proposal["proposals"][0]["shot_type"] = "full_body"
        full = make_candidates(ref, parse_assessment(proposal))
        self.assertTrue(all(covers(c["crop_rect"], ref.subject) for c in full))
        proposal["proposals"][0]["shot_type"] = "half_body"
        proposal["head_box"] = [.12,.82,.48,.93]
        self.assertTrue(all(covers(c["crop_rect"], proposal["head_box"])
                            for c in make_candidates(ref, parse_assessment(proposal))))
        ref.anchor = [.9,.94]
        self.assertTrue(all(covers(c["crop_rect"], [.9,.94,.9,.94])
                            for c in make_candidates(ref, parse_assessment(proposal))))

    def test_user_required_regions_and_limit(self):
        ref = Reference.read(photo_request() | {"required_regions": [[.81,.15,.94,.5]]})
        proposal = assessment()
        proposal["proposals"] *= 3
        candidates = make_candidates(ref, parse_assessment(proposal))
        self.assertTrue(all(covers(c["crop_rect"], ref.required[0]) for c in candidates))
        self.assertLessEqual(len(candidates), 6)
        self.assertEqual(len({tuple(c["crop_rect"]) for c in candidates}), len(candidates))

    def test_original_and_reframe(self):
        for result in (decision("c0", "keep"), decision(None, "need_reframe")):
            data = Service(Scripted(assessment(), result)).run("/v1/composition", photo_request())
            if data["decision"] == "keep":
                self.assertEqual(data["target_zoom"], 1.8)
                self.assertEqual(data["crop_rect"], [0,0,1,1])
            else:
                self.assertIsNone(data["crop_rect"])
                self.assertIsNone(data["target_zoom"])

    def test_invalid_input_and_provider_choices(self):
        for fields in ({"zoom_range":[.5,1.5]}, {"photo_aspect":.75}, {"anchor":[False,.5]},
                       {"subject_box":[0,0,2,2]}, {"image_jpeg":"invalid"}):
            service = Service(Scripted())
            with self.assertRaises(Invalid) as exc:
                service.run("/v1/composition", photo_request() | fields)
            self.assertEqual(exc.exception.metrics["calls"], 0)
        for chosen in (decision("extra"), decision("c0", "refine"), decision(None, "keep")):
            with self.assertRaises(ModelError) as exc:
                Service(Scripted(assessment(), chosen)).run("/v1/composition", photo_request())
            self.assertEqual(exc.exception.metrics["calls"], 2)


class FilterTests(unittest.TestCase):
    def test_blind_order_is_repeatable_without_original_name_or_position(self):
        self.assertEqual(blind_order("204", ["warm", "base"]), {"P1": "base", "P2": "warm"})
        self.assertEqual(blind_order("205", ["base", "warm"]), {"P1": "warm", "P2": "base"})

    def test_recipe_resolved_from_submitted_pixels_and_not_model_parameters(self):
        reply = {"selected": [{"candidate_id":"P2", "strength": 14, "filter_id":"other", "reason":"色温协调"},
                              {"candidate_id":"P1", "reason":"画面高光自然"}]}
        client = Scripted(assessment(), decision(), reply)
        service = Service(client)
        body = photo_request()
        plan = service.run("/v1/composition", body)
        result = service.run("/v1/filters", filters_for(body, plan["plan_id"]))
        self.assertEqual(result["metrics"]["calls"], 1)
        self.assertEqual(result["selected"][0]["strength"], .7)
        self.assertEqual(result["selected"][0]["filter_id"], "WARM_LIGHT")
        self.assertEqual(result["selected"][1]["filter_id"], "NATURAL")
        self.assertEqual(len(client.calls), 3)
        prompt, photos = client.calls[-1]
        self.assertNotIn("原图", prompt)
        self.assertEqual([label for label, _ in photos], ["candidate_id=P1", "candidate_id=P2"])

    def test_stale_binding_and_reference_frame_refused_before_model(self):
        service = Service(Scripted(assessment(), decision()))
        body = photo_request()
        plan = service.run("/v1/composition", body)
        req = filters_for(body, plan["plan_id"])
        for field in ("plan_id","subject_id","geometry_version","reference_frame_id"):
            with self.assertRaises(StalePlan):
                service.run("/v1/filters", req | {field: "changed"})
        with self.assertRaises(Invalid):
            service.run("/v1/filters", req | {"frame_id":body["reference_frame_id"]})

    def test_filter_id_and_size_checked(self):
        for selection in ("missing", "warm"):
            service = Service(Scripted(assessment(),decision(),{"selected":[{"candidate_id":selection,"reason":"why"}]}))
            body = photo_request()
            req = filters_for(body, service.run("/v1/composition", body)["plan_id"])
            if selection == "warm":
                req["candidates"][1]["image_jpeg"] = jpeg(Image.new("RGB", (16,11)))
            with self.assertRaises(ModelError if selection == "missing" else Invalid):
                service.run("/v1/filters", req)


class HttpTests(unittest.TestCase):
    def test_http_real_encoding_and_explicit_validation(self):
        with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as httpd:
            httpd.service = Service(Scripted(assessment(), decision(), {"selected":[{"candidate_id":"P1","reason":"自然"}]}))
            thread = threading.Thread(target=httpd.serve_forever, daemon=True)
            thread.start()
            url = f"http://127.0.0.1:{httpd.server_port}"
            def post(path, value):
                req = request.Request(url+path, data=json.dumps(value).encode(),
                                      headers={"Content-Type":"application/json"})
                with request.urlopen(req) as response:
                    return json.load(response)
            try:
                body = photo_request()
                plan = post("/v1/composition", body)
                result = post("/v1/filters", filters_for(body, plan["plan_id"]))
                self.assertEqual(result["subject_id"], body["subject_id"])
                self.assertEqual(result["selected"][0]["strength"], 0)
                with self.assertRaises(error.HTTPError) as exc:
                    post("/v1/filters", filters_for(body, "old"))
                self.assertEqual(exc.exception.code, 409)
                exc.exception.close()
            finally:
                httpd.shutdown()
                thread.join()

    def test_provider_transport_and_payload(self):
        success = {"choices":[{"finish_reason":"stop","message":{"content":'{"decision":"keep"}'}}]}
        with patch.dict(os.environ, {"DASHSCOPE_API_KEY":"test-only"}):
            client = QwenClient()
        with patch("urllib.request.urlopen", return_value=io.BytesIO(json.dumps(success).encode())) as transport:
            self.assertEqual(client.complete("JSON", [("ref",Image.new("RGB",(16,12)))]), {"decision":"keep"})
        body = json.loads(transport.call_args.args[0].data)
        self.assertEqual(body["model"], "qwen3-vl-plus")
        self.assertFalse(body["enable_thinking"])
        self.assertEqual(body["response_format"], {"type":"json_object"})
        self.assertTrue(body["messages"][0]["content"][-1]["image_url"]["url"].startswith("data:image/jpeg;base64,"))


if __name__ == "__main__":
    unittest.main()
