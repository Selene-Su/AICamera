package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.tracking.AssociationEngine.Companion.fullyInside
import java.util.ArrayDeque

/** One identity/association path for automatic, tapped and region selections. Main thread only. */
class TrackManager {
    private val association = AssociationEngine()
    private val motion = BoxMotionEstimator()
    private var nextId = 0L
    var trackId: Long? = null
        private set
    var confidence = 0f
        private set
    var uncertainty: String? = null
        private set
    private val memory = TargetMemory()
    private val template: AppearanceTemplate? get() = memory.anchorTemplate
    private var selectedAnchor: Pair<Long, DetectedObject>? = null
    private var pendingRegionRecovery: Pair<Long, DetectedObject>? = null
    private var lastObservationQuality = 0f
    private var lastObservationMs = Long.MIN_VALUE
    private var interrupted = false
    private var explicitlyRevoked = false
    private var modelIdentityConflict = false
    private var lastInterruptionMs = Long.MIN_VALUE
    // Beginning of the current interruption. Repeated weak LK callbacks must not starve
    // a slower neural result; a new contradictory model observation may move this boundary.
    private var recoveryNotBeforeMs = Long.MIN_VALUE
    private var lastModelConfirmationMs = Long.MIN_VALUE
    private var verifiedPipelineLagMs = 0L
    private var uninterruptedSinceMs = Long.MAX_VALUE
    private val history = ArrayDeque<Pair<Long, DetectedObject>>()
    private val sourceQualities = LinkedHashMap<Long, Float>()
    val canRecoverIdentity get() = template != null && !explicitlyRevoked
    val canAcceptFlow get() = !modelIdentityConflict
    val needsRegionRecovery get() = interrupted || modelIdentityConflict
    val memoryViewCount get() = memory.viewCount
    val observationTimestampMs get() = lastObservationMs
    fun hasCompatibleAppearance(candidate: DetectedObject) = memory.similarity(candidate) != null

    fun clear() {
        trackId = null; confidence = 0f; uncertainty = null; memory.clear()
        interrupted = false; explicitlyRevoked = false; modelIdentityConflict = false; lastInterruptionMs = Long.MIN_VALUE; recoveryNotBeforeMs = Long.MIN_VALUE; lastModelConfirmationMs = Long.MIN_VALUE; lastObservationMs = Long.MIN_VALUE
        verifiedPipelineLagMs = 0L
        uninterruptedSinceMs = Long.MAX_VALUE
        motion.reset(); history.clear(); sourceQualities.clear(); selectedAnchor = null; pendingRegionRecovery = null; lastObservationQuality = 0f
    }
    fun select(target: DetectedObject, timestampMs: Long) {
        clear(); trackId = ++nextId
        selectedAnchor = timestampMs to target
        memory.setAnchor(target, timestampMs)
        if (template != null) lastModelConfirmationMs = timestampMs
        observe(target, timestampMs, 1f)
    }
    fun revoke() { explicitlyRevoked = true; confidence = 0f; uncertainty = "source_frame_unavailable" }
    fun missing(reason: String, timestampMs: Long = lastObservationMs) {
        verifiedPipelineLagMs = 0L
        uninterruptedSinceMs = Long.MAX_VALUE
        if (!interrupted) {
            pendingRegionRecovery = null
            recoveryNotBeforeMs = timestampMs
        }
        interrupted = true; confidence = 0f
        if (uncertainty != "detector_identity_conflict" || !modelIdentityConflict) uncertainty = reason
        lastInterruptionMs = maxOf(lastInterruptionMs, timestampMs)
    }

