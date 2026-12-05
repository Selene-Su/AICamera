"""Locate a selected subject, generate feasible crops, then compare their actual pixels."""
import hashlib
import json
from dataclasses import dataclass
from math import hypot
from time import perf_counter

from PIL import Image, ImageDraw

from .recipes import filter_proposals, read_capabilities
from .scene_geometry import GEOMETRY_TYPE, SUBJECT_MARGIN, propose
from .validation import (Invalid, ModelError, array, binding, choice, coords, decode_frame, number,
                         object_value, rectangle, rectangles, string)

FULL = [0.0, 0.0, 1.0, 1.0]
DECISIONS = ("keep", "refine", "need_reframe")
PERSON_SHOTS = ("environmental_portrait", "full_body", "half_body")
SELECTION_SCOPES = ("whole", "part", "uncertain")
MAX_CANDIDATES = 6
MIN_GEOMETRY_PIXELS = 480


def center(rect):
    return [(rect[0] + rect[2]) / 2, (rect[1] + rect[3]) / 2]


@dataclass
class Reference:
    ids: dict
    image: Image.Image
    subject: list
    anchor: list
    zoom: float
    zoom_range: list
    required: list
    label: str
    intent: str | None
    selection_source: str | None = None
    selection_scope: str | None = None
    capabilities: dict | None = None
    explicit_context: bool = False
    capture_short_side: int | None = None

    @classmethod
    def read(cls, body):
        subject = rectangle(body.get("subject_box"), "subject_box")
        anchor = coords(body.get("anchor"), "anchor", 2)
        zoom = number(body.get("reference_zoom"), "reference_zoom")
        limits = [number(v, "zoom_range") for v in array(body.get("zoom_range"), "zoom_range", 2, 2)]
        if not 0 < limits[0] <= zoom <= limits[1]:
            raise Invalid("reference_zoom outside zoom_range")
        aspect = number(body.get("photo_aspect"), "photo_aspect")
        ids = binding(body)
        required = rectangles(body.get("required_regions", []), "required_regions")
        label = string(body.get("subject_label", "unknown"), "subject_label", 100)
        intent = string(body["intent"], "intent") if "intent" in body else None
        source = choice(body["selection_source"], "selection_source", ("object", "region")) if "selection_source" in body else None
        scope = choice(body["selection_scope"], "selection_scope", SELECTION_SCOPES) if "selection_scope" in body else None
        short_side = body.get("capture_short_side")
        if short_side is not None and (type(short_side) is not int or not 1 <= short_side <= 32768):
            raise Invalid("invalid capture_short_side")
        capabilities = read_capabilities(body)
        image = decode_frame(body.get("image_jpeg"))
        try:
            if aspect <= 0 or abs(image.height * aspect - image.width) > max(2, aspect):
                raise Invalid("photo_aspect differs from upright image dimensions")
            _validate_frame_metadata(body, image)
        except Invalid:
            image.close()
            raise
        explicit = source is not None or scope is not None or capabilities is not None
        return cls(ids, image, subject, anchor, zoom, limits, required, label, intent, source, scope,
                   capabilities, explicit, short_side)

    @property
    def description(self):
        return {"subject_box": self.subject, "subject_label": self.label, "anchor": self.anchor,
                "selection_source": self.selection_source, "selection_scope": self.selection_scope,
                "intent": self.intent, "must_keep_regions": self.required, "reference_zoom": self.zoom,
                "zoom_range": self.zoom_range, "upright_pixels": self.image.size,
                "render_capabilities": self.capabilities}


def _validate_frame_metadata(body, image):
    fields = ("image_width", "image_height", "image_orientation", "mirrored")
    if not any(key in body for key in fields):
        return
    width, height = body.get("image_width"), body.get("image_height")
    if type(width) is not int or type(height) is not int or (width, height) != image.size:
        raise Invalid("image dimensions differ from upright JPEG")
    if body.get("image_orientation") != "upright" or type(body.get("mirrored")) is not bool:
        raise Invalid("invalid upright image orientation or mirror metadata")


