"""Compare same-frame Android trials and resolve choices against their actual recipes."""
from dataclasses import dataclass
import hashlib
import json

from PIL import Image

from .recipes import snap_strength
from .validation import (Invalid, ModelError, array, decode_frame, identifier, number,
                         object_value, rectangle, sha256_value, string)


@dataclass(frozen=True)
class FilterContext:
    target_zoom: float
    subject: dict
    capabilities: dict | None
    proposals: list


def blind_order(frame_id, candidate_ids):
    """Stable across retries and independent of client list order and original/filter naming."""
    def sort_key(candidate_id):
        return hashlib.sha256(f"{frame_id}\0{candidate_id}".encode("utf-8")).digest()
    return {f"P{i}": key for i, key in enumerate(sorted(candidate_ids, key=sort_key), 1)}


def frame_metadata(body, context):
    capabilities = context.capabilities
    version = identifier(body.get("renderer_version"), "renderer_version")
    if not capabilities or version != capabilities["renderer_version"]:
        raise Invalid("renderer capability differs from the composition plan")
    if body.get("stable") is not True:
        raise Invalid("filter selection requires a stable source frame")
    zoom = number(body.get("actual_zoom"), "actual_zoom")
    if abs(zoom / context.target_zoom - 1) > .012 + 1e-6:
        raise Invalid("actual zoom does not match the planned zoom")
    return {"source_frame_sha256": sha256_value(body.get("source_frame_sha256"), "source_frame_sha256"),
            "renderer_version": version, "subject_box": rectangle(body.get("subject_box"), "subject_box")}


def trial_fingerprint(item, frame):
    if any(item.get(name) != frame[name] for name in ("source_frame_sha256", "renderer_version")):
        raise Invalid("filter trials must share the same source frame and renderer")
    return sha256_value(item.get("image_sha256"), "image_sha256")


FILTER_PROMPT = """这些图片是同一稳定帧的真实滤镜试片。编号、顺序和颜色强弱都不表示优劣。
围绕用户点选的主体对照画面，检查纹理、色阶、饱和度及高光、阴影过渡。建筑看反光和边缘，树木看叶色与自然层次，人物看肤色。
选出最适合保留或拍摄的一张。如果效果接近，优先选自然、完整、保留纹理的画面，可以保留原色。只有另一张有明确不同且同样合适时，再给第二项。
只返回 JSON 对象，含 selected 数组，每项写真实候选的 candidate_id 和基于画面可见部位的一句 reason。不要给新配方或参数。"""


def resolve(reply, order, by_id):
    try:
        object_value(reply, "filter output")
        decision = reply.get("decision")
        if decision == "uncertain":
            array(reply.get("selected"), "filter selection", 0, 0)
            return [], "FILTER_UNCERTAIN"
        if decision not in (None, "ranked"):
            raise Invalid("unknown filter decision")
        selected = []
        seen = set()
        for item in array(reply.get("selected"), "filter selection", 1, 2):
            item = object_value(item, "filter selection")
            alias = identifier(item.get("candidate_id"), "candidate_id")
            if alias not in order or alias in seen:
                raise Invalid("unknown or duplicate selected ID")
            seen.add(alias)
            recipe = by_id[order[alias]]
            reason = string(item.get("reason"), "reason")
            if not any(existing["filter_id"] == recipe["filter_id"] for existing in selected):
                selected.append({**recipe, "reason": reason})
        return selected, "FILTER_SELECTED"
    except Invalid as exc:
        raise ModelError(f"filter output: {exc}") from exc



def _sample_luma(image):
    # Same encoded-sRGB luma weights as the Android joint proof check. Small-area
    # averages reduce JPEG noise; compare exactly the same cells in each frame.
    size = (min(image.width, 96), min(image.height, 96))
    with image.resize(size, Image.Resampling.BOX) as reduced:
        with reduced.convert("L", (54 / 256, 183 / 256, 19 / 256, 0)) as luma:
            return luma.tobytes()