    /** A pause breaks continuity even if a previous interruption already triggered a search. */
    fun interrupt(timestampMs: Long) {
        missing("selection_interrupted", timestampMs)
        pendingRegionRecovery = null
        recoveryNotBeforeMs = maxOf(recoveryNotBeforeMs, timestampMs)
        if (!canRecoverIdentity) revoke()
    }
    fun rebase(target: DetectedObject?, timestampMs: Long) {
        verifiedPipelineLagMs = 0L
        uninterruptedSinceMs = Long.MAX_VALUE
        motion.reset(); history.clear(); sourceQualities.clear(); pendingRegionRecovery = null
        if (target != null) { motion.observe(target.box, timestampMs); history.addLast(timestampMs to target) }
        confidence = 0f; uncertainty = "zoom_settling"
    }
    fun identityIsFresh(timestampMs: Long): Boolean {
        if (template == null) return true
        if (lastModelConfirmationMs == Long.MIN_VALUE) return false
        // Grant only measured pipeline latency for a source-matched embedding carried through a
        // continuous, high-quality flow track. A gap, doubt, or weak flow removes this allowance.
        val allowance = if (!interrupted && !modelIdentityConflict && lastModelConfirmationMs >= uninterruptedSinceMs)
            verifiedPipelineLagMs else 0L
        return timestampMs - lastModelConfirmationMs <= 1500L + allowance
    }
    fun awaitIdentityRefresh() { uncertainty = "identity_refresh_due"; confidence = 0f }
    fun awaitLiveRegionPosition() { uncertainty = "region_awaiting_live_position"; confidence = 0f }

    private fun confirmSourceAppearance(timestampMs: Long) {
        if (timestampMs < lastModelConfirmationMs) return
        lastModelConfirmationMs = timestampMs
        verifiedPipelineLagMs = if (!interrupted && !modelIdentityConflict &&
            uninterruptedSinceMs <= timestampMs && lastInterruptionMs <= timestampMs)
            (lastObservationMs - timestampMs).coerceIn(0L, 2500L) else 0L
    }

    fun observe(target: DetectedObject, timestampMs: Long, quality: Float, confirmedByDetection: Boolean = false) {
        val wasInterrupted = interrupted
        if (quality < .80f || wasInterrupted || lastObservationMs == Long.MIN_VALUE ||
            timestampMs - lastObservationMs !in 0..500L) {
            uninterruptedSinceMs = if (quality >= .80f) timestampMs else Long.MAX_VALUE
            verifiedPipelineLagMs = 0L
        } else if (uninterruptedSinceMs == Long.MAX_VALUE) {
            uninterruptedSinceMs = timestampMs
        }
        if (trackId == null) trackId = ++nextId
        motion.observe(target.box, timestampMs, quality)
        lastObservationMs = timestampMs
        lastObservationQuality = quality
        confidence = quality
        uncertainty = null; interrupted = false; recoveryNotBeforeMs = Long.MIN_VALUE
        if (template == null) memory.setAnchor(target, timestampMs)
        if (confirmedByDetection && memory.similarity(target)?.let { it >= .82f } == true)
            lastModelConfirmationMs = maxOf(lastModelConfirmationMs, timestampMs)
        if (confirmedByDetection && !wasInterrupted) memory.learnVerifiedView(target, timestampMs, quality)
        history.addLast(timestampMs to target)
        sourceQualities[timestampMs] = quality
        while (history.size > 80 || (history.size > 1 && timestampMs - history.first.first > 3000L)) sourceQualities.remove(history.removeFirst().first)
    }
    fun match(previous: DetectedObject, candidates: List<DetectedObject>, timestampMs: Long,
              origin: TargetOrigin): DetectedObject? {
        if (explicitlyRevoked) return null
        if (interrupted && origin != TargetOrigin.AUTOMATIC && timestampMs < recoveryNotBeforeMs) return null
        val elapsed = if (lastObservationMs == Long.MIN_VALUE) 0L else (timestampMs - lastObservationMs).coerceAtLeast(0L)
        // An appearance recovery remains spatially bounded and expires; this is not long-term ReID.
        if (interrupted && origin != TargetOrigin.AUTOMATIC && elapsed > 10_000L) {
            uncertainty = "recovery_window_expired"; return null
        }
        // This history belongs to this identity and is cleared on every geometry rebase.
        val lastFullBox = if (interrupted && origin == TargetOrigin.USER_OBJECT && !previous.box.fullyInside()) {
            history.descendingIterator().asSequence().firstOrNull { (time, observation) ->
                (sourceQualities[time] ?: 0f) >= .80f && observation.box.fullyInside()
            }?.second?.box
        } else null
        val result = association.associate(previous, motion.predict(timestampMs) ?: previous.box, candidates,
            elapsed, origin != TargetOrigin.AUTOMATIC, template,
            interrupted && origin != TargetOrigin.AUTOMATIC, memory.templates, lastFullBox)
        confidence = result.confidence
        if (!modelIdentityConflict || result.detection != null)
            uncertainty = result.reason.takeIf { result.detection == null }
        if (result.detection != null) modelIdentityConflict = false
        else if (template != null && candidates.any { it.label == previous.label &&
                AssociationEngine.iou(it.box, predictedBox(timestampMs, previous.box)) >= .15f &&
                hasCompatibleAppearance(it) }) {
            modelIdentityConflict = true
            interrupted = true
            lastInterruptionMs = maxOf(lastInterruptionMs, timestampMs)
            recoveryNotBeforeMs = maxOf(recoveryNotBeforeMs, timestampMs)
            pendingRegionRecovery = null
            uncertainty = "detector_identity_conflict"
        }
        return result.detection
    }

