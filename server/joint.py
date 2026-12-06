"""Bounded selection of combined crop and look proofs rendered by Android."""
import json

from . import composition, filters
from .validation import Invalid, ModelError, array, decode_frame, identifier, number, object_value, sha256_value, string

SELECT_PROMPT = """比较这些真实手机试片。围绕点选主体与环境判断构图、主体完整性、留白、肤色和明暗细节。
只有一个输出对象，格式为 {"candidate_id":"实际看到的编号","reason":"一句可见的画面依据"}。不返回框、倍率或配方。"""


def prepare(ref, candidates, context, drafts, short_side):
    # Retain two distinct framings, with meaningful scale/translation between them.
    useful = [row for row in candidates[1:] if
              (row["crop_rect"][2] - row["crop_rect"][0]) * short_side >= 480 and
              composition.covers(row["crop_rect"], ref.subject)]
    crops = [candidates[0]]
    if useful:
        crops.append(useful.pop(0))
    if useful:
        first = crops[1]["crop_rect"]
        crops.append(max(useful, key=lambda row: sum(abs(a-b) for a, b in zip(row["crop_rect"], first))))
    allowed = {item["filter_id"]: item for item in ref.capabilities["filters"] if "default_strength" in item}
    choices = [d["filter_id"] for d in drafts]
    choices.extend(["SOFT_PORTRAIT" if ref.label == "person" else "CLEAR", "SOFT_FILM", "MONO"])
    choices.extend(allowed)
    looks = [{"filter_id": key, "strength": allowed[key]["default_strength"]}
             for key in dict.fromkeys(choices) if key in allowed][:3]
    return {**ref.ids, "decision": "compare", "reason_code": "AWAITING_RENDER", "subject_context": context,
            "renderer_version": ref.capabilities["renderer_version"], "recipe_version": ref.capabilities["recipe_version"],
            "candidates": [{"candidate_id": c["candidate_id"], "crop_rect": c["crop_rect"]} for c in crops],
            "filter_proposals": looks, "reference_zoom": ref.zoom, "reference_anchor": ref.anchor}


def select(body, draft, call):
    if body.get("source_sha256") != draft["source_sha256"]:
        raise Invalid("joint reference differs from the plan")
    if body.get("renderer_version") != draft["renderer_version"] or body.get("recipe_version") != draft["recipe_version"]:
        raise Invalid("joint renderer or recipe version changed")
    crops = {c["candidate_id"]: c["crop_rect"] for c in draft["candidates"]}
    allowed = {item["filter_id"]: item["strength"] for item in draft["filter_proposals"]}
    allowed["NATURAL"] = 0
    ids, pictures, fingerprints = {}, {}, set()
    try:
        dimensions = None
        for item in array(body.get("candidates"), "candidates", 1, 6):
            object_value(item, "candidate")
            crop, look = identifier(item.get("crop_id"), "crop_id"), identifier(item.get("filter_id"), "filter_id")
            if crop not in crops or look not in allowed or abs(number(item.get("strength"), "strength") - allowed[look]) > .00001:
                raise Invalid("unknown crop or frozen look")
            key = crop + "/" + look
            if key in ids:
                raise Invalid("duplicate composite")
            digest = sha256_value(item.get("image_sha256"), "image_sha256")
            image = decode_frame(item.get("image_jpeg"), digest)
            pictures[key] = image
            if max(image.size) > 896 or (dimensions is not None and dimensions != image.size):
                raise Invalid("invalid joint proof dimensions")
            dimensions = image.size
            ids[key] = crop, look
            fingerprints.add(digest)
        if "c0/NATURAL" not in ids or {crop for crop, _ in ids.values()} != set(crops):
            raise Invalid("missing original or crop coverage")
        order = filters.blind_order(body["request_id"], ids)
        if len(fingerprints) == 1:
            key, reason = "c0/NATURAL", "候选试片相同，保留原取景和原色。"
        else:
            subject = draft["subject_context"]
            prompt = SELECT_PROMPT + json.dumps({name: subject.get(name) for name in ("description", "intent")}, ensure_ascii=False)
            reply = call("joint_select", prompt, [(f"candidate_id={alias}", pictures[key]) for alias, key in order.items()])
            try:
                alias = identifier(object_value(reply, "joint output").get("candidate_id"), "candidate_id")
                if alias not in order:
                    raise Invalid("unknown composite")
                key, reason = order[alias], string(reply.get("reason"), "reason")
            except Invalid as exc:
                raise ModelError(f"joint selection: {exc}") from exc
    finally:
        for image in pictures.values():
            image.close()
    crop, look = ids[key]
    rect = crops[crop]
    drafts = sorted(draft["filter_proposals"], key=lambda row: row["filter_id"] != look)[:2]
    return {"decision": "keep" if crop == "c0" else "refine", "candidate_id": crop, "crop_rect": rect,
            "target_zoom": draft["reference_zoom"] / (rect[2] - rect[0]), "center": composition.center(rect),
            "target_anchor": composition._target_anchor(draft["reference_anchor"], rect),
            "reason_code": "JOINT_SELECTED", "reason": reason, "composite_id": key, "filter_id": look,
            "filter_proposals": drafts, "subject_context": draft["subject_context"], "presentation_order": order,
            "source_sha256": draft["source_sha256"]}