PLANNING_PROMPT = """你为相机用户规划取景。干净全图用于观察画面，定位图的黄色框和圆点指出用户点选的内容。
若有局部图，只用它辅助识别点选内容。坐标始终相对于同一张转正原图，[左,上,右,下] 在 0 至 1 之间。
先辨认点选内容，再按主体与环境的关系规划。建筑局部、树冠和景观同样可以是明确主体；框外的显眼物不能替代框内的用户目标。
如果无法确认框内内容，subject_context.scope 返回 uncertain。不要猜精确的机位移动距离。
只返回一个 JSON 对象，包含 decision（keep/refine/need_reframe）、scene（原图整体描述）、subject_kind（person/object/scene）、
head_box（人物完整可见头部，否则 null）和 subject_context。
动物属于 object；例如猫或狗的 subject_kind 和 shot_type 均填 object，物种名称写进 description。
所有面向用户的文字用简短中文。scene、description、intent、reason 和每项 expression 均使用一句话，最多 60 字。
subject_context 包含 description（可见的框内主体）、scope（whole/part/uncertain）、subject_box（识别到的主体框）、
intent（若用户未写明则保守推断）、required_regions（需要保留的主体关键位置框）、expression（一两种构图表达）。
proposals 为 0 至 3 项，每项有 crop_rect、shot_type（environmental_portrait/full_body/half_body/object/scene）和 required_regions。
同画幅裁框的归一化宽度等于高度。若有价值，给出保留环境和突出主体的不同构图；良好原图或不确定的主体允许零提案。
required_regions 指明确需要保留的可见部分，不得泛指整张照片。不要返回倍率或校准坐标。
已声明 render_capabilities 时可附 filter_proposals（0 至 3 项不同色调的 filter_id、strength、goal，可保留原色）。这只是色调草案，稍后由实际试片验证。
元数据："""


COMPARE_PROMPT = """逐张比较真实裁图。主体和意图已在 subject_context 中确认，不能把候选里的其他物体或显眼背景改当主体。
每张候选有其画面内的主体框、实际锚点和主体保留信息。根据主体清晰度、环境关系、可见留白和边缘干扰判断。
只有原图已合适时选择 keep；其他可执行构图可用时选择 refine。仅当所有候选都明显无法完成意图时才选择 need_reframe，
并用画面依据给出重新取景建议。只从已提供的照片编号中选择，不提出新框、倍率或精确位移。
只返回 JSON 对象，含 decision、candidate_id、reason（简短的实际画面依据）。keep 对应 c0，refine 对应已有非 c0，need_reframe 对应 null。
存在渲染能力时可更新 filter_proposals（0 至 3 项不同色调的 filter_id、strength、goal，可保留原色），仅是随后生成实际试片的草案。
元数据："""


def _model_kind(value, field, allowed):
    # Some model responses repeat the detector's animal label in these geometry fields.
    return choice("object" if value in ("animal", "pet") else value, field, allowed)


def parse_assessment(value):
    try:
        object_value(value, "planning output")
        decision = choice(value.get("decision"), "decision", DECISIONS)
        scene = _model_text(value.get("scene"), "scene", 500)
        kind = _model_kind(value.get("subject_kind"), "subject_kind", ("person", "object", "scene"))
        head = value.get("head_box")
        if head is not None:
            head = rectangle(head, "head_box")
        proposals, rejected = [], []
        for index, item in enumerate(array(value.get("proposals"), "proposals", 0, 3)):
            try:
                object_value(item, "proposal")
                shot = _model_kind(item.get("shot_type"), "shot_type", PERSON_SHOTS + ("object", "scene"))
                proposals.append({"index": index, "crop_rect": rectangle(item.get("crop_rect"), "crop_rect"),
                                  "shot_type": shot,
                                  "required_regions": rectangles(item.get("required_regions"), "required_regions")})
            except Invalid as exc:
                rejected.append({"index": index, "reason": str(exc)})
        return {"decision": decision, "scene": scene, "subject_kind": kind, "head_box": head,
                "proposals": proposals, "rejected_proposals": rejected}
    except Invalid as exc:
        raise ModelError(f"planning output: {exc}") from exc


