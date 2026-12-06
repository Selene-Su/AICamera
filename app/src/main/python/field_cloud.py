"""In-process transport for the personal field build. No listening socket."""
import json
from functools import lru_cache

from server.qwen import QwenClient
from server.service import Service
from server.validation import Invalid, ModelError, StalePlan


@lru_cache(maxsize=1)
def service(config_path):
    with open(config_path, encoding="utf-8") as config:
        settings = json.load(config)
    client = QwenClient(settings["key"], settings["base_url"])
    return Service(client, geometry_enabled=True)


def request(config_path, path, body):
    backend = service(config_path)
    try:
        if path == "/health":
            backend.client.complete('Return the JSON object {"ok":true}.', [])
            result = {"status": "ok"}
        else:
            result = backend.run(path, json.loads(body))
        return json.dumps([200, result], allow_nan=False)
    except (Invalid, ModelError, StalePlan) as exc:
        status = 409 if isinstance(exc, StalePlan) else 502 if isinstance(exc, ModelError) else 400
        return json.dumps([status, {}])
