"""Wire constants shared by the inference service and its HTTP entry points."""

MODEL_NAME = "qwen3-vl-plus"
MAX_BODY = 24 * 1024 * 1024
FAILURE_REASONS = frozenset({
    "UPSTREAM_TIMEOUT", "UPSTREAM_RATE_LIMITED", "UPSTREAM_UNAVAILABLE", "INVALID_MODEL_OUTPUT",
})