def _model_text(value, field, limit):
    # Narrative verbosity must not discard otherwise valid geometry. Types and empty strings remain invalid.
    return string(value.strip()[:limit] if isinstance(value, str) else value, field, limit)


def _subject_context(ref, assessment, reply, audit):
    raw = reply.get("subject_context")
    if raw is None and not ref.explicit_context:
        # Archived clients and fixtures used one scene string for the semantic result.
        raw = {"description": assessment["scene"], "scope": ref.selection_scope or "whole",
               "subject_box": ref.subject}
    try:
        object_value(raw, "subject_context")
        text = _model_text(raw.get("description"), "subject_context.description", 240)
        scope = choice(raw.get("scope"), "subject_context.scope", SELECTION_SCOPES)
        observed_value = raw.get("subject_box")
        if scope == "uncertain" and observed_value is None:
            observed = None
        else:
            observed = rectangle(observed_value, "subject_context.subject_box")
        model_intent = raw.get("intent")
        if model_intent is not None:
            model_intent = _model_text(model_intent, "subject_context.intent", 240)
        expression = raw.get("expression", [])
        if isinstance(expression, str):
            expression = [expression]
        expression = [_model_text(item, "subject_context.expression", 160)
                      for item in array(expression, "subject_context.expression", 0, 3)]
        model_regions = rectangles(raw.get("required_regions", []), "subject_context.required_regions")
    except Invalid as exc:
        raise ModelError(f"planning output: {exc}") from exc
    generic = text.casefold() in {"主体", "关注区域", "点选区域", "选定主体", "unknown", "subject"}
    overlap = _area(_intersection(ref.subject, observed)) if observed else 0
    same_region = observed and overlap >= .5 * min(_area(ref.subject), _area(observed))
    broad_conflict = observed and _area(observed) >= .9 and _area(ref.subject) < .5
    uncertain = scope == "uncertain" or generic or not same_region or broad_conflict
    if uncertain:
        scope = "uncertain"
    elif ref.selection_scope in ("whole", "part"):
        scope = ref.selection_scope
    return {"description": text, "scope": scope, "subject_box": ref.subject, "observed_box": observed,
            "intent": ref.intent or model_intent or "围绕用户点选的主体取景",
            "intent_source": "user" if ref.intent else "inferred",
            "protected_regions": [{"source": "user", "box": box} for box in ref.required] +
                  [{"source": "model", "box": box}
                   for box in _sensible_regions(model_regions, audit, "subject_context")],
            "expression": expression}


def window(point, side):
    x, y = [min(max(v - side / 2, 0.0), 1.0 - side) for v in point]
    return [x, y, min(1.0, x + side), min(1.0, y + side)]


def covers(rect, region):
    eps = 1e-7
    return (rect[0] <= region[0] + eps and rect[1] <= region[1] + eps and
            rect[2] + eps >= region[2] and rect[3] + eps >= region[3])


def _intersection(a, b):
    return [max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])]


def _area(rect):
    return max(0, rect[2] - rect[0]) * max(0, rect[3] - rect[1])


def _bounds(regions):
    return [min(r[0] for r in regions), min(r[1] for r in regions),
            max(r[2] for r in regions), max(r[3] for r in regions)]


def _sensible_regions(regions, audit, source):
    usable = []
    for region in regions:
        if _area(region) >= .9:
            audit.append({"source": source, "box": region, "status": "ignored", "reason": "MODEL_REGION_IS_WHOLE_FRAME"})
        else:
            usable.append(region)
    return usable


def _is_person(ref, assessment):
    return (assessment["subject_kind"] == "person" or
            ref.label.casefold() in ("person", "people", "human", "人", "人物", "人像"))


