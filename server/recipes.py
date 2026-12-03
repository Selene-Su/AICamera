"""Validate advertised Android recipe capabilities and model-generated drafts."""
import math

from .validation import Invalid, array, identifier, number, object_value, string


def read_capabilities(body):
    if "render_capabilities" not in body:
        return None
    value = object_value(body["render_capabilities"], "render_capabilities")
    version = identifier(value.get("renderer_version"), "renderer_version")
    filters = []
    seen = set()
    for item in array(value.get("filters"), "render_capabilities.filters", 0, 16):
        item = object_value(item, "filter capability")
        name = identifier(item.get("filter_id"), "filter_id")
        low = number(item.get("strength_min"), "strength_min")
        high = number(item.get("strength_max"), "strength_max")
        step = number(item.get("strength_step"), "strength_step")
        if name == "NATURAL" or name in seen or not 0 < low <= high <= 1 or not .001 <= step <= 1:
            raise Invalid("invalid or duplicate filter capability")
        seen.add(name)
        entry = {"filter_id": name, "strength_min": low, "strength_max": high, "strength_step": step}
        if "look_id" in item:
            entry["look_id"] = identifier(item["look_id"], "look_id")
            entry["family"] = identifier(item.get("family"), "family")
            entry["default_strength"] = snap_strength(number(item.get("default_strength"), "default_strength"), entry)
        filters.append(entry)
    capabilities = {"renderer_version": version, "filters": filters}
    if "recipe_version" in value:
        recipe_version = value["recipe_version"]
        if type(recipe_version) is not int or recipe_version < 1:
            raise Invalid("invalid recipe version")
        capabilities["recipe_version"] = recipe_version
    return capabilities


def snap_strength(value, limits):
    low = limits["strength_min"]
    high = limits["strength_max"]
    step = limits["strength_step"]
    if value < low - .000005 or value > high + .000005:
        raise Invalid("strength outside declared filter capability")
    last = math.floor((high - low) / step + 1e-9)
    index = min(last, max(0, round((value - low) / step)))
    return round(low + index * step, 9)


def filter_proposals(value, capabilities):
    if not capabilities or not isinstance(value, list):
        return []
    allowed = {entry["filter_id"]: entry for entry in capabilities["filters"]}
    drafts = []
    seen = set()
    for item in value[:8]:
        try:
            item = object_value(item, "filter draft")
            name = identifier(item.get("filter_id"), "filter_id")
            if name not in allowed or name in seen:
                continue
            strength = snap_strength(number(item.get("strength"), "strength"), allowed[name])
            goal = string(item.get("goal"), "filter goal", 160)
        except Invalid:
            continue
        drafts.append({"filter_id": name, "strength": strength, "goal": goal})
        seen.add(name)
        if len(drafts) == 3:
            break
    return drafts