    private fun predictedBox(timestampMs: Long, fallback: NormalizedBox) = motion.predict(timestampMs) ?: fallback

    /** Verify a delayed detector against its source-time flow box, without moving the live target backwards. */
    fun confirmDelayed(objects: List<DetectedObject>, timestampMs: Long, origin: TargetOrigin): Boolean {
        if (explicitlyRevoked || trackId == null || timestampMs < lastModelConfirmationMs) return false
        val reference = history.minByOrNull { kotlin.math.abs(it.first - timestampMs) } ?: return false
        if (kotlin.math.abs(reference.first - timestampMs) > 100L) return false
        val candidates = objects.filter { it.label == reference.second.label }
        val result = association.associate(reference.second, reference.second.box, candidates, 0L,
            origin != TargetOrigin.AUTOMATIC, template,
            modelIdentityConflict || (interrupted && origin != TargetOrigin.AUTOMATIC), memory.templates)
        if (result.detection != null) {
            if (template == null) memory.setAnchor(result.detection, timestampMs)
            if (memory.similarity(result.detection)?.let { it >= .82f } == true) {
                confirmSourceAppearance(timestampMs)
            }
            memory.learnVerifiedView(result.detection, timestampMs, sourceQualities[reference.first] ?: 0f)
            confidence = result.confidence
            // A detection from before the interruption cannot reopen the current identity.
            if (timestampMs >= lastInterruptionMs) {
                modelIdentityConflict = false; interrupted = false; recoveryNotBeforeMs = Long.MIN_VALUE; uncertainty = null
            }
            return false
        }
        val closeEncodedCandidate = template != null && candidates.any {
            AssociationEngine.iou(it.box, reference.second.box) >= .15f && hasCompatibleAppearance(it)
        }
        if (closeEncodedCandidate) {
            modelIdentityConflict = true; interrupted = true; confidence = 0f
            lastInterruptionMs = maxOf(lastInterruptionMs, timestampMs)
            recoveryNotBeforeMs = maxOf(recoveryNotBeforeMs, timestampMs)
            pendingRegionRecovery = null
            uncertainty = "detector_identity_conflict"
        }
        return modelIdentityConflict
    }