def protected(ref, assessment, proposal):
    context = assessment.get("subject_context") or {}
    regions = ref.required + [region["box"] for region in context.get("protected_regions", [])
                              if region["source"] == "model"] + proposal["required_regions"]
    x, y = ref.anchor
    regions.append([max(0, x - .012), max(0, y - .012), min(1, x + .012), min(1, y + .012)])
    person = _is_person(ref, assessment)
    if person:
        head = assessment["head_box"]
        if head is None:
            return [FULL]
        regions.append([head[0], max(0, head[1] - .025), head[2], head[3]])
    if not (person and proposal["shot_type"] == "half_body" and proposal["required_regions"]):
        regions.append(ref.subject)
    return regions


def _fitted_window(point, side, bounds):
    # Translate the requested center as little as possible to include all protected areas.
    x, y = [min(bounds[i] + side / 2, max(bounds[i + 2] - side / 2, point[i])) for i in (0, 1)]
    return window((x, y), side)


def _similar(a, b):
    intersection = _area(_intersection(a, b))
    iou = intersection / (_area(a) + _area(b) - intersection)
    scale_delta = abs((a[2] - a[0]) - (b[2] - b[0]))
    center_a, center_b = center(a), center(b)
    center_delta = hypot(center_a[0] - center_b[0], center_a[1] - center_b[1])
    return iou > .89 or (scale_delta < .045 and center_delta < .035)


def _original():
    return {"candidate_id": "c0", "crop_rect": FULL[:], "shot_type": "original", "source": "original"}


def _geometry_rejection(audit, reason, **details):
    audit.append({"source": "scene_geometry", "geometry_type": GEOMETRY_TYPE,
                  "status": "rejected", "reason": reason, **details})


def _add_scene_geometry(ref, accepted, audit, shot, regions, bounds, minimum):
    started = perf_counter()
    minimum_side = max(minimum, MIN_GEOMETRY_PIXELS / min(ref.image.size))
    if minimum_side >= 1:
        _geometry_rejection(audit, "CROP_RESOLUTION", minimum_pixels=MIN_GEOMETRY_PIXELS)
        return
    rect, details = propose(ref.image, ref.subject, bounds, minimum_side)
    entry = {"source": "scene_geometry", **details,
             "elapsed_ms": round((perf_counter() - started) * 1000, 2)}
    if rect is None:
        audit.append({**entry, "status": "rejected"})
        return

    entry.update(crop_rect=rect, shot_type=shot)
    l, t, r, b = rect
    side = r - l
    if not (0 <= l < r <= 1 and 0 <= t < b <= 1 and abs(side - (b - t)) <= 1e-7):
        reason = "CROP_GEOMETRY"
    elif side + 1e-9 < minimum:
        reason = "ZOOM_LIMIT"
    elif side * min(ref.image.size) + 1e-6 < MIN_GEOMETRY_PIXELS:
        reason = "CROP_RESOLUTION"
    elif not all(covers(rect, region) for region in regions):
        reason = "PROTECTED_REGION"
    elif min(ref.subject[0] - l, ref.subject[1] - t, r - ref.subject[2], b - ref.subject[3]) + 1e-7 < side * SUBJECT_MARGIN:
        reason = "SUBJECT_MARGIN"
    elif duplicate := next((c for c in accepted if _similar(rect, c["crop_rect"])), None):
        reason = "DUPLICATE"
        entry["duplicate_of"] = duplicate["candidate_id"]
    elif len(accepted) < MAX_CANDIDATES:
        candidate = {**entry, "candidate_id": f"c{len(accepted)}"}
        accepted.append(candidate)
        audit.append({**candidate, "status": "accepted", "reason": "ADDED"})
        return
    else:
        # Keep model proposals and c0. Only replace the last admitted program fallback.
        slot = next((i for i in reversed(range(len(accepted))) if accepted[i]["source"] == "program"), None)
        if slot is not None:
            replaced = accepted[slot]
            candidate = {**entry, "candidate_id": replaced["candidate_id"]}
            accepted[slot] = candidate
            audit.append({**replaced, "status": "replaced", "reason": "SCENE_GEOMETRY"})
            audit.append({**candidate, "status": "accepted", "reason": "REPLACED_PROGRAM",
                          "replaced_candidate": replaced})
            return
        reason = "CANDIDATE_BUDGET"
    audit.append({**entry, "status": "rejected", "reason": reason})


