package com.example.ai_camera.guidance

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln

enum class CompositionAction { KEEP, MOVE, ZOOM, REFRAME }

/** A model-ranked feasible candidate; confidence is distinct from a detector score. */
data class CompositionAdvice(
    val action: CompositionAction,
    val recommendedZoom: Float,
    val horizontal: MoveDirection? = null,
    val vertical: MoveDirection? = null,
    val confidence: Float,
    val timestampMs: Long,
    val trackId: Long? = null,
    val window: NormalizedBox? = null,
    /** Source-time subject used only to invalidate a held crop after substantial motion. */
    val referenceSubject: NormalizedBox? = null,
)

/**
 * Keeps deterministic user-focus alignment separate from learned framing. A missing aesthetic
 * assessment still permits alignment and a conservative size suggestion for an explicitly chosen object.
 */
class CompositionAdviceController(
    private val stableWindowMs: Long = 280L,
    private val freshnessMs: Long = 900L,
    private val minimumConfidence: Float = .65f,
) {
    private data class Key(val action: CompositionAction, val horizontal: MoveDirection?,
        val vertical: MoveDirection?, val zoomDirection: Int, val trackId: Long?, val model: Boolean)
    private var pendingKey: Key? = null
    private var firstObservationMs = 0L
    private var approvedKey: Key? = null
    private var approvedZoom: Float? = null
    private var lastApprovedMs = 0L
    private var rememberedModel: CompositionAdvice? = null
    private var invalidatedThroughMs = Long.MIN_VALUE

    fun reset() {
        clearAction()
        rememberedModel = null
        invalidatedThroughMs = Long.MIN_VALUE
    }
    private fun clearAction() {
        pendingKey = null; approvedKey = null; approvedZoom = null
        firstObservationMs = 0L; lastApprovedMs = 0L
    }

    fun reduce(state: GuidanceState?, advice: CompositionAdvice?, nowMs: Long,
               zoomBlocked: Boolean = false, keepSubjectPlacement: Boolean = false): GuidanceState? {
        state ?: run { reset(); return null }
        fun keep(frame: NormalizedBox? = null): GuidanceState = state.copy(phase = GuidancePhase.READY,
            horizontal = null, vertical = null, recommendedZoom = state.currentZoom,
            targetFrame = frame, compositionAnalysis = null, zoomAtLimit = false)
        val currentTarget = state.target?.box
        if (zoomBlocked || state.trackingStatus != TrackingStatus.TRACKING || state.identityUncertainty != null ||
            currentTarget == null || !legalWindow(currentTarget) || !state.hasRecentObservation(nowMs) ||
            state.observedAtMs <= invalidatedThroughMs) {
            clearAction()
            rememberedModel = null
            invalidatedThroughMs = maxOf(invalidatedThroughMs, if (zoomBlocked) nowMs else state.observedAtMs)
            return state.copy(phase = GuidancePhase.SEARCHING, horizontal = null, vertical = null,
                recommendedZoom = state.currentZoom, targetFrame = null, compositionAnalysis = null, zoomAtLimit = false)
        }
        if (rememberedModel?.trackId != null && rememberedModel?.trackId != state.trackId) rememberedModel = null
        val fresh = advice?.takeIf { validAdvice(it, state, nowMs, freshnessMs) && stableSubject(it.referenceSubject, currentTarget) }
        if (fresh != null) rememberedModel = fresh
        // A held model action is allowed only after confirmation and with a stable source-time subject.
        val held = rememberedModel?.takeIf { approvedKey?.model == true &&
            validAdvice(it, state, nowMs, 1800L) && stableSubject(it.referenceSubject, currentTarget) }
        val model = fresh ?: if (advice == null || nowMs - advice.timestampMs > freshnessMs) held else null
        val frame = model?.window
        if (model == null || model.action == CompositionAction.KEEP) {
            // The user's selected point is an explicit alignment intent, not an aesthetic rating.
            val dx = currentTarget.centerX - .5f
            val dy = currentTarget.centerY - .5f
            val aligning = approvedKey?.let { !it.model && it.trackId == state.trackId && it.action == CompositionAction.MOVE } == true
            val tolerance = if (aligning) .035f else .055f
            if (hypot(dx, dy) <= tolerance) {
                // Keep a recent model decision across a brief gap between scoring passes.
                val recentlyScored = rememberedModel?.let { nowMs - it.timestampMs in 0..5_000L } == true
                val analysis = state.compositionAnalysis
                val size = maxOf(currentTarget.width, currentTarget.height)
                if (model == null && !recentlyScored && state.targetOrigin == TargetOrigin.USER_OBJECT &&
                    analysis != null && size >= .001f && size <= .25f) {
                    // Enlarge a very small selected subject to about a third of the finder.
                    // The analyzer already clamped the ideal fit to the physical zoom range.
                    val zoom = minOf(state.currentZoom * .36f / size, state.currentZoom * 2f, analysis.recommendedZoom)
                    if (zoom > state.currentZoom * 1.1f) {
                        val key = Key(CompositionAction.ZOOM, null, null, 1, state.trackId, false)
                        if (confirm(key, state.observedAtMs, nowMs, stableWindowMs))
                            return keep().copy(phase = GuidancePhase.ZOOMING, recommendedZoom = zoom,
                                compositionAnalysis = analysis)
                        return keep()
                    }
                }
                clearAction()
                return keep(frame)
            }
            if (keepSubjectPlacement) { clearAction(); return keep(frame) }
            val horizontal = when {
                dx > .015f -> MoveDirection.RIGHT
                dx < -.015f -> MoveDirection.LEFT
                else -> null
            }
            val vertical = when {
                dy > .015f -> MoveDirection.DOWN
                dy < -.015f -> MoveDirection.UP
                else -> null
            }
            val key = Key(CompositionAction.MOVE, horizontal, vertical, 0, state.trackId, false)
            if (!confirm(key, state.observedAtMs, nowMs, 140L)) return keep(frame)
            return keep(frame).copy(phase = GuidancePhase.CENTERING, horizontal = horizontal, vertical = vertical,
                // A geometric target frame would be confused with a learned crop. Keep it separate.
                targetFrame = null)
        }

        val horizontal = model.horizontal
        val vertical = model.vertical
        val ratio = model.recommendedZoom / state.currentZoom
        if ((model.action == CompositionAction.ZOOM && abs(ratio - 1f) <= .08f) ||
            (model.action in listOf(CompositionAction.MOVE, CompositionAction.REFRAME) && horizontal == null && vertical == null)) {
            clearAction(); return keep(frame)
        }
        val key = Key(model.action, horizontal, vertical,
            if (model.action == CompositionAction.ZOOM) if (ratio > 1f) 1 else -1 else 0, state.trackId, true)
        if (!confirm(key, model.timestampMs, nowMs, stableWindowMs)) return keep(frame)
        return when (model.action) {
            CompositionAction.KEEP -> keep(frame)
            CompositionAction.MOVE, CompositionAction.REFRAME -> keep(frame).copy(
                phase = GuidancePhase.CENTERING, horizontal = horizontal, vertical = vertical)
            CompositionAction.ZOOM -> {
                val previous = approvedZoom ?: state.currentZoom
                val desired = if (abs(model.recommendedZoom / previous - 1f) <= .06f) previous else {
                    val maxLogChange = .30f * ((nowMs - lastApprovedMs).coerceIn(0L, 1000L) / 1000f)
                    val delta = ln((model.recommendedZoom / previous).toDouble()).toFloat()
                    previous * exp(delta.coerceIn(-maxLogChange, maxLogChange).toDouble()).toFloat()
                }
                approvedZoom = desired; lastApprovedMs = nowMs
                if (abs(desired / state.currentZoom - 1f) <= .08f) keep(frame) else keep(frame).copy(
                    phase = GuidancePhase.ZOOMING, recommendedZoom = desired)
            }
        }
    }

    private fun confirm(key: Key, observationMs: Long, nowMs: Long, windowMs: Long): Boolean {
        if (key != pendingKey) {
            pendingKey = key; firstObservationMs = observationMs
            // Reaching one coordinate of a diagonal pan leaves the same destination active.
            val previous = approvedKey
            if (previous != null && previous.trackId == key.trackId && previous.model == key.model &&
                previous.action == key.action && (key.action == CompositionAction.MOVE || key.action == CompositionAction.REFRAME) &&
                (key.horizontal == null || key.horizontal == previous.horizontal) &&
                (key.vertical == null || key.vertical == previous.vertical)) {
                approvedKey = key
                return true
            }
            approvedKey = null; approvedZoom = null
            return false
        }
        if (approvedKey != key) {
            if (observationMs <= firstObservationMs || observationMs - firstObservationMs < windowMs) return false
            approvedKey = key; approvedZoom = null; lastApprovedMs = nowMs
        }
        return true
    }
    private fun validAdvice(advice: CompositionAdvice, state: GuidanceState, nowMs: Long, ageMs: Long): Boolean =
        advice.confidence.isFinite() && advice.confidence in minimumConfidence..1f &&
            advice.timestampMs > invalidatedThroughMs && nowMs - advice.timestampMs in 0..ageMs &&
            advice.recommendedZoom.isFinite() && advice.recommendedZoom > 0f &&
            (advice.trackId == null || advice.trackId == state.trackId) &&
            (advice.referenceSubject == null || state.target?.box?.let { stableSubject(advice.referenceSubject, it) } == true) &&
            (advice.window == null || legalWindow(advice.window)) &&
            (advice.horizontal == null || advice.horizontal in listOf(MoveDirection.LEFT, MoveDirection.RIGHT)) &&
            (advice.vertical == null || advice.vertical in listOf(MoveDirection.UP, MoveDirection.DOWN))

    private fun stableSubject(reference: NormalizedBox?, current: NormalizedBox): Boolean = reference == null ||
        (abs(reference.centerX - current.centerX) <= .035f && abs(reference.centerY - current.centerY) <= .035f &&
            abs(reference.width - current.width) <= .04f && abs(reference.height - current.height) <= .04f)
}

internal fun GuidanceState.hasRecentObservation(nowMs: Long) = observedAtMs >= 0L && nowMs - observedAtMs in 0..700L