    /** Attach an encoder result from a delayed detector without rewinding a newer flow position. */
    fun observeIdentity(objects: List<DetectedObject>, timestampMs: Long): Boolean {
        if (template != null || interrupted || explicitlyRevoked || trackId == null) return false
        val reference = history.minByOrNull { kotlin.math.abs(it.first - timestampMs) } ?: return false
        if (kotlin.math.abs(reference.first - timestampMs) > 100L) return false
        val candidates = objects.filter { it.label == reference.second.label &&
            AssociationEngine.iou(it.box, reference.second.box) >= .65f && AppearanceTemplate.from(it) != null }
        if (candidates.size != 1) return false
        memory.setAnchor(candidates.single(), timestampMs)
        if (template != null) lastModelConfirmationMs = timestampMs
        return template != null
    }
    /**
     * True neural image-ROI evidence. This does not manufacture detector classes or observations.
     * An initial selected frame may arrive late, but it can only store its anchor, never reopen
     * a missing target. Recovery requires two different source frames after spatial NMS.
     */
    fun observeRegionAppearance(objects: List<DetectedObject>, timestampMs: Long,
                                previous: DetectedObject, searching: Boolean): DetectedObject? {
        if (explicitlyRevoked || trackId == null || timestampMs < lastModelConfirmationMs) return null
        val encoded = objects.filter { it.label == previous.label && AppearanceTemplate.from(it) != null }
        if (encoded.isEmpty()) return null
        val source = history.minByOrNull { kotlin.math.abs(it.first - timestampMs) }
            ?.takeIf { kotlin.math.abs(it.first - timestampMs) <= 120L }
        if (!memory.available) {
            val anchorSource = selectedAnchor?.takeIf {
                // One startup frame may follow an explicit user selection before any LK result.
                // This exception establishes only the first anchor; continuous/recovery gates stay strict.
                timestampMs - it.first in -120L..300L
            }
                ?: source?.takeIf {
                    (sourceQualities[it.first] ?: 0f) >= .78f &&
                        (!interrupted || maxOf(timestampMs, it.first) < recoveryNotBeforeMs)
                }
                ?: return null
            val close = encoded.filter { AssociationEngine.iou(it.box, anchorSource.second.box) >= .65f }
            if (close.size != 1) return null
            if (memory.setAnchor(close.single(), timestampMs)) {
                confirmSourceAppearance(timestampMs)
                if (!interrupted) uncertainty = null
            }
            return null
        }
        if (!searching) {
            if (interrupted || modelIdentityConflict) return null
            val reference = source ?: return null
            val close = encoded.filter { AssociationEngine.iou(it.box, reference.second.box) >= .65f }
            if (close.size != 1) return null
            val result = association.associate(reference.second, reference.second.box, close, 0L,
                true, template, false, memory.templates)
            if (result.detection == null) {
                // No compatible model is merely unavailable evidence; a compatible contrary view is a veto.
                if (memory.similarity(close.single()) != null) {
                    modelIdentityConflict = true; missing("region_identity_conflict", timestampMs)
                    recoveryNotBeforeMs = maxOf(recoveryNotBeforeMs, timestampMs)
                    pendingRegionRecovery = null
                }
                return null
            }
            confirmSourceAppearance(timestampMs)
            memory.learnVerifiedView(result.detection, timestampMs, sourceQualities[reference.first] ?: 0f)
            uncertainty = null
            return null
        }
        if (timestampMs < recoveryNotBeforeMs) {
            confidence = 0f; uncertainty = "region_source_pre_interruption"
            return null
        }
        val elapsed = (timestampMs - lastObservationMs).coerceAtLeast(0L)
        if (elapsed > 10_000L) { uncertainty = "recovery_window_expired"; pendingRegionRecovery = null; return null }
        // Adjacent crops around one physical object are one hypothesis, not several look-alikes.
        val hypotheses = TargetMemory.distinctRegionHypotheses(encoded, memory::similarity)
        val result = association.associate(previous, predictedBox(timestampMs, previous.box), hypotheses,
            elapsed, true, template, true, memory.templates)
        val candidate = result.detection
        if (candidate == null) {
            pendingRegionRecovery = null; confidence = 0f; uncertainty = "region_" + result.reason
            return null
        }
        val pending = pendingRegionRecovery
        if (pending == null || timestampMs <= pending.first || timestampMs - pending.first > 2500L ||
            AssociationEngine.iou(pending.second.box, candidate.box) < .55f) {
            if (pending == null || timestampMs > pending.first) pendingRegionRecovery = timestampMs to candidate
            confidence = 0f; uncertainty = "region_confirming_identity"
            return null
        }
        pendingRegionRecovery = null
        lastModelConfirmationMs = timestampMs
        modelIdentityConflict = false; interrupted = false; recoveryNotBeforeMs = Long.MIN_VALUE
        confidence = result.confidence; uncertainty = null
        // Search results never teach new appearance views. Only a later good continuous ROI may do so.
        return candidate
    }

}