def make_candidates(ref, assessment, audit=None, *, geometry_enabled=False):
    if audit is None:
        audit = []
    accepted = [_original()]
    # Keep the Float-converted Android crop inside the zoom limit.
    minimum = min(1.0, (ref.zoom / ref.zoom_range[1]) * (1 + 1e-6))

    if ref.capture_short_side is not None:
        effective = ref.capture_short_side / max(1, ref.zoom)
        pixel_minimum = min(1., MIN_GEOMETRY_PIXELS / effective)
        if pixel_minimum > minimum:
            audit.append({"source": "capture", "status": "constraint", "reason": "PIXEL_BUDGET",
                          "effective_short_side": effective, "minimum_fraction": pixel_minimum})
            minimum = pixel_minimum

    def add(rect, shot, regions, **origin):
        entry = {**origin, "crop_rect": rect, "shot_type": shot}
        if not all(covers(rect, region) for region in regions):
            reject = "PROTECTED_REGION"
        elif rect[2] - rect[0] + 1e-9 < minimum:
            reject = "ZOOM_LIMIT"
        elif any(_similar(rect, candidate["crop_rect"]) for candidate in accepted):
            reject = "DUPLICATE"
        elif len(accepted) == MAX_CANDIDATES:
            reject = "CANDIDATE_BUDGET"
        else:
            entry["candidate_id"] = f"c{len(accepted)}"
            accepted.append(entry)
            audit.append({**entry, "status": "accepted"})
            return
        audit.append({**entry, "status": "rejected", "reason": reject})

    # Retain each genuinely distinct model proposal before supplementing the coverage.
    for index, proposal in enumerate(assessment["proposals"]):
        raw = proposal["crop_rect"]
        width, height = raw[2] - raw[0], raw[3] - raw[1]
        model_regions = _sensible_regions(proposal["required_regions"], audit, "model_proposal")
        regions = protected(ref, assessment, dict(proposal, required_regions=model_regions))
        bounds = _bounds(regions)
        side = max(width, height, minimum, bounds[2] - bounds[0], bounds[3] - bounds[1])
        rect = _fitted_window(center(raw), side, bounds)
        adjustment = "model" if max(abs(a - b) for a, b in zip(rect, raw)) < 1e-7 else "adjusted_model"
        add(rect, proposal["shot_type"], regions, source=adjustment, original_rect=raw,
            proposal_index=proposal.get("index", index))

    shot = "environmental_portrait" if _is_person(ref, assessment) else assessment["subject_kind"]
    regions = protected(ref, assessment, {"shot_type": shot, "required_regions": []})
    bounds = _bounds(regions)
    lower = max(minimum, bounds[2] - bounds[0], bounds[3] - bounds[1])
    if lower >= 1.0 - 1e-7:
        audit.append({"source": "program", "status": "rejected", "reason": "NO_CROP_SLACK"})
        if geometry_enabled:
            _geometry_rejection(audit, "NO_CROP_SLACK")
        return accepted

    focus = center(ref.subject)
    preferred = [.37 if focus[0] < .43 else .63 if focus[0] > .57 else .5,
                 .38 if focus[1] < .43 else .6 if focus[1] > .63 else .5]
    for name, slack, position in (("environment", .68, [.5, .5]), ("subject", .16, focus),
                                  ("balanced", .42, preferred), ("alternate", .20, preferred)):
        side = lower + (1 - lower) * slack
        if name in ("balanced", "alternate"):
            point = [value + side * (.5 - placement) for value, placement in zip(focus, position, strict=True)]
        else:
            point = position
        add(_fitted_window(point, side, bounds), shot, regions, source="program", framing=name)
    if geometry_enabled:
        _add_scene_geometry(ref, accepted, audit, shot, regions, bounds, minimum)
    return accepted


