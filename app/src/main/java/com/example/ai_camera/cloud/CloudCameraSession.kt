package com.example.ai_camera.cloud

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.ai_camera.camera.PhotoLook
import com.example.ai_camera.camera.CameraState
import com.example.ai_camera.camera.formatZoom
import com.example.ai_camera.filter.recommendation.SceneFeatures
import com.example.ai_camera.filter.render.CloudFilterTrials
import com.example.ai_camera.guidance.*
import com.example.ai_camera.tracking.TrackedAnchor
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot

/** Main-thread session. Each upload owns one immutable camera frame and one cancelable HTTP call. */
internal class CloudCameraSession(context: Context, private val baseUrl: String,
    private val current: (DetectionFrame, Long) -> Boolean, private val refresh: () -> Unit,
    private val publishLooks: (List<SelectedLook>) -> Unit,
    private val onTeamLoginRequired: (() -> Unit)? = null) : AutoCloseable {
    private enum class Stage {
        LOCKING, PLANNING, ALIGNING, ZOOM, APPLYING, EXPOSURE, FILTERING, READY,
        REFRAME, PLAN_ERROR, ZOOM_ERROR, FILTER_ERROR
    }
    @Volatile private var stage = Stage.LOCKING
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool()
    var teamUserId: String? = null
    private val appContext = context.applicationContext
    private val joint = CloudBackendSettings.jointEnabled(context)
    private val samplePending = AtomicBoolean()
    private val instance = UUID.randomUUID().toString()
    private data class Reference(val frame: DetectionFrame, val track: Long, val anchor: TrackedAnchor,
                                 val binding: CloudBinding, val identity: CloudRequestIdentity,
                                 val min: Float, val max: Float)
    private var reference: Reference? = null
    private var answer: PlanAnswer? = null
    private var geometry: CloudCropGeometry? = null
    private var call: CloudCameraApi? = null
    private var requestDeadline: Runnable? = null
    private var planRevision = 0L
    private var zoomAttempt = 0L
    private var latestAnchor: TrackedAnchor? = null
    private var latestObservation = -1L
    private var lockedSince = -1L
    var calibrated = false
        private set
    private var alignedSince = -1L
    private var exposureAfter = -1L
    private var lastLuma: Float? = null
    private var lastVerifiedViewMs = -1L
    private var reason = ""
    private var replans = 0
    @Volatile private var revision = 0L
    private var closed = false
    private var hasLooks = false
    private class Comparison(val signature: ViewSignature, var selected: List<SelectedLook>? = null)
    private var comparison: Comparison? = null

    /** Small RGB block averages from the unfiltered upload. No full frame survives the request. */
    private class ViewSignature(image: Bitmap, val luma: Float, val look: PhotoLook, val flip: Boolean) {
        private val width = image.width
        private val height = image.height
        private val pixels = IntArray(12 * 12) { index ->
            var red = 0; var green = 0; var blue = 0
            for (dy in 0..2) for (dx in 0..2) {
                val x = ((index % 12 * 6 + dx * 2 + 1) * width / 72).coerceAtMost(width - 1)
                val y = ((index / 12 * 6 + dy * 2 + 1) * height / 72).coerceAtMost(height - 1)
                val rgb = image.getPixel(x, y)
                red += rgb ushr 16 and 255; green += rgb ushr 8 and 255; blue += rgb and 255
            }
            (red / 9 shl 16) or (green / 9 shl 8) or (blue / 9)
        }
        fun matches(other: ViewSignature): Boolean {
            if (width != other.width || height != other.height || look != other.look || flip != other.flip ||
                abs(luma - other.luma) > .045f) return false
            var sum = 0
            var changed = 0
            for (i in pixels.indices) {
                var largest = 0
                for (shift in 0..16 step 8) {
                    val delta = abs((pixels[i] ushr shift and 255) - (other.pixels[i] ushr shift and 255))
                    sum += delta
                    largest = maxOf(largest, delta)
                }
                if (largest > 32) changed++
            }
            return sum <= pixels.size * 3 * 12 && changed <= pixels.size / 10
        }
    }

    @Volatile private var nextViewCheckMs = 0L
    val wantsSample get() = stage == Stage.LOCKING || stage == Stage.EXPOSURE ||
        (stage == Stage.READY && SystemClock.uptimeMillis() >= nextViewCheckMs)
    val expectsZoom get() = stage == Stage.ZOOM
    val applyingZoomSessionId get() = reference?.frame?.cameraSessionId.takeIf { stage == Stage.APPLYING }

    /** Called on analyzer worker, with a same-frame tracker observation and unfiltered upright pixels. */
    fun offer(source: Bitmap, frame: DetectionFrame, anchor: TrackedAnchor, box: NormalizedBox,
              track: Long, label: String, state: CameraState, scene: SceneFeatures, look: PhotoLook,
              origin: TargetOrigin = TargetOrigin.USER_OBJECT) {
        if (!wantsSample || !samplePending.compareAndSet(false, true)) return
        val stamp = revision
        val image = try { checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false)) }
            catch (error: Throwable) { samplePending.set(false); throw error }
        main.post {
            samplePending.set(false)
            var transferred = false
            try {
                if (closed || stamp != revision || !current(frame, track) ||
                    SystemClock.uptimeMillis() - frame.timestampMs !in 0..1500L ||
                    frame.timestampMs != scene.timestampMs) return@post
                val flip = state.isFrontFacing && !state.mirrorSelfie
                if (stage == Stage.LOCKING && scene.deviceStable && latestAnchor?.seedId == anchor.seedId &&
                    lockedSince >= 0 && frame.timestampMs - lockedSince >= 350L) {
                    val binding = CloudBinding("$instance-${frame.selectionId}-$track",
                        "ref-${frame.sensorTimestampNs}", "v1-${frame.cameraSessionId}-${image.width}x${image.height}-$flip")
                    val identity = CloudRequestIdentity(instance, UUID.randomUUID().toString(), ++planRevision)
                    val ref = Reference(frame.copy(objects = emptyList()), track, anchor, binding, identity, state.minZoom, state.maxZoom)
                    reference = ref
                    stage = Stage.PLANNING
                    transferred = true
                    launch(image, ref, filterRequest = false, run = { api ->
                        api.plan(binding, image, box, anchor.point, anchor.zoomRatio, ref.min, ref.max, label, flip,
                            identity, origin, state.isFrontFacing && state.mirrorSelfie, appContext.takeIf { joint }, look,
                            state.captureViewportShortSide)
                    }) { result ->
                        answer = result
                        val rect = result.crop
                        when {
                            result.reasonCode in CloudCameraApi.DEGRADED -> {
                                reason = result.reason
                                stage = Stage.PLAN_ERROR
                            }
                            rect == null -> {
                                reason = result.reason
                                stage = Stage.REFRAME
                            }
                            else -> {
                                geometry = checkNotNull(CloudCropGeometry.create(rect, anchor, anchor.zoomRatio, ref.min, ref.max)) {
                                    "取景和设备倍率不匹配"
                                }
                                stage = Stage.ALIGNING
                            }
                        }
                    }
                } else if (stage == Stage.READY) {
                    nextViewCheckMs = SystemClock.uptimeMillis() + 1_500L
                    if (scene.deviceStable && comparison?.signature?.matches(ViewSignature(image, scene.meanLuma, look, flip)) == false) {
                        // A subject can stay in place while the light changes. Confirm again on a newer frame.
                        hideLooks()
                        lastLuma = scene.meanLuma
                        exposureAfter = frame.timestampMs
                        stage = Stage.EXPOSURE
                        refresh()
                    }
                } else if (stage == Stage.EXPOSURE && frame.timestampMs > exposureAfter) {
                    val ref = reference ?: return@post
                    val plan = geometry ?: return@post
                    if (track != ref.track || latestAnchor?.seedId != anchor.seedId) return@post
                    if (abs(frame.timestampMs - latestObservation) > 650L) return@post
                    if (!calibrated || !atZoom(anchor.zoomRatio, plan.targetZoom)) return@post
                    val previous = lastLuma
                    lastLuma = scene.meanLuma
                    if (!scene.deviceStable || previous == null || abs(previous - scene.meanLuma) > .035f) return@post
                    lastVerifiedViewMs = frame.timestampMs
                    val signature = ViewSignature(image, scene.meanLuma, look, flip)
                    val retained = comparison
                    if (retained != null && retained.signature.matches(signature)) {
                        stage = if (retained.selected == null) Stage.FILTERING else Stage.READY
                        refresh()
                        return@post
                    }
                    if (retained != null) abandonLooks()
                    val submitted = Comparison(signature)
                    comparison = submitted
                    val accepted = checkNotNull(answer)
                    if (accepted.proposals.isEmpty()) {
                        submitted.selected = originalLook()
                        stage = Stage.READY
                        refresh()
                        return@post
                    }
                    val frameId = "post-${frame.sensorTimestampNs}"
                    val identity = ref.identity.copy(requestId = UUID.randomUUID().toString())
                    stage = Stage.FILTERING
                    transferred = true
                    launch(image, ref, filterRequest = true, run = { api ->
                        val pixels = CloudCameraApi.photoOrientation(image, flip)
                        val batch = try {
                            CloudFilterTrials(appContext).use { it.render(pixels, accepted.proposals, look) }
                        } finally { if (pixels !== image) pixels.recycle() }
                        if (batch.trials.size < 2) FilterAnswer(originalLook(), "", "")
                        else api.filters(ref.binding, identity, accepted.planId, frameId, batch, box, anchor.zoomRatio, flip)
                    }) { result ->
                        val selected = when {
                            result.reasonCode == "FILTER_UNCERTAIN" -> originalLook("试片效果难以区分，可保留原色或手动选择")
                            result.reasonCode == "ORIGINAL_ONLY" -> originalLook()
                            else -> result.looks
                        }
                        if (selected.isEmpty()) {
                            comparison = null
                            reason = result.reason.ifBlank {
                                when (result.reasonCode) {
                                    "UPSTREAM_TIMEOUT" -> "滤镜比较超时，可保留原色或直接拍摄"
                                    "UPSTREAM_RATE_LIMITED" -> "云端请求较多，可稍后重试或直接拍摄"
                                    "INVALID_MODEL_OUTPUT" -> "滤镜结果无法校验，可保留原色或直接拍摄"
                                    else -> "暂时无法比较滤镜，可保留原色"
                                }
                            }
                            stage = Stage.FILTER_ERROR
                        } else {
                            submitted.selected = selected
                            if (stage == Stage.FILTERING) stage = Stage.READY
                        }
                    }
                }
            } finally { if (!transferred) image.recycle() }
        }
    }

    private fun originalLook(message: String = "此画面保留原色，可手动选择滤镜") =
        listOf(SelectedLook(CloudFilterTrials.originalRecipe(), message, automatic = false))

    private fun <T> launch(image: Bitmap, ref: Reference, filterRequest: Boolean,
                           run: (CloudCameraApi) -> T, accept: (T) -> Unit) {
        val api = CloudCameraApi(baseUrl, appContext, teamUserId)
        call = api
        val stamp = revision
        val deadline = Runnable {
            if (!closed && revision == stamp && call === api && reference === ref) {
                cancelCall()
                failRequest(filterRequest, SocketTimeoutException())
                refresh()
            }
        }
        requestDeadline = deadline
        main.postDelayed(deadline, if (filterRequest) CloudCameraApi.FILTER_TIMEOUT_MS else
            CloudCameraApi.PLAN_TIMEOUT_MS + if (joint) CloudCameraApi.FILTER_TIMEOUT_MS else 0L)
        executor.execute {
            val start = SystemClock.elapsedRealtime()
            val result = try { runCatching { run(api) } } finally { image.recycle() }
            main.post {
                if (!closed && revision == stamp && call === api && reference === ref) {
                    main.removeCallbacks(deadline)
                    requestDeadline = null
                    call = null
                    if (!current(ref.frame, ref.track)) {
                        reset()
                        refresh()
                        return@post
                    }
                    // Zoom uses the same session and selection, even after fresh tracker observations.
                    result.mapCatching(accept).onFailure { error ->
                        failRequest(filterRequest, error)
                        Log.w("CloudCamera", "request failed after ${SystemClock.elapsedRealtime() - start} ms: ${error.javaClass.simpleName}, HTTP ${(error as? CloudHttpException)?.status}")
                    }
                    refresh()
                }
            }
        }
        refresh()
    }

    private fun failRequest(filterRequest: Boolean, error: Throwable) {
        val status = (error as? CloudHttpException)?.status
        if (status == 401 && teamUserId != null && baseUrl == TeamAccountStore.address(appContext) && onTeamLoginRequired != null) {
            onTeamLoginRequired.invoke()
            return
        }
        val filterFailure = filterRequest && status != 409
        comparison = null
        stage = if (filterFailure) Stage.FILTER_ERROR else Stage.PLAN_ERROR
        val operation = if (filterFailure) "滤镜比较" else "云端构图"
        reason = CloudBackendSettings.failureMessage(error, baseUrl, operation)
    }

    fun observe(anchor: TrackedAnchor?, timestamp: Long) {
        if (timestamp < latestObservation) return
        if (timestamp - latestObservation > 650L || anchor?.seedId != latestAnchor?.seedId) {
            alignedSince = -1L
            lockedSince = -1L
        }
        if (anchor == null) lockedSince = -1L
        else if (lockedSince < 0) lockedSince = timestamp
        latestAnchor = anchor
        latestObservation = timestamp
    }

    fun onZoomRequested(): Long {
        if (comparison != null) abandonLooks()
        stage = Stage.APPLYING
        alignedSince = -1L
        lastLuma = null
        return ++zoomAttempt
    }

    /** A slow anchor recovery must not turn an acknowledged lens position into a zoom failure. */
    fun onZoomTimeout(attempt: Long, completedZoom: Float?): Boolean {
        val target = geometry?.targetZoom
        if (completedZoom != null && target != null && atZoom(completedZoom, target)) return false
        return onZoomFailed(attempt)
    }

    fun onZoomFailed(attempt: Long): Boolean {
        if (stage != Stage.APPLYING || attempt != zoomAttempt) return false
        stage = Stage.ZOOM_ERROR
        reason = "相机未达到建议倍率"
        return true
    }

    /** A failed filter comparison can reuse the accepted geometry after a fresh stability check. */
    fun retryFailedRequest(): Boolean {
        when (stage) {
            Stage.PLAN_ERROR, Stage.REFRAME -> reset()
            Stage.FILTER_ERROR, Stage.ZOOM_ERROR -> {
                alignedSince = -1L
                lastLuma = null
                stage = Stage.ALIGNING
            }
            else -> return false
        }
        refresh()
        return true
    }

    fun present(subject: GuidanceState?, now: Long, zoom: Float, settling: Boolean): GuidancePresentation {
        val box = subject?.target?.box
        fun retainedPlan() = answer?.planId.takeIf { comparison?.selected != null }
        fun show(phase: GuideVisualPhase, message: String, detail: String = "", uncertain: Boolean = false) =
            GuidancePresentation(phase, subjectBox = box, message = message, detail = detail, uncertain = uncertain,
                filterPlanId = if (phase == GuideVisualPhase.ALIGNED || phase == GuideVisualPhase.RECOVERING ||
                    phase == GuideVisualPhase.HOLD_STILL) retainedPlan() else null)
        if (settling) {
            alignedSince = -1L
            lastLuma = null
            return show(GuideVisualPhase.SETTLING, "正在调整倍率", uncertain = true)
        }
        if (stage == Stage.PLAN_ERROR || stage == Stage.ZOOM_ERROR || stage == Stage.FILTER_ERROR) {
            return show(GuideVisualPhase.PAUSED, reason, "点按重试，或直接拍摄")
        }
        val target = geometry?.targetZoom
        if (calibrated && stage != Stage.APPLYING && target != null && !atZoom(zoom, target)) {
            if (comparison != null) abandonLooks()
            stage = Stage.ZOOM
            return calibratedZoom(target, box, zoom)
        }
        if (subject == null) return show(GuideVisualPhase.RECOVERING, "正在确认主体位置，指引已暂停", uncertain = true)
        val reliable = subject.trackingStatus == TrackingStatus.TRACKING && subject.identityUncertainty == null &&
            subject.hasRecentObservation(now)
        // Rendering and VLM comparison can outlast a few LK updates. Hide guidance during
        // that gap and recheck the same anchor, crop and zoom before showing any recommendation.
        if ((stage == Stage.FILTERING || stage == Stage.READY) &&
            (subject.trackingStatus == TrackingStatus.LOST || now - lastVerifiedViewMs > 2_500L)) {
            hideLooks()
            stage = Stage.ALIGNING
            alignedSince = -1L
            lastLuma = null
        }
        if (!reliable || latestAnchor == null || now - latestObservation !in 0..650L) {
            hideLooks()
            alignedSince = -1L
            lockedSince = -1L
            lastLuma = null
            return show(GuideVisualPhase.RECOVERING, "正在确认主体位置，指引已暂停", uncertain = true)
        }
        when (stage) {
            Stage.LOCKING -> return show(GuideVisualPhase.ANALYZING, "请稳住相机，准备参考帧")
            Stage.PLANNING -> return show(GuideVisualPhase.ANALYZING, "正在比较云端取景方案，可直接拍摄")
            Stage.REFRAME -> return show(GuideVisualPhase.PAUSED, reason.ifBlank { "请重新取景" }, "调整取景后点重新分析")
            else -> Unit
        }

        val model = geometry ?: return show(GuideVisualPhase.ANALYZING, "正在获取取景范围")
        val anchor = checkNotNull(latestAnchor)
        if (stage == Stage.APPLYING && (!atZoom(zoom, model.targetZoom) || !atZoom(anchor.zoomRatio, model.targetZoom))) {
            return show(GuideVisualPhase.SETTLING, "等待相机倍率生效", uncertain = true)
        }
        if (stage == Stage.APPLYING) stage = Stage.ALIGNING
        val crop = model.project(anchor, anchor.zoomRatio)
        if ((!calibrated && crop == null) || subject.trackId != reference?.track) {
            invalidateGeometry()
            return show(GuideVisualPhase.RECOVERING, "视角或主体位置已变化，请稳住重新取景", uncertain = true)
        }
        if (!atZoom(zoom, anchor.zoomRatio)) {
            alignedSince = -1L
            return show(GuideVisualPhase.SETTLING, "等待相机倍率生效", uncertain = true)
        }
        val destination = crop?.let { GuidePoint(it.centerX, it.centerY) }
        if (!calibrated && crop != null && !centered(crop)) {
            if (comparison != null) abandonLooks()
            stage = Stage.ALIGNING
            alignedSince = -1L
            lastLuma = null
            return GuidancePresentation(GuideVisualPhase.ALIGN, destination = destination, cropFrame = crop, subjectBox = box,
                recommendedZoom = model.targetZoom, message = "对准彩环，建议取景 ${formatZoom(model.targetZoom)}", detail = answer?.reason.orEmpty(), source = GuideSource.MODEL_FRAMING)
        }
        if (atZoom(zoom, model.targetZoom)) lastVerifiedViewMs = latestObservation
        if (alignedSince < 0L) alignedSince = latestObservation
        if (!calibrated && latestObservation - alignedSince < 450L) {
            return GuidancePresentation(GuideVisualPhase.ALIGN, destination = destination, cropFrame = crop,
                subjectBox = box, recommendedZoom = model.targetZoom, message = "保持一下，正在确认对齐", source = GuideSource.MODEL_FRAMING,
                filterPlanId = retainedPlan())
        }
        calibrated = true
        if (!atZoom(zoom, model.targetZoom)) {
            stage = Stage.ZOOM
            return calibratedZoom(model.targetZoom, box, zoom)
        }
        if (stage != Stage.FILTERING && stage != Stage.READY && stage != Stage.EXPOSURE) {
            stage = Stage.EXPOSURE
            exposureAfter = latestObservation
            lastLuma = null
        }
        return when (stage) {
            Stage.READY -> {
                if (!hasLooks) comparison?.selected?.let { hasLooks = true; publishLooks(it) }
                show(GuideVisualPhase.ALIGNED, if (comparison?.selected?.firstOrNull()?.automatic == false)
                    "可保留原色，或手动选择滤镜" else "已对齐，可以拍摄或试选滤镜")
            }
            Stage.FILTERING -> show(GuideVisualPhase.ANALYZING, "正在比较实际滤镜效果，可直接拍摄")
            else -> show(GuideVisualPhase.HOLD_STILL, "请稳住相机，等待画面与曝光稳定")
        }
    }

    fun onLookChanged() {
        if (joint && stage == Stage.PLANNING) {
            reset()
            refresh()
            return
        }
        if (comparison != null || stage == Stage.EXPOSURE) {
            revision++
            abandonLooks()
            stage = Stage.ALIGNING
            lastLuma = null
            alignedSince = -1L
        }
    }

    private fun centered(rect: NormalizedBox) = hypot(rect.centerX - .5f, rect.centerY - .5f) <= .032f
    private fun atZoom(actual: Float, target: Float) = abs(actual / target - 1f) <= .012f

    private fun abandonLooks() {
        cancelCall()
        comparison = null
        hideLooks()
    }

    private fun hideLooks() {
        if (hasLooks) { hasLooks = false; publishLooks(emptyList()) }
    }

    private fun cancelCall() {
        requestDeadline?.let(main::removeCallbacks)
        requestDeadline = null
        val obsolete = call
        call = null
        obsolete?.cancel(executor)
    }

    private fun invalidateGeometry() {
        val count = replans + 1
        reset()
        replans = count
        if (count > 1) {
            stage = Stage.REFRAME
            reason = "当前视角变化较大，请重新选择主体"
        }
    }

    fun reset() {
        calibrated = false
        revision++
        abandonLooks()
        reference = null
        answer = null
        geometry = null
        latestAnchor = null
        latestObservation = -1L
        lastVerifiedViewMs = -1L
        alignedSince = -1L
        lockedSince = -1L
        lastLuma = null
        replans = 0
        stage = Stage.LOCKING
    }

    override fun close() {
        reset()
        closed = true
        executor.shutdown()
    }

    companion object {
        const val ZOOM_TIMEOUT_MS = 5_000L
    }
}
