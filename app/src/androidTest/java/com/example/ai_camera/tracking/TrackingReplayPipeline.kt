package com.example.ai_camera.tracking

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.util.Pools
import com.example.ai_camera.ai.CameraFrameAnalyzer
import com.example.ai_camera.camera.DetachedRgbaImage
import com.example.ai_camera.camera.LatestImageDispatcher
import com.example.ai_camera.guidance.CompositionAdviceController
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.GuidePresentationController
import com.example.ai_camera.guidance.GuidanceEngine
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.guidance.TrackingStatus
import com.example.ai_camera.guidance.hasRecentObservation
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Uses the camera's analyzer, queues, LK, identity and guidance on an upright prerecorded input. */
internal class TrackingReplayPipeline(
    context: Context,
    private val sequence: ReplaySequence,
    private val mode: String,
    private val wallOriginNs: Long,
    private val composition: ReplayCompositionGuidance? = null,
) : AutoCloseable {
    private data class Reading(val state: GuidanceState?, val availableNs: Long, val stage: String)

    private val sourceStartMs = SystemClock.uptimeMillis()
    private val firstTimestampMs = sequence.frames.first().timestampMs
    private val bySensorTime = sequence.frames.associateBy { it.sensorTimestampNs }
    private val bySourceTime = sequence.frames.associateBy { sourceMs(it.timestampMs) }
    private val geometry = GuidanceEngine()
    private val modelAdvice = CompositionAdviceController()
    private val presenter = GuidePresentationController()
    private val readings = mutableListOf<Reading>() // Main-thread fusion and snapshots.
    private val main = Handler(Looper.getMainLooper())
    private val detectorWorker = Executors.newSingleThreadExecutor()
    private val pool = Pools.SynchronizedPool<ByteArray>(3)
    private val geometryDelivery = LatestDelivery<DetectionFrame>(main, ::onGeometry)
    private val flowDelivery = LatestDelivery<TrackingResult>(main, ::onFlow)
    private val tracker = VisualTracker { result ->
        bySensorTime[result.sensorTimestampNs]?.apply {
            flowResultAtNs = SystemClock.elapsedRealtimeNanos()
            flowReason = result.reason
        }
        flowDelivery.post(result)
    }

    private var firstDetection: DetectionFrame? = null
    private var current: GuidanceState? = null
    private var seedId = 0L
    private var seedTrack: Long? = null
    private var provisionalRegion: Long? = null
    private var lastFlowMs = Long.MIN_VALUE
    private var lastFlowInputMs: Long? = null
    private var lastDetectorInputMs: Long? = null
    private var lastReportedObservation: Long? = null
    private var origin: TargetOrigin? = null
    private val unavailable = mutableListOf<String>()
    @Volatile private var selectionId = 0L
    @Volatile private var identityTarget: DetectedObject? = null
    @Volatile private var selected = false
    @Volatile private var regionRequest: TargetAppearanceRequest? = null
    @Volatile private var logicalNowMs = sourceStartMs
    @Volatile private var playbackStartNs = 0L

    private val detector = CameraFrameAnalyzer(context,
        onFrame = { frame ->
            bySensorTime[frame.sensorTimestampNs]?.detections = JSONArray(frame.objects.map { detection ->
                val box = detection.box
                JSONObject().put("label", detection.label).put("score", detection.score.toDouble())
                    .put("bbox", JSONArray(listOf(box.left, box.top, box.width, box.height)))
            })
            geometryDelivery.post(frame)
        },
        onStatus = {},
        requestEpoch = { EPOCH },
        appearancePriority = { identityTarget },
        onTargetAppearance = { frame -> main.post { onRegionAppearance(frame) } },
        observedRegionBox = tracker::observedBoxAt,
        needsIdentityFeatures = { selected },
        onUnavailable = { unavailable.add(it) },
        onIdentityEvidence = { frame -> main.post { onIdentity(frame) } },
    ).apply { setDiagnosticMode(5) }

    private val dispatcher = LatestImageDispatcher(detectorWorker) { image, session, epoch, selection ->
        val owned = image as DetachedRgbaImage
        val record = bySensorTime[image.imageInfo.timestamp]
        record?.detectorStartedAtNs = SystemClock.elapsedRealtimeNanos()
        try {
            detector.analyze(image, session, epoch, owned.capturedAtMs, selection,
                owned.appearanceRequest, owned.recoverySource)
        } finally {
            record?.detectorFinishedAtNs = SystemClock.elapsedRealtimeNanos()
        }
    }

    fun beginPlayback(wallNs: Long) { playbackStartNs = wallNs }

    fun reportOptics(frame: ReplayFrame) {
        if (composition?.beforeFrame(frame, sourceMs(frame.timestampMs)) == true) {
            geometry.onZoomChanged(sequence.frames[frame.index - 1].zoom, frame.zoom)?.let { publish(it, "zoom-report") }
        }
    }

    fun feed(record: ReplayFrame, image: ReplayImage, force: Boolean = false) {
        val ingressNs = SystemClock.elapsedRealtimeNanos()
        if (force) record.scheduledAtNs = ingressNs
        record.ingressAtNs = ingressNs
        val sourceTime = sourceMs(record.timestampMs)
        logicalNowMs = sourceTime
        val detect = force || lastDetectorInputMs?.let { sourceTime - it >= CameraFrameAnalyzer.LIVE_DETECTION_INTERVAL_MS } != false
        val request = regionRequest
        val gray = if (detect || lastFlowInputMs?.let { sourceTime - it >= FLOW_INTERVAL_MS } != false) {
            lastFlowInputMs = sourceTime
            record.flowSubmitted = true
            GrayFrame.copyFrom(image, false, EPOCH, SESSION, sourceTime, frameId = record.index + 1L,
                zoomRatio = record.zoom).also(tracker::submit)
        } else null
        if (detect) {
            lastDetectorInputMs = sourceTime
            record.detectorSubmitted = true
            dispatcher.submit(DetachedRgbaImage.copyFrom(image, sourceTime, request, pool,
                gray?.takeIf { request?.searching == true }), SESSION, EPOCH, selectionId)
        }
    }

    fun tapFirst(first: ReplayFrame, width: Int, height: Int) {
        val detection = checkNotNull(firstDetection) {
            "First-frame detector produced no observation: ${unavailable.joinToString()}"
        }
        check(detection.sensorTimestampNs == first.sensorTimestampNs)
        origin = checkNotNull(geometry.selectSubjectAt(sequence.tapX, sequence.tapY, detection, width, height)) {
            "First-frame tap could not initialize tracking"
        }
        selectionId++
        presenter.selectionStarted()
        val box = checkNotNull(geometry.selectedBox)
        seed(box, detection.sensorTimestampNs)
        provisionalRegion = seedId.takeIf { it != 0L && origin == TargetOrigin.USER_REGION }
        publish(geometry.update(detection, first.zoom, MIN_ZOOM, MAX_ZOOM), "tap")
    }

    private fun onGeometry(frame: DetectionFrame) {
        if (!matches(frame) || nowMs() - frame.timestampMs !in 0..MAX_DETECTOR_AGE_MS) return
        if (composition?.acceptDetectorFrame(frame.timestampMs) == false) return
        if (selectionId == 0L) {
            firstDetection = frame
            return
        }
        if (!selected || geometry.awaitsObjectAppearance(frame)) return
        if (lastFlowMs >= frame.timestampMs && current?.trackingQuality != null) {
            geometry.observeDetectionEvidence(frame)?.let { state ->
                publish(state, "detector-evidence")
                if (state.trackingStatus != TrackingStatus.TRACKING) stopFlow()
            }
        } else {
            acceptDetection(frame, "detector")
        }
    }

    private fun onIdentity(frame: DetectionFrame) {
        if (composition?.zoomSettling == true || !selected || !matches(frame) ||
            nowMs() - frame.timestampMs !in 0..GuidanceEngine.MAX_IDENTITY_EVIDENCE_AGE_MS ||
            frame.objects.none { it.appearance != null }) return
        val state = current
        if (state?.targetOrigin == TargetOrigin.USER_OBJECT && frame.timestampMs > state.observedAtMs &&
            frame.timestampMs > lastFlowMs && nowMs() - frame.timestampMs <= MAX_DETECTOR_AGE_MS) {
            acceptDetection(frame, "detector-appearance")
            return
        }
        geometry.observeDetectionEvidence(frame)?.let { evidence ->
            if (evidence.trackingStatus != TrackingStatus.TRACKING) stopFlow()
            publish(evidence, "detector-evidence")
        }
    }

    private fun onRegionAppearance(frame: TargetAppearanceFrame) {
        if (composition?.zoomSettling == true || !selected || frame.epoch != EPOCH || frame.cameraSessionId != SESSION ||
            frame.selectionId != selectionId || frame.trackId != geometry.currentTrackId ||
            nowMs() - frame.timestampMs !in 0..GuidanceEngine.MAX_IDENTITY_EVIDENCE_AGE_MS) return
        val state = geometry.observeAppearance(frame.trackId, frame.timestampMs, frame.candidates,
            zoom(frame.sensorTimestampNs), MIN_ZOOM, MAX_ZOOM, nowMs = nowMs(), wasSearching = frame.wasSearching,
            onRecoverySeed = { box -> seed(box, frame.sensorTimestampNs, frame.recoverySource) })
        if (state != null) {
            if (state.trackingStatus == TrackingStatus.TRACKING && state.target != null)
                lastFlowMs = maxOf(lastFlowMs, state.observedAtMs)
            publish(state, "region-appearance")
        } else {
            refreshRequest()
        }
    }

    private fun onFlow(result: TrackingResult) {
        if (result.seedId == 0L || result.seedId != seedId || result.epoch != EPOCH ||
            result.cameraSessionId != SESSION) return
        val terminal = result.status == TrackingResult.Status.LOST
        if (composition?.zoomSettling == true && !terminal && result.anchor == null) return
        if (terminal && result.seedId == provisionalRegion) {
            provisionalRegion = null
            selectionId++
            geometry.reset()
            stopFlow()
            presenter.regionTrackingFailed(result.reason == "insufficient_texture")
            publish(null, "seed-failed")
            return
        }
        if (!terminal && nowMs() - result.appUptimeMs !in 0..MAX_FLOW_AGE_MS) return
        if (terminal) {
            seedId = 0L
            seedTrack = null
        }
        val state = geometry.updateTracked(result.box, result.quality, result.appUptimeMs,
            zoom(result.sensorTimestampNs), MIN_ZOOM, MAX_ZOOM)
            ?: return
        if (result.seedId == provisionalRegion && state.trackingStatus == TrackingStatus.TRACKING)
            provisionalRegion = null
        lastFlowMs = result.appUptimeMs
        publish(state, "flow")
    }

    private fun acceptDetection(frame: DetectionFrame, stage: String) {
        val state = geometry.update(frame, zoom(frame.sensorTimestampNs), MIN_ZOOM, MAX_ZOOM)
        val target = state.target
        if (state.trackingStatus == TrackingStatus.TRACKING && target != null &&
            state.targetOrigin != TargetOrigin.USER_REGION && state.observedAtMs == frame.timestampMs &&
            (seedId == 0L || seedTrack != state.trackId) && TrackingGeometry.validBox(target.box)) {
            seed(target.box, frame.sensorTimestampNs)
        }
        publish(state, stage)
    }

    private fun matches(frame: DetectionFrame) =
        frame.requestEpoch == EPOCH && frame.cameraSessionId == SESSION && frame.selectionId == selectionId

    private fun seed(box: NormalizedBox, sensorTimestampNs: Long, recoverySource: GrayFrame? = null) {
        tracker.reset()
        seedId = if (TrackingGeometry.validBox(box)) tracker.seed(box, sensorTimestampNs, EPOCH, SESSION, recoverySource) else 0L
        seedTrack = geometry.currentTrackId
    }

    private fun stopFlow() {
        tracker.reset()
        seedId = 0L
        seedTrack = null
    }

    private fun publish(state: GuidanceState?, stage: String) {
        current = state
        selected = geometry.currentTrackId != null
        identityTarget = geometry.identityTarget
        refreshRequest()
        readings += Reading(state, SystemClock.elapsedRealtimeNanos(), stage)
    }

    private fun refreshRequest() {
        regionRequest = if (provisionalRegion == null) geometry.appearanceRequest()?.copy(flowSeedId = seedId) else null
    }

    private fun zoom(timestampNs: Long) = bySensorTime[timestampNs]?.zoom ?: 1f

    fun compositionReference(frame: ReplayFrame): ReplayCompositionGuidance.Reference? {
        val state = current?.takeIf { it.trackingStatus == TrackingStatus.TRACKING &&
            it.identityUncertainty == null && it.hasRecentObservation(sourceMs(frame.timestampMs)) }
        return composition?.select(frame, tracker.observedAnchorAt(frame.sensorTimestampNs, seedId), state)
    }

    fun sample(record: ReplayFrame, cutoffNs: Long, timestampMs: Long) {
        val reading = readings.lastOrNull { it.availableNs <= cutoffNs }
        val state = reading?.state
        val now = sourceMs(timestampMs)
        val status = state?.trackingStatus ?: TrackingStatus.SEARCHING
        val reliable = status == TrackingStatus.TRACKING && state != null &&
            state.identityUncertainty == null && state.hasRecentObservation(now)
        val observed = state?.let { bySourceTime[it.observedAtMs] }
        val newObservation = reliable && observed != null && observed.sensorTimestampNs != lastReportedObservation
        if (newObservation) lastReportedObservation = observed?.sensorTimestampNs
        val box = state?.target?.box?.takeIf { reliable }
        val planSample = composition?.sample(record, if (reliable) tracker.observedAnchorAt(record.sensorTimestampNs, seedId) else null, state)
        val presentation = planSample?.first ?: presenter.present(
            modelAdvice.reduce(state, null, now, keepSubjectPlacement = true),
            null, now, keepSubjectPlacement = true)
        record.snapshot = JSONObject()
            .put("bbox", box?.let { JSONArray(listOf(it.left, it.top, it.width, it.height)) } ?: JSONObject.NULL)
            .put("trackId", state?.trackId ?: JSONObject.NULL)
            .put("status", status.name)
            .put("targetLabel", state?.target?.label ?: JSONObject.NULL)
            .put("identityUncertainty", state?.identityUncertainty ?: JSONObject.NULL)
            .put("targetMemoryReady", state?.targetMemoryReady == true)
            .put("guidancePhase", presentation.phase.name)
            .put("observedFrameIndex", observed?.index ?: JSONObject.NULL)
            .put("observationAgeMs", observed?.let { timestampMs - it.timestampMs } ?: JSONObject.NULL)
            .put("sampleCutoffAtMs", elapsedMs(wallOriginNs, cutoffNs))
            .put("observationStage", reading?.stage ?: JSONObject.NULL)
            .put("latencyMs", if (newObservation && reading != null && observed != null) {
                elapsedMs(observed.ingressAtNs, reading.availableNs)
            } else JSONObject.NULL)
        planSample?.let { record.snapshot.put(checkNotNull(composition).reportKey, it.second) }
    }

    fun report(setupMs: Double): JSONObject {
        val frames = sequence.frames
        return JSONObject().put("schemaVersion", 1)
            .put("sequenceId", sequence.id).put("fps", sequence.fps).put("mode", mode)
            .put("setupMs", setupMs).put("detectorBackend", detector.detectorBackend ?: JSONObject.NULL)
            .put("initialTargetOrigin", origin?.name ?: JSONObject.NULL)
            .put("frames", JSONArray(frames.map { it.json(wallOriginNs) }))
            .put("schedule", JSONObject().put("inputFrames", frames.size)
                .put("ingressedFrames", frames.count { it.ingressAtNs != 0L })
                .put("scheduleDroppedFrames", frames.count { it.scheduleDropped })
                .put("detectorSubmittedFrames", frames.count { it.detectorSubmitted })
                .put("detectorStartedFrames", frames.count { it.detectorStartedAtNs != 0L })
                .put("detectorGeometryFrames", frames.count { it.detections != null })
                .put("flowSubmittedFrames", frames.count { it.flowSubmitted })
                .put("flowResultFrames", frames.count { it.flowResultAtNs != 0L }))
            .put("runtimeErrors", JSONArray(unavailable))
            .also { result -> composition?.let { result.put(it.reportKey, it.report()) } }
    }

    fun awaitIdle() {
        workerFence()
        mainFence()
        val flowFence = FutureTask { Unit }
        tracker.afterQueuedWork(flowFence)
        flowFence.get(DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        mainFence()
    }

    private fun workerFence() { detectorWorker.submit {}.get(DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS) }

    private fun mainFence() {
        val fence = FutureTask { Unit }
        check(main.post(fence))
        fence.get(DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun sourceMs(timestampMs: Long) = sourceStartMs + (timestampMs - firstTimestampMs)
    private fun nowMs() = if (mode == "realtime" && playbackStartNs != 0L) {
        sourceStartMs + (SystemClock.elapsedRealtimeNanos() - playbackStartNs) / NS_PER_MS
    } else logicalNowMs

    override fun close() {
        composition?.close()
        dispatcher.close()
        tracker.close()
        detectorWorker.submit { detector.close() }
        detectorWorker.shutdown()
        check(detectorWorker.awaitTermination(DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "Detector worker did not stop" }
    }

    private companion object {
        const val EPOCH = 1L
        const val SESSION = 1
        const val MIN_ZOOM = .5f
        const val MAX_ZOOM = 5f
        const val FLOW_INTERVAL_MS = 40L
        const val MAX_FLOW_AGE_MS = 300L
        const val MAX_DETECTOR_AGE_MS = 1_000L
        const val DRAIN_TIMEOUT_SECONDS = 45L
    }
}

/** Mirrors the camera's replaceable geometry and LK delivery before main-thread fusion. */
private class LatestDelivery<T : Any>(private val main: Handler, private val consume: (T) -> Unit) {
    private var pending: T? = null
    private var scheduled = false

    @Synchronized fun post(value: T) {
        pending = value
        if (scheduled) return
        scheduled = true
        main.post {
            val latest = synchronized(this) { pending.also { pending = null; scheduled = false } }
            if (latest != null) consume(latest)
        }
    }
}