def crop_preview(image, rect):
    # PIL uses the fractional crop edges directly. Keep the same output dimensions for all views.
    factor = min(1, 896 / max(image.size))
    size = (max(1, round(image.width * factor)), max(1, round(image.height * factor)))
    box = tuple(value * image.size[i % 2] for i, value in enumerate(rect))
    return image.resize(size, Image.Resampling.LANCZOS, box=box)


def _planning_images(ref):
    clean = crop_preview(ref.image, FULL)
    locator = clean.copy()
    draw = ImageDraw.Draw(locator)
    w, h = locator.size
    edges = [round(value * (locator.size[i % 2] - 1)) for i, value in enumerate(ref.subject)]
    draw.rectangle(edges, outline="#232520", width=5)
    draw.rectangle(edges, outline="#ffda38", width=3)
    x, y = round(ref.anchor[0] * (w - 1)), round(ref.anchor[1] * (h - 1))
    draw.ellipse([x - 5, y - 5, x + 5, y + 5], fill="#ffda38", outline="#232520", width=2)
    images = [("干净的完整未调色参考帧", clean), ("同一帧定位图：黄色框和圆点标识用户点选", locator)]
    width, height = ref.subject[2] - ref.subject[0], ref.subject[3] - ref.subject[1]
    if min(width, height) < .15 or ref.selection_source == "region" or ref.label == "关注区域":
        side = min(1.0, max(width, height) * 1.35 + .025)
        if side < 1:
            images.append(("同一帧点选区域局部，仅用于识别，不是候选裁框",
                           crop_preview(ref.image, window(center(ref.subject), side))))
    return images


def _target_anchor(anchor, rect):
    return [(anchor[k] - rect[k]) / (rect[k + 2] - rect[k]) for k in (0, 1)]


def _comparison_input(ref, context, candidates):
    views, observed = [], []
    for candidate in candidates:
        key, rect = candidate["candidate_id"], candidate["crop_rect"]
        image = crop_preview(ref.image, rect)
        candidate["pixel_sha256"] = hashlib.sha256(image.tobytes()).hexdigest()
        views.append(("原图，同时是候选 c0" if key == "c0" else f"候选 {key}", image))
        visible = _intersection(ref.subject, rect)
        coordinate_box = (_target_anchor(visible[:2], rect) + _target_anchor(visible[2:], rect)
                          if _area(visible) else None)
        observed.append({"candidate_id": key, "subject_box_in_candidate": coordinate_box,
                         "anchor_in_candidate": _target_anchor(ref.anchor, rect),
                         "subject_visible_fraction": round(_area(visible) / _area(ref.subject), 4)})
    prompt_data = {"subject_context": context, "render_capabilities": ref.capabilities, "candidates": observed}
    return COMPARE_PROMPT + json.dumps(prompt_data, ensure_ascii=False, separators=(",", ":")), views


def _comparison_choice(result, candidates):
    try:
        object_value(result, "comparison output")
        decision = choice(result.get("decision"), "decision", DECISIONS)
        reason = _model_text(result.get("reason"), "reason", 240)
        if "candidate_id" not in result:
            raise Invalid("missing candidate_id")
        selected = result["candidate_id"]
        if decision == "need_reframe":
            if selected is not None:
                raise Invalid("need_reframe requires null candidate_id")
        elif (not isinstance(selected, str) or not any(selected == c["candidate_id"] for c in candidates)
              or ((selected == "c0") != (decision == "keep"))):
            raise Invalid("candidate ID inconsistent with decision")
        return decision, selected, reason
    except Invalid as exc:
        raise ModelError(f"comparison output: {exc}") from exc


