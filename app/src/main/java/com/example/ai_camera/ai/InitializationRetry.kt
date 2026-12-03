package com.example.ai_camera.ai

/** Used by the analysis worker only; retry requests are supplied as a monotonic serial. */
internal class InitializationRetry(
    private val minimumDelayMs: Long = 1_000L,
    private val maximumDelayMs: Long = 30_000L,
) {
    private var lastRequest = 0L
    private var nextAttemptMs = 0L
    private var lastAttemptMs: Long? = null
    private var delayMs = minimumDelayMs

    init {
        require(minimumDelayMs > 0 && maximumDelayMs >= minimumDelayMs)
    }

    fun shouldAttempt(nowMs: Long, request: Long): Boolean {
        if (request != lastRequest) {
            lastRequest = request
            // Explicit retry can shorten exponential backoff, but repeated UI resets
            // cannot retry a permanently broken model at the camera frame rate.
            nextAttemptMs = minOf(nextAttemptMs, (lastAttemptMs ?: (nowMs - minimumDelayMs)) + minimumDelayMs)
            delayMs = minimumDelayMs
        }
        return nowMs >= nextAttemptMs
    }

    fun attempted(nowMs: Long) { lastAttemptMs = nowMs }

    fun failed(nowMs: Long) {
        nextAttemptMs = nowMs + delayMs
        delayMs = (delayMs * 2).coerceAtMost(maximumDelayMs)
    }

    fun succeeded() {
        nextAttemptMs = 0L
        delayMs = minimumDelayMs
    }
}