def clipping_rejections(images, original):
    base = _sample_luma(images[original])
    rejected = {}
    for candidate, image in images.items():
        if candidate == original:
            continue
        after = _sample_luma(image)
        pairs = zip(base, after)
        shadows = highlights = 0
        for before, styled in pairs:
            if before > 5 >= styled and before - styled >= 3:
                shadows += 1
            elif before < 250 <= styled and styled - before >= 3:
                highlights += 1
        # The pre-alignment Android check uses 8% newly clipped luma samples.
        if (shadows + highlights) / len(base) >= .08:
            rejected[candidate] = {"reason": "ADDED_LUMA_CLIPPING",
                                   "shadow_fraction": round(shadows / len(base), 5),
                                   "highlight_fraction": round(highlights / len(base), 5)}
    return rejected


def recommend(body, call, context=None):
    frame_id = identifier(body.get("frame_id"), "frame_id")
    if frame_id == body["reference_frame_id"]:
        raise Invalid("filter selection requires a new stable frame")
    frame = frame_metadata(body, context) if context else None
    allowed = {entry["filter_id"]: entry for entry in context.capabilities["filters"]} if frame else {}
    proposed = {draft["filter_id"] for draft in context.proposals} if frame else set()
    original = None
    by_id = {}
    used_parameters = set()
    pixels = {}
    fingerprints = {}
    dimensions = None
    for item in array(body.get("candidates"), "candidates", 1 if frame else 2, 6):
        item = object_value(item, "candidate")
        candidate_id = identifier(item.get("candidate_id"), "candidate_id")
        filter_id = identifier(item.get("filter_id"), "filter_id")
        strength = number(item.get("strength"), "strength")
        if candidate_id in by_id or not 0 <= strength <= 1 or ((strength == 0) != (filter_id == "NATURAL")):
            raise Invalid("invalid or duplicate filter candidate")
        if frame and filter_id != "NATURAL":
            if filter_id not in proposed or filter_id not in allowed:
                raise Invalid("trial filter was not proposed for this plan")
            if abs(snap_strength(strength, allowed[filter_id]) - strength) > .000005:
                raise Invalid("trial strength does not match declared steps")
        parameters = (filter_id, round(strength, 6))
        if parameters in used_parameters:
            raise Invalid("duplicate filter parameters")
        used_parameters.add(parameters)
        image_sha256 = trial_fingerprint(item, frame) if frame else None
        if image_sha256 is not None:
            if image_sha256 in fingerprints.values():
                raise Invalid("duplicate trial pixels")
            fingerprints[candidate_id] = image_sha256
        image = decode_frame(item.get("image_jpeg"), image_sha256)
        if dimensions is not None and image.size != dimensions:
            raise Invalid("filter candidate dimensions differ")
        dimensions = image.size
        image.thumbnail((896, 896), Image.Resampling.LANCZOS)
        by_id[candidate_id] = {"candidate_id": candidate_id, "filter_id": filter_id, "strength": strength}
        pixels[candidate_id] = image
        if filter_id == "NATURAL":
            original = candidate_id
    if original is None:
        raise Invalid("original NATURAL candidate missing")
    response = {"frame_id": frame_id}
    if frame:
        response.update(renderer_version=frame["renderer_version"], source_frame_sha256=frame["source_frame_sha256"],
                        trial_sha256=fingerprints)
    if frame and frame["renderer_version"] in {"android-srgb-matrix-v2", "android-srgb-looks-v3"}:
        rejected = clipping_rejections(pixels, original)
        if rejected:
            response["rejected_trials"] = rejected
            for candidate in rejected:
                pixels.pop(candidate).close()
    if len(pixels) == 1:
        return {**response, "reason_code": "ORIGINAL_ONLY",
                "selected": [{**by_id[original], "reason": "当前没有其他可比较的试片"}]}

    order = blind_order(frame_id, pixels)
    images = [(f"candidate_id={alias}", pixels[key]) for alias, key in order.items()]
    prompt = FILTER_PROMPT
    if frame:
        subject = context.subject
        metadata = {"subject": subject.get("description"), "intent": subject.get("intent"),
                    "new_frame_subject_box": frame["subject_box"]}
        prompt += "\n本次点选与新帧坐标：" + json.dumps(metadata, ensure_ascii=False)
    reply = call("filter_compare", prompt, images)
    selected, reason_code = resolve(reply, order, by_id)
    if frame:
        response["presentation_order"] = order
    return {**response, "reason_code": reason_code, "selected": selected}