def _result(ref, decision, selected, code, reason, candidates, *, assessment=None, audit=None,
            drafts=None, compared=False):
    rect = next((c["crop_rect"] for c in candidates if c["candidate_id"] == selected), None)
    assessment = assessment or {}
    return {**ref.ids, "decision": decision, "candidate_id": selected, "crop_rect": rect,
            "center": center(rect) if rect else None,
            "target_anchor": _target_anchor(ref.anchor, rect) if rect else None,
            "target_zoom": ref.zoom / (rect[2] - rect[0]) if rect else None,
            "reason": reason, "reason_code": code, "subject_context": assessment.get("subject_context"),
            "filter_proposals": drafts or [], "candidates": candidates, "candidate_audit": audit or [],
            "compared_candidate_ids": [c["candidate_id"] for c in candidates] if compared else [],
            "proposals": assessment.get("proposals", []), "initial_decision": assessment.get("decision"),
            "rejected_proposals": assessment.get("rejected_proposals", [])}


def fallback(ref, code, reason):
    """Preserve the current view on service failure without proposing an automatic filter."""
    return _result(ref, "keep", "c0", code, reason, [_original()])


def plan(body, call, ref=None, *, geometry_enabled=False):
    ref = ref if ref is not None else Reference.read(body)
    raw = call("composition_propose", PLANNING_PROMPT + json.dumps(ref.description, ensure_ascii=False),
               _planning_images(ref))
    assessment = parse_assessment(raw)
    audit = []
    context = _subject_context(ref, assessment, raw, audit)
    assessment["subject_context"] = context
    if context["scope"] == "uncertain":
        if geometry_enabled:
            _geometry_rejection(audit, "SUBJECT_UNCERTAIN")
        return _result(ref, "need_reframe", None, "SUBJECT_UNCERTAIN", "暂时无法确认点选主体，请重新点选。",
                       [_original()], assessment=assessment, audit=audit)
    candidates = make_candidates(ref, assessment, audit, geometry_enabled=geometry_enabled)
    first_drafts = filter_proposals(raw.get("filter_proposals"), ref.capabilities)
    if body.get("selection_strategy") == "joint":
        from .joint import prepare
        short_side = body.get("capture_short_side", min(ref.image.size))
        if type(short_side) is not int or not 1 <= short_side <= 32768:
            raise Invalid("invalid capture_short_side")
        if not ref.capabilities or not ref.capabilities.get("recipe_version"):
            raise Invalid("joint selection requires versioned rendering")
        import base64
        draft = prepare(ref, candidates, context, first_drafts, short_side / max(1, ref.zoom))
        draft["source_sha256"] = hashlib.sha256(base64.b64decode(body["image_jpeg"])).hexdigest()
        return draft
    if len(candidates) == 1:
        limited = ref.zoom_range[1] <= ref.zoom * (1 + 1e-6)
        code = "DEVICE_LIMITED" if limited else "NO_BETTER_FEASIBLE_CROP"
        reason = "当前相机无法进一步收紧取景，保留原图。" if limited else "没有满足主体与设备约束的其他取景，保留原图。"
        return _result(ref, "keep", "c0", code, reason, candidates,
                       assessment=assessment, audit=audit, drafts=first_drafts)
    prompt, images = _comparison_input(ref, context, candidates)
    result = call("composition_compare", prompt, images)
    decision, selected, reason = _comparison_choice(result, candidates)
    codes = {"keep": "ORIGINAL_SELECTED", "refine": "CANDIDATE_SELECTED", "need_reframe": "NEED_REFRAME"}
    drafts = (filter_proposals(result["filter_proposals"], ref.capabilities)
              if "filter_proposals" in result else first_drafts)
    return _result(ref, decision, selected, codes[decision], reason, candidates,
                   assessment=assessment, audit=audit, drafts=drafts if selected else [], compared=True)
