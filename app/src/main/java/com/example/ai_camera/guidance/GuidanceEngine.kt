package com.example.ai_camera.guidance

import com.example.ai_camera.diagnostics.PipelineDiagnostics
import com.example.ai_camera.tracking.TrackManager
import com.example.ai_camera.tracking.TargetAppearanceRequest
import com.example.ai_camera.tracking.TargetMemory
import kotlin.math.abs
import kotlin.math.exp

/**
 * Stateful single-subject guidance, independent of Android and the detector.
 * All methods run on one thread. TrackManager owns model appearance, motion and identity gates.
 */
class GuidanceEngine(
    private val scoreThreshold: Float = 0.5f,
    private val trackingScoreThreshold: Float = 0.3f,
    centerTolerance: Float = 0.05f,
    centerExitTolerance: Float = 0.08f,
    safeAreaFraction: Float = 0.90f,
    zoomTolerance: Float = 0.08f,
    private val targetHoldMs: Long = 1500L,
    private val smoothingTimeMs: Float = 140f,
    zoomExitTolerance: Float = .12f,
    zoomDeviationHoldMs: Long = 300L,
    maxObservationGapMs: Long = 600L,
) {
    private val compositionAnalyzer = CompositionAnalyzer(safeAreaFraction)
    private val policy = GuidancePolicy(centerTolerance, centerExitTolerance, zoomTolerance,
        zoomExitTolerance, zoomDeviationHoldMs, maxObservationGapMs)
    private val trackManager = TrackManager()
    private var recoveryTarget: DetectedObject? = null
    val currentTrackId: Long? get() = trackManager.trackId
    /** Delayed encoder results may enrich identity without replacing a newer flow position. */
    fun observeIdentity(frame: DetectionFrame): Boolean = trackManager.observeIdentity(frame.objects, frame.timestampMs)

    /** Use before discarding an older detector result behind a newer optical-flow position. */
    fun observeDetectionEvidence(frame: DetectionFrame): GuidanceState? {
        if (targetOrigin == TargetOrigin.USER_REGION || selectionLost || frame.timestampMs > lastFrameMs || lockedTarget == null ||
            lastFrameMs - frame.timestampMs > MAX_IDENTITY_EVIDENCE_AGE_MS) return null
        trackManager.observeIdentity(frame.objects, frame.timestampMs)
        if (!trackManager.confirmDelayed(frame.objects.mapNotNull(::validated), frame.timestampMs, targetOrigin)) return null
        policy.onObservationUnavailable()
        val previous = lastState ?: return null
        return remember(previous.copy(phase = GuidancePhase.SEARCHING, horizontal = null, vertical = null,
            recommendedZoom = previous.currentZoom, trackingStatus = TrackingStatus.RECOVERING,
            targetFrame = null, compositionAnalysis = null), frame.frameId, "delayed_identity_conflict")
    }


    /** Snapshot consumed by the RGB encoder worker. Only real source-time regions enter memory. */
    fun appearanceRequest(): TargetAppearanceRequest? {
        if (targetOrigin != TargetOrigin.USER_REGION || regionReplayStartedMs != null) return null
        val id = currentTrackId ?: return null
        val target = lockedTarget ?: recoveryTarget ?: return null
        val positionExpired = lastRegionDetectorMs != Long.MIN_VALUE &&
            lastRegionDetectorMs - lastObservedAtMs > MAX_REGION_POSITION_AGE_MS
        val searching = trackManager.canRecoverIdentity &&
            (selectionLost || trackManager.needsRegionRecovery || positionExpired ||
                (lastTrackingQuality == null && lastState?.trackingStatus != TrackingStatus.TRACKING))
        return TargetAppearanceRequest(id, targetOrigin, target, trackManager.observationTimestampMs,
            searching, if (searching) TargetMemory.regionSearchWindows(target.box) else listOf(target.box),
            trackManager.canRecoverIdentity)
    }

    /**
     * Real encoder ROI proposals (not COCO detections). Delayed continuous evidence enriches
     * memory without moving a newer LK position. A confirmed two-frame search can restore the
     * original selection and supplies its actual source box for the caller to seed optical flow.
     */
    fun observeAppearance(trackId: Long, timestampMs: Long, candidates: List<DetectedObject>,
                          currentZoom: Float = 1f, minZoom: Float = 1f, maxZoom: Float = 10f,
                          nowMs: Long = timestampMs, wasSearching: Boolean = appearanceRequest()?.searching == true,
                          onRecoverySeed: ((NormalizedBox) -> Unit)? = null): GuidanceState? {
        val request = appearanceRequest() ?: return null
        val sourceAge = maxOf(nowMs, lastFrameMs, lastRegionDetectorMs) - timestampMs
        if (trackId != request.trackId || timestampMs < 0L || sourceAge !in 0..MAX_IDENTITY_EVIDENCE_AGE_MS ||
            (wasSearching && !request.searching)) return null
        val recovered = trackManager.observeRegionAppearance(candidates.mapNotNull(::validated), timestampMs,
            request.target, wasSearching)
        if (recovered == null) {
            if (trackManager.uncertainty == "region_identity_conflict") {
                policy.onObservationUnavailable()
                val previous = lastState ?: return null
                return remember(previous.copy(phase = GuidancePhase.SEARCHING, horizontal = null, vertical = null,
                    recommendedZoom = previous.currentZoom, trackingStatus = TrackingStatus.RECOVERING,
                    targetFrame = null, compositionAnalysis = null), 0L, "region_identity_conflict")
            }
            return null
        }
        require(minZoom.isFinite() && minZoom > 0f && maxZoom.isFinite() && maxZoom >= minZoom)
        require(currentZoom.isFinite() && currentZoom > 0f)
        val zoom = currentZoom.coerceIn(minZoom, maxZoom)
        selectionLost = false
        lockedTarget = recovered
        recoveryTarget = null
        lastFrameMs = maxOf(lastFrameMs, timestampMs)
        selectedFrameTimestamp = null
        lastTrackingQuality = null
        if (timestampMs >= trackManager.observationTimestampMs)
            trackManager.observe(recovered, timestampMs, trackManager.confidence)
        policy.reset()
        onRecoverySeed?.invoke(recovered.box)
        if (sourceAge > MAX_REGION_POSITION_AGE_MS || timestampMs < lastObservedAtMs) {
            // The identity was seen on this historical frame. Only an exact-seed LK replay or
            // a recent independent observation can supply a current position.
            lastSeenMs = maxOf(lastSeenMs, timestampMs)
            if (onRecoverySeed != null) regionReplayStartedMs = nowMs
            trackManager.awaitLiveRegionPosition()
            return remember(GuidanceState(GuidancePhase.SEARCHING, displayedTarget, null, null,
                zoom, zoom, trackingStatus = TrackingStatus.RECOVERING, targetOrigin = targetOrigin),
                0L, "region_awaiting_live_position")
        }
        displayedTarget = recovered
        lastSeenMs = timestampMs
        lastObservedAtMs = timestampMs
        val analysis = compositionAnalyzer.analyze(recovered.box, zoom, minZoom, maxZoom)
        val decision = policy.decide(analysis, timestampMs)
        return remember(GuidanceState(decision.phase, recovered, decision.horizontal, decision.vertical,
            decision.recommendedZoom, zoom, targetFrame = analysis.targetFrame, framingAxis = analysis.framingAxis,
            zoomAtLimit = analysis.zoomAtLimit, compositionAnalysis = analysis, targetOrigin = targetOrigin),
            0L, "region_memory_recovered")
    }

    // Association uses unfiltered measurements; the UI/rules use a lightly smoothed box.
    private var lockedTarget: DetectedObject? = null
    private var displayedTarget: DetectedObject? = null
    private var lastSeenMs = Long.MIN_VALUE
    private var lastFrameMs = Long.MIN_VALUE
    private var lastRegionDetectorMs = Long.MIN_VALUE
    private var regionReplayStartedMs: Long? = null
    private var lastObservedAtMs = 0L
    private var snapNextMeasurement = false
    private var lastState: GuidanceState? = null
    /** Exact region accepted by selection; callers must not re-rank raw detector candidates. */
    val selectedBox: NormalizedBox? get() = displayedTarget?.box
    /** Selected identity, including the last subject whose appearance is being searched for. */
    val identityTarget: DetectedObject? get() = lockedTarget ?: recoveryTarget

    /** Geometry is delivered first. Preserve this source time for its selected-class embedding. */
    fun awaitsObjectAppearance(frame: DetectionFrame): Boolean {
        if (targetOrigin != TargetOrigin.USER_OBJECT || !trackManager.canRecoverIdentity) return false
        val label = identityTarget?.label ?: return false
        val sameClass = frame.objects.filter { it.label == label }
        return sameClass.isNotEmpty() && sameClass.none(trackManager::hasCompatibleAppearance)
    }

    /** Stop issuing actions across a real observation break (e.g. pausing the camera). */
    fun interruptSelection(timestampMs: Long): GuidanceState? {
        if (targetOrigin == TargetOrigin.AUTOMATIC || currentTrackId == null || timestampMs < lastObservedAtMs)
            return lastState
        trackManager.interrupt(timestampMs)
        val recoverable = trackManager.canRecoverIdentity
        val cached = displayedTarget.takeIf { recoverable }
        val zoom = lastState?.currentZoom ?: 1f
        clearLock(preserveIdentity = true)
        selectionLost = true
        lastFrameMs = maxOf(lastFrameMs, timestampMs)
        return remember(GuidanceState(GuidancePhase.SEARCHING, cached, null, null, zoom, zoom,
            trackingStatus = if (recoverable) TrackingStatus.RECOVERING else TrackingStatus.LOST,
            targetOrigin = targetOrigin), 0L, "selection_interrupted")
    }

    /** An exact source image was unavailable: require an explicit new selection. */
    fun loseSelection(): GuidanceState? {
        if (targetOrigin == TargetOrigin.AUTOMATIC) return lastState
        clearLock()
        trackManager.revoke()
        selectionLost = true
        lastState = lastState?.copy(target = null, trackingStatus = TrackingStatus.LOST,
            phase = GuidancePhase.SEARCHING, horizontal = null, vertical = null,
            targetFrame = null, compositionAnalysis = null, trackingQuality = 0f)
        return lastState
    }
    private var targetOrigin = TargetOrigin.AUTOMATIC
    private var selectionLost = false
    private var selectedFrameTimestamp: Long? = null
    private var lastTrackingQuality: Float? = null

    init {
        require(scoreThreshold in 0f..1f)
        require(trackingScoreThreshold in 0f..scoreThreshold)
        require(targetHoldMs >= 0L)
        require(smoothingTimeMs > 0f && smoothingTimeMs.isFinite())
    }

    /** Explicit reselection, camera/lens change or a new detection source. Not for ordinary zoom. */
    fun reset() {
        val previous = lastState
        clearLock()
        targetOrigin = TargetOrigin.AUTOMATIC
        selectionLost = false
        lastFrameMs = Long.MIN_VALUE
        lastState = null
        if (previous != null) reportTransition(previous, null, 0L, "reset")
    }

    /** Select the smallest reliable detected box containing an upright normalized point. */
    fun selectAt(x: Float, y: Float, frame: DetectionFrame): Boolean {
        if (!validTap(x, y, frame)) return false
        val selected = reliableHit(frame.objects.mapNotNull(::validated).filter { contains(it.box, x, y) }) ?: return false
        startSelection(selected, TargetOrigin.USER_OBJECT, frame.timestampMs)
        return true
    }

    /** Select on this source frame. A fresh tap outside a known object seeds a local visual track. */
    fun selectSubjectAt(x: Float, y: Float, frame: DetectionFrame,
                        previewWidth: Int, previewHeight: Int): TargetOrigin? {
        if (!validTap(x, y, frame) || previewWidth <= 0 || previewHeight <= 0) return null
        val candidates = frame.objects.mapNotNull(::validated)
        val hits = candidates.filter { contains(it.box, x, y) }
        val shortEdge = minOf(previewWidth, previewHeight)
        val side = shortEdge * TAP_REGION_FRACTION
        val width = side / previewWidth
        val height = side / previewHeight
        // A lower-score small object needs an unambiguous interior tap. Two overlapping people,
        // for example, cannot establish which identity the user intended.
        val selected = if (hits.isEmpty()) {
            // Give an isolated tiny box a little finger tolerance. Between two nearby
            // candidates the tap stays a region instead of guessing which person was meant.
            val radius = shortEdge * .012f
            candidates.singleOrNull {
                val box = it.box
                val dx = (x - x.coerceIn(box.left, box.right)) * previewWidth
                val dy = (y - y.coerceIn(box.top, box.bottom)) * previewHeight
                maxOf(box.width * previewWidth, box.height * previewHeight) <= shortEdge * .08f &&
                    dx * dx + dy * dy <= radius * radius
            }?.takeIf { it.score >= scoreThreshold }
        } else reliableHit(hits) ?: hits.singleOrNull()?.takeIf {
            it.box.width * it.box.height <= width * height &&
                abs(x - it.box.centerX) <= it.box.width * .4f &&
                abs(y - it.box.centerY) <= it.box.height * .4f
        }
        if (selected != null) {
            startSelection(selected, TargetOrigin.USER_OBJECT, frame.timestampMs)
            return TargetOrigin.USER_OBJECT
        }
        val left = (x - width / 2f).coerceIn(0f, 1f - width)
        val top = (y - height / 2f).coerceIn(0f, 1f - height)
        val box = NormalizedBox(left, top, left + width, top + height)
        return if (selectRegion(box, frame.timestampMs)) TargetOrigin.USER_REGION else null
    }

    private fun validTap(x: Float, y: Float, frame: DetectionFrame) =
        x in 0f..1f && y in 0f..1f && frame.timestampMs >= 0L &&
            frame.timestampMs >= maxOf(lastObservedAtMs, lastFrameMs, lastRegionDetectorMs) - MAX_SELECTION_FRAME_LAG_MS

    private fun contains(box: NormalizedBox, x: Float, y: Float) = x in box.left..box.right && y in box.top..box.bottom

    private fun reliableHit(hits: List<DetectedObject>) = hits.filter { it.score >= scoreThreshold }
        .minWithOrNull(compareBy<DetectedObject> { it.box.width * it.box.height }
            .thenByDescending { it.score }.thenBy { it.label }.thenBy { it.box.left }.thenBy { it.box.top })

    /** Store an explicit area without claiming it is a detected or tracked object. */
    fun selectRegion(box: NormalizedBox, timestampMs: Long = 0L): Boolean {
        if (!box.left.isFinite() || !box.top.isFinite() || !box.right.isFinite() || !box.bottom.isFinite() ||
            box.left < 0f || box.top < 0f || box.right > 1f || box.bottom > 1f ||
            box.width < .0001f || box.height < .0001f) return false
        startSelection(DetectedObject("关注区域", 1f, box), TargetOrigin.USER_REGION, timestampMs)
        return true
    }

    private fun startSelection(target: DetectedObject, origin: TargetOrigin, timestampMs: Long) {
        clearLock()
        targetOrigin = origin
        selectionLost = false
        displayedTarget = target
        lockedTarget = target
        trackManager.select(target, timestampMs)
        lastObservedAtMs = timestampMs
        lastSeenMs = if (origin == TargetOrigin.USER_REGION && timestampMs == 0L) Long.MIN_VALUE else timestampMs
        selectedFrameTimestamp = timestampMs.takeIf { origin == TargetOrigin.USER_OBJECT }
        // Permit rendering the selection against its exact source frame immediately.
        lastFrameMs = Long.MIN_VALUE
        lastState = null
    }

    /** Fuse a current visual observation; the caller validates its session and selection. */
    fun updateTracked(box: NormalizedBox?, quality: Float, timestampMs: Long,
                      currentZoom: Float, minZoom: Float, maxZoom: Float): GuidanceState? {
        if (selectionLost || lockedTarget == null ||
            timestampMs <= lastFrameMs || !quality.isFinite() || quality !in 0f..1f) return null
        require(minZoom.isFinite() && minZoom > 0f && maxZoom.isFinite() && maxZoom >= minZoom)
        require(currentZoom.isFinite() && currentZoom > 0f)
        val zoom = currentZoom.coerceIn(minZoom, maxZoom)
        regionReplayStartedMs = null
        lastFrameMs = timestampMs
        lastTrackingQuality = quality
        val valid = box?.let { validated(checkNotNull(lockedTarget).copy(box = it)) }
        val interruptedRegion = targetOrigin == TargetOrigin.USER_REGION && trackManager.needsRegionRecovery
        if (quality < MIN_TRACKING_QUALITY || valid == null || !trackManager.canAcceptFlow || interruptedRegion) {
            // A point track after an interruption can follow the background. It must not move
            // the search centre or renew the last confirmed position while identity is unresolved.
            if (!interruptedRegion && trackManager.canAcceptFlow) trackManager.missing("flow_uncertain", timestampMs)
            policy.onObservationUnavailable()
            // An untracked region has no detection timestamp; its first failed observation
            // starts the same grace period as a temporarily missing selected object.
            if (lastSeenMs == Long.MIN_VALUE) lastSeenMs = timestampMs
            if (timestampMs - lastSeenMs > targetHoldMs) {
                clearLock(preserveIdentity = targetOrigin != TargetOrigin.AUTOMATIC)
                selectionLost = targetOrigin != TargetOrigin.AUTOMATIC
                return remember(GuidanceState(GuidancePhase.SEARCHING, null, null, null, zoom, zoom,
                    trackingStatus = if (selectionLost) TrackingStatus.LOST else TrackingStatus.SEARCHING,
                    targetOrigin = targetOrigin, trackingQuality = quality), 0L, "visual_track_lost")
            }
            return remember(GuidanceState(GuidancePhase.SEARCHING, displayedTarget, null, null, zoom, zoom,
                trackingStatus = TrackingStatus.RECOVERING, targetOrigin = targetOrigin, trackingQuality = quality), 0L, "visual_track_uncertain")
        }
        lockedTarget = valid
        displayedTarget = if (displayedTarget != null && lastSeenMs != Long.MIN_VALUE)
            valid.copy(box = smooth(checkNotNull(displayedTarget).box, valid.box, timestampMs - lastSeenMs)) else valid
        trackManager.observe(valid, timestampMs, quality)
        lastSeenMs = timestampMs
        lastObservedAtMs = timestampMs
        selectedFrameTimestamp = null
        if (!trackManager.identityIsFresh(timestampMs)) {
            trackManager.awaitIdentityRefresh()
            policy.onObservationUnavailable()
            return remember(GuidanceState(GuidancePhase.SEARCHING, displayedTarget, null, null, zoom, zoom,
                trackingStatus = TrackingStatus.RECOVERING, targetOrigin = targetOrigin, trackingQuality = quality),
                0L, "identity_refresh_due")
        }
        val visible = checkNotNull(displayedTarget)
        val analysis = compositionAnalyzer.analyze(visible.box, zoom, minZoom, maxZoom)
        val decision = policy.decide(analysis, timestampMs)
        return remember(GuidanceState(decision.phase, visible, decision.horizontal, decision.vertical,
            decision.recommendedZoom, zoom, targetFrame = analysis.targetFrame, framingAxis = analysis.framingAxis,
            zoomAtLimit = analysis.zoomAtLimit, compositionAnalysis = analysis, targetOrigin = targetOrigin,
            trackingQuality = quality), 0L, "visual_track_update")
    }

    /**
     * Rebase the selected subject when an ACTUAL camera zoom change is observed.
     * This preserves identity even for large scale changes (e.g. .20 -> .90 of the frame).
     * Call once per ratio change, not for both its request and its completion. The integration
     * must discard pre-change camera frames while the zoom operation settles.
     */
    fun onZoomChanged(previousZoom: Float, newZoom: Float): GuidanceState? {
        require(previousZoom.isFinite() && previousZoom > 0f)
        require(newZoom.isFinite() && newZoom > 0f)
        val ratio = newZoom / previousZoom
        require(ratio.isFinite() && ratio > 0f)
        if (abs(ratio - 1f) < 0.0001f) return lastState
        lockedTarget = lockedTarget?.let { it.copy(box = reproject(it.box, ratio)) }
        recoveryTarget = recoveryTarget?.let { it.copy(box = reproject(it.box, ratio)) }
        displayedTarget = displayedTarget?.let {
            val projected = clipped(reproject(it.box, ratio))
            if (projected.width > 0f && projected.height > 0f) it.copy(box = projected) else null
        }
        snapNextMeasurement = true
        trackManager.rebase(lockedTarget ?: recoveryTarget, lastFrameMs.takeIf { it != Long.MIN_VALUE } ?: 0L)
        policy.onZoomChanged()
        val previous = lastState
        lastState = previous?.copy(
            phase = GuidancePhase.SEARCHING,
            target = displayedTarget,
            horizontal = null,
            vertical = null,
            currentZoom = newZoom,
            recommendedZoom = newZoom,
            trackingStatus = if (selectionLost) TrackingStatus.LOST else if (lockedTarget != null || targetOrigin == TargetOrigin.USER_REGION) TrackingStatus.RECOVERING else TrackingStatus.SEARCHING,
            targetFrame = null,
            zoomAtLimit = false,
            compositionAnalysis = null,
        )
        if (previous != null) reportTransition(previous, lastState, 0L, "zoom_changed")
        return lastState
    }

    fun update(
        frame: DetectionFrame,
        currentZoom: Float,
        minZoom: Float,
        maxZoom: Float,
    ): GuidanceState {
        require(minZoom.isFinite() && minZoom > 0f)
        require(maxZoom.isFinite() && maxZoom >= minZoom)
        require(currentZoom.isFinite() && currentZoom > 0f)
        val zoom = currentZoom.coerceIn(minZoom, maxZoom)
        if (targetOrigin == TargetOrigin.USER_REGION) return updateRegion(frame, zoom)
        if (frame.timestampMs <= lastFrameMs && lastState != null) return lastState!!
        lastFrameMs = frame.timestampMs

        if (selectionLost) {
            val recovered = recoveryTarget?.takeIf { trackManager.canRecoverIdentity }?.let { previous ->
                trackManager.match(previous, frame.objects.mapNotNull(::validated), frame.timestampMs, targetOrigin)
            }
            if (recovered == null) {
                return remember(GuidanceState(GuidancePhase.SEARCHING, null, null, null, zoom, zoom,
                    trackingStatus = TrackingStatus.LOST, targetOrigin = targetOrigin), frame.frameId, "user_selection_lost")
            }
            // Only model appearance + spatial + class confirmation can reopen a lost manual identity.
            selectionLost = false
            lockedTarget = recovered
            displayedTarget = recovered
            recoveryTarget = null
            lastSeenMs = frame.timestampMs
            selectedFrameTimestamp = frame.timestampMs
            policy.reset()
        }
        val candidates = frame.objects.mapNotNull(::validated)
        val previousTarget = lockedTarget
        val withinHold = previousTarget != null && frame.timestampMs >= lastSeenMs &&
            frame.timestampMs - lastSeenMs <= targetHoldMs
        val matched = previousTarget?.let { previous ->
            if (targetOrigin == TargetOrigin.USER_OBJECT && frame.timestampMs == selectedFrameTimestamp) previous
            else if (withinHold || targetOrigin == TargetOrigin.AUTOMATIC || trackManager.canRecoverIdentity)
                trackManager.match(previous, candidates, frame.timestampMs, targetOrigin)
            else null
        }
        selectedFrameTimestamp = null

        if (previousTarget != null && matched == null && withinHold) {
            // A missed/blurred frame must not release the selected subject or activate a distractor.
            trackManager.missing("detector_observation_missing", frame.timestampMs)
            policy.onObservationUnavailable()
            val cached = displayedTarget
            val analysis = cached?.let { compositionAnalyzer.analyze(it.box, zoom, minZoom, maxZoom) }
            return remember(GuidanceState(
                GuidancePhase.SEARCHING, cached, null, null, zoom, zoom,
                trackingStatus = TrackingStatus.RECOVERING,
                targetFrame = analysis?.targetFrame,
                framingAxis = analysis?.framingAxis ?: FramingAxis.BOTH,
                zoomAtLimit = analysis?.zoomAtLimit ?: false,
                targetOrigin = targetOrigin,
            ), frame.frameId, "observation_missing_within_hold")
        }

        if (targetOrigin == TargetOrigin.USER_OBJECT && matched == null) {
            trackManager.missing("identity_unconfirmed", frame.timestampMs)
            clearLock(preserveIdentity = true)
            selectionLost = true
            return remember(GuidanceState(GuidancePhase.SEARCHING, null, null, null, zoom, zoom,
                trackingStatus = TrackingStatus.LOST, targetOrigin = targetOrigin), frame.frameId, "user_selection_hold_expired")
        }

        val target = matched ?: candidates.asSequence()
            .filter { it.score >= scoreThreshold }
            .sortedWith(compareByDescending<DetectedObject> { it.score }
                .thenByDescending { it.box.width * it.box.height }
                .thenBy { it.label }.thenBy { it.box.left }.thenBy { it.box.top }
                .thenBy { it.box.right }.thenBy { it.box.bottom })
            .firstOrNull()

        if (target == null) {
            clearLock()
            return remember(GuidanceState(GuidancePhase.SEARCHING, null, null, null, zoom, zoom),
                frame.frameId, if (previousTarget != null) "hold_expired_no_target" else "no_eligible_target")
        }

        val retained = matched != null
        val previousDisplay = displayedTarget
        val dt = if (lastSeenMs == Long.MIN_VALUE) 0L else (frame.timestampMs - lastSeenMs).coerceAtLeast(0L)
        lockedTarget = target
        displayedTarget = if (retained && previousDisplay != null && !snapNextMeasurement) {
            target.copy(box = smooth(previousDisplay.box, target.box, dt))
        } else target
        snapNextMeasurement = false
        lastSeenMs = frame.timestampMs
        lastObservedAtMs = frame.timestampMs
        if (!retained) {
            policy.reset()
            trackManager.select(target, frame.timestampMs)
        } else trackManager.observe(target, frame.timestampMs, trackManager.confidence.coerceAtLeast(.3f), confirmedByDetection = true)

        val visibleTarget = checkNotNull(displayedTarget)
        val analysis = compositionAnalyzer.analyze(visibleTarget.box, zoom, minZoom, maxZoom)
        val decision = policy.decide(analysis, frame.timestampMs)
        return remember(GuidanceState(
            decision.phase, visibleTarget, decision.horizontal, decision.vertical, decision.recommendedZoom, zoom,
            targetFrame = analysis.targetFrame, framingAxis = analysis.framingAxis, zoomAtLimit = analysis.zoomAtLimit,
            compositionAnalysis = analysis, targetOrigin = targetOrigin,
        ), frame.frameId, when {
            previousTarget != null && !retained -> "hold_expired_new_target"
            previousTarget == null -> "target_acquired"
            lastState?.trackingStatus == TrackingStatus.RECOVERING -> "observation_recovered"
            else -> "policy_update"
        }, force = previousTarget != null && !retained)
    }

    // COCO frames are only a timeout clock for an arbitrary region. Optical flow and ROI
    // matching on the same source frame still own its position.
    private fun updateRegion(frame: DetectionFrame, zoom: Float): GuidanceState {
        val cached = lastState
        if (cached != null && (frame.timestampMs <= lastRegionDetectorMs || frame.timestampMs <= lastFrameMs))
            return cached
        lastRegionDetectorMs = frame.timestampMs
        val replayStart = regionReplayStartedMs
        if (replayStart != null) {
            // Give LK a bounded opportunity to replay an exact historical source. An empty COCO
            // frame says nothing about whether that track is visible at this time.
            if (cached != null && frame.timestampMs - replayStart <= MAX_REGION_POSITION_AGE_MS) return cached
            regionReplayStartedMs = null
        }
        if (selectionLost) return remember(GuidanceState(GuidancePhase.SEARCHING, null, null, null, zoom,
            zoom, trackingStatus = TrackingStatus.LOST, targetOrigin = targetOrigin), frame.frameId, "user_selection_lost")
        if (lastSeenMs != Long.MIN_VALUE) {
            val age = frame.timestampMs - lastSeenMs
            if (age <= MAX_REGION_POSITION_AGE_MS && lastState?.trackingStatus == TrackingStatus.TRACKING) return lastState!!
            if (age > targetHoldMs) {
                val quality = lastTrackingQuality
                trackManager.missing("region_observation_timeout", frame.timestampMs)
                clearLock(preserveIdentity = true)
                selectionLost = true
                return remember(GuidanceState(GuidancePhase.SEARCHING, null, null, null, zoom, zoom,
                    trackingStatus = TrackingStatus.LOST, targetOrigin = targetOrigin, trackingQuality = quality),
                    frame.frameId, "visual_track_timeout")
            }
        }
        policy.onObservationUnavailable()
        return remember(GuidanceState(GuidancePhase.SEARCHING, displayedTarget, null, null, zoom, zoom,
            trackingStatus = TrackingStatus.RECOVERING, targetOrigin = targetOrigin,
            trackingQuality = lastTrackingQuality), frame.frameId, "user_region_untracked")
    }

    private fun smooth(previous: NormalizedBox, next: NormalizedBox, elapsedMs: Long): NormalizedBox {
        val alpha = (1f - exp(-elapsedMs / smoothingTimeMs)).coerceIn(.35f, 1f)
        fun blend(a: Float, b: Float) = a + (b - a) * alpha
        return NormalizedBox(blend(previous.left, next.left), blend(previous.top, next.top),
            blend(previous.right, next.right), blend(previous.bottom, next.bottom))
    }

    private fun reproject(box: NormalizedBox, ratio: Float) = NormalizedBox(
        .5f + (box.left - .5f) * ratio, .5f + (box.top - .5f) * ratio,
        .5f + (box.right - .5f) * ratio, .5f + (box.bottom - .5f) * ratio,
    )

    private fun clipped(box: NormalizedBox) = NormalizedBox(
        box.left.coerceIn(0f, 1f), box.top.coerceIn(0f, 1f),
        box.right.coerceIn(0f, 1f), box.bottom.coerceIn(0f, 1f),
    )

    private fun validated(detection: DetectedObject): DetectedObject? {
        val box = detection.box
        if (!detection.score.isFinite() || detection.score < trackingScoreThreshold || detection.score > 1f ||
            detection.label.isBlank() || !box.left.isFinite() || !box.top.isFinite() ||
            !box.right.isFinite() || !box.bottom.isFinite()) return null
        val visible = clipped(box)
        if (visible.width < .0001f || visible.height < .0001f) return null
        return detection.copy(box = visible)
    }

    private fun clearLock(preserveIdentity: Boolean = false) {
        regionReplayStartedMs = null
        recoveryTarget = if (preserveIdentity) lockedTarget ?: recoveryTarget else null
        if (!preserveIdentity) lastRegionDetectorMs = Long.MIN_VALUE
        if (!preserveIdentity) { trackManager.clear(); lastObservedAtMs = 0L }
        lockedTarget = null
        displayedTarget = null
        lastSeenMs = Long.MIN_VALUE
        selectedFrameTimestamp = null
        lastTrackingQuality = null
        policy.reset()
        snapNextMeasurement = false
    }

    private fun remember(state: GuidanceState, frameId: Long, reason: String, force: Boolean = false): GuidanceState {
        // Frames without diagnostic IDs are simulations or callers outside the camera pipeline.
        val identified = state.copy(trackId = trackManager.trackId, identityConfidence = trackManager.confidence,
            identityUncertainty = trackManager.uncertainty, observedAtMs = lastObservedAtMs,
            targetMemoryReady = trackManager.canRecoverIdentity)
        if (frameId > 0L) reportTransition(lastState, identified, frameId, reason, force)
        lastState = identified
        return identified
    }

    private fun reportTransition(previous: GuidanceState?, next: GuidanceState?, frameId: Long,
                                 reason: String, force: Boolean = false) {
        fun describe(state: GuidanceState?): String = if (state == null) "NONE" else
            "${state.phase}/${state.trackingStatus}/target=${state.target != null}/" +
                "h=${state.horizontal}/v=${state.vertical}/zoomLimit=${state.zoomAtLimit}"
        val from = describe(previous)
        val to = describe(next)
        if (force || from != to) PipelineDiagnostics.stateChange(frameId, from, to, reason)
    }

    companion object {
        /** A delayed embedding may verify a historical track box; it never updates the displayed box or its time. */
        const val MAX_IDENTITY_EVIDENCE_AGE_MS = 2500L
        private const val MIN_TRACKING_QUALITY = .55f
        private const val MAX_REGION_POSITION_AGE_MS = 600L
        private const val MAX_SELECTION_FRAME_LAG_MS = 500L
        private const val TAP_REGION_FRACTION = .20f
    }
}
