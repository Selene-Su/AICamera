package com.example.ai_camera.guidance

import com.example.ai_camera.camera.formatZoom
import kotlin.math.abs
import kotlin.math.hypot

enum class GuideVisualPhase {
    OFF, SELECT_TARGET, SUBJECT_MISSED, ANALYZING, LEVEL, ALIGN, ZOOM, POSE, SETTLING,
    HOLD_STILL, ALIGNED, RECOVERING, LOST, PAUSED, BASIC,
}
enum class GuideSource { USER_ALIGNMENT, SUBJECT_FRAMING, MODEL_FRAMING, NONE }
data class GuidePoint(val x: Float, val y: Float)

/** All points refer to the upright visible viewport. A crop is never a detector bounding box. */
data class GuidancePresentation(
    val phase: GuideVisualPhase,
    val reticle: GuidePoint = GuidePoint(.5f, .5f),
    val destination: GuidePoint? = null,
    val cropFrame: NormalizedBox? = null,
    val subjectBox: NormalizedBox? = null,
    val message: String,
    val detail: String = "",
    val uncertain: Boolean = false,
    val source: GuideSource = GuideSource.NONE,
    val recommendedZoom: Float? = null,
    val pose: PoseObservation? = null,
    /** Set while a cloud comparison for this plan is verified or awaiting a fresh view check. */
    val filterPlanId: String? = null,
)

/** Both decision routes offer the same action once the photographer has aligned a plan. */
internal fun calibratedCrop(zoom: Float, target: Float): NormalizedBox {
    val margin = (1f - (zoom / target).coerceIn(0.01f, 1f)) * .5f
    return NormalizedBox(margin, margin, 1f - margin, 1f - margin)
}

internal fun calibratedZoom(target: Float, subject: NormalizedBox?, zoom: Float) = GuidancePresentation(
    GuideVisualPhase.ZOOM, cropFrame = calibratedCrop(zoom, target), subjectBox = subject, recommendedZoom = target, source = GuideSource.MODEL_FRAMING,
    message = "调至 ${formatZoom(target)}，让取景范围吻合",
)

/** User-facing guidance remains available independently of the slow aesthetic scorer. Main thread. */
class GuidePresentationController {
    private var rememberedTrack: Long? = null
    private var rememberedBox: NormalizedBox? = null
    private var proposalTrack: Long? = null
    private var proposalWindow: NormalizedBox? = null
    private var proposalSubject: NormalizedBox? = null
    private var proposalAtMs = Long.MIN_VALUE

    private var selectionProblem: String? = null
    private var awaitingObservation = false
    private var selectionObservation: Long? = null
    private var shown: GuidancePresentation? = null
    private var pending: GuidancePresentation? = null
    private var pendingSince = 0L
    private var stableSince: Long? = null
    private var lastObservation: Long? = null
    private var invalidatedThroughMs = Long.MIN_VALUE

    fun regionTrackingFailed(insufficientTexture: Boolean) {
        reset()
        selectionProblem = if (insufficientTexture) "这里纹理较少，请点选有细节的位置"
            else "未能跟住选区，请重新点选"
    }

    /** A tap is confirmed by the next independent frame of the selected object. */
    fun selectionStarted() {
        reset()
        awaitingObservation = true
    }

    fun reset() {
        selectionProblem = null
        awaitingObservation = false
        selectionObservation = null
        resetSteps()
        invalidatedThroughMs = Long.MIN_VALUE
        rememberedTrack = null; rememberedBox = null
        clearProposal()
    }

    fun present(state: GuidanceState?, advice: CompositionAdvice?, nowMs: Long, environment: Boolean = false,
                zoomBlocked: Boolean = false, aiEnabled: Boolean = true, rollDegrees: Float? = null,
                paused: Boolean = false, basic: Boolean = false, pose: PoseObservation? = null,
                keepSubjectPlacement: Boolean = false): GuidancePresentation {
        if (!aiEnabled) { reset(); return GuidancePresentation(GuideVisualPhase.OFF, message = "AI 指引已关闭") }
        if (paused || basic) {
            invalidatedThroughMs = nowMs
            resetSteps()
            clearProposal()
            return if (paused) GuidancePresentation(GuideVisualPhase.PAUSED, message = "辅助已暂停")
                else GuidancePresentation(GuideVisualPhase.BASIC, message = "基础构图 · 九宫格")
        }
        val track = state?.trackId
        if (track != rememberedTrack) {
            rememberedTrack = track; rememberedBox = null
            resetSteps()
            clearProposal()
        }
        val box = state?.target?.box?.takeIf(::legalWindow)
        val observationFresh = state != null && state.hasRecentObservation(nowMs)
        val reliable = state?.trackingStatus == TrackingStatus.TRACKING && state.identityUncertainty == null &&
            box != null && observationFresh && state.observedAtMs > invalidatedThroughMs
        if (zoomBlocked) {
            invalidatedThroughMs = nowMs
            resetSteps()
            clearProposal()
            return GuidancePresentation(GuideVisualPhase.SETTLING,
                message = "正在调整倍率", detail = "倍率稳定后继续对齐", uncertain = true)
        }
        if (reliable) rememberedBox = box
        if (state?.trackingStatus in listOf(TrackingStatus.RECOVERING, TrackingStatus.LOST) ||
            (state?.target != null && !reliable)) {
            resetSteps()
            clearProposal()
            checkNotNull(state)
            invalidatedThroughMs = maxOf(invalidatedThroughMs, state.observedAtMs)
            if (awaitingObservation && state.targetOrigin == TargetOrigin.USER_REGION &&
                state.trackingStatus == TrackingStatus.RECOVERING && state.trackingQuality == null &&
                state.identityUncertainty == null && !state.targetMemoryReady && box != null) {
                return GuidancePresentation(GuideVisualPhase.ANALYZING, subjectBox = box,
                    message = "已选取区域，正在确认能否跟随", uncertain = true)
            }
            return unconfirmedSubject(state, box, nowMs)
        }

        // A confirmed proposal can bridge one missed scoring cycle. Identity/viewport resets clear it.
        val freshAdvice = advice?.takeIf { it.confidence.isFinite() && it.confidence in .65f..1f &&
            it.timestampMs > invalidatedThroughMs && nowMs - it.timestampMs in 0..1200L &&
            (it.trackId == null || it.trackId == track) &&
            (it.referenceSubject == null || (box != null && sameSubject(it.referenceSubject, box))) }
        val freshCrop = (state?.targetFrame ?: freshAdvice?.window)?.takeIf(::legalWindow)
        if (freshCrop != null) {
            proposalTrack = track; proposalWindow = freshCrop
            // Redrawing a held state must not make an old model window fresh again.
            if (freshAdvice != null) {
                proposalAtMs = freshAdvice.timestampMs
                proposalSubject = freshAdvice.referenceSubject ?: box
            } else if (proposalAtMs == Long.MIN_VALUE) {
                proposalAtMs = nowMs
                proposalSubject = box
            }
        }
        val crop = proposalWindow?.takeIf { proposalTrack == track && nowMs - proposalAtMs in 0..1800L &&
            (proposalSubject == null || (box != null && sameSubject(checkNotNull(proposalSubject), box))) }

        if (!reliable) {
            resetSteps()
            return GuidancePresentation(if (selectionProblem != null) GuideVisualPhase.SUBJECT_MISSED else GuideVisualPhase.SELECT_TARGET,
                cropFrame = if (environment) crop else null,
                message = selectionProblem ?: if (environment) "点选想保留的景物" else "点选想拍的人物、物体或景物")
        }
        val current = checkNotNull(state)
        val currentBox = checkNotNull(box)
        selectionProblem = null
        val observation = current.observedAtMs
        // A UI redraw can reuse an observation. Only consecutive camera observations advance a step.
        if (lastObservation?.let { observation < it || observation - it > MAX_GAP_MS } == true) resetSteps()
        if (awaitingObservation) {
            val initial = selectionObservation ?: observation.also { selectionObservation = it }
            if (observation <= initial) return GuidancePresentation(GuideVisualPhase.ANALYZING,
                subjectBox = currentBox, message = when {
                    current.targetOrigin == TargetOrigin.USER_REGION -> "已跟住所选区域，正在计算构图"
                    current.target?.label == "person" -> "已识别人物，正在计算构图"
                    else -> "已识别主体，正在计算构图"
                })
            awaitingObservation = false
        }
        val roll = rollDegrees?.takeIf { it.isFinite() }
        val validPose = pose?.takeIf { it.matches(current, nowMs) }
        if ((shown?.phase == GuideVisualPhase.LEVEL && roll == null) ||
            (shown?.phase == GuideVisualPhase.POSE && validPose == null)) resetSteps()
        lastObservation = observation
        val modelWindow = current.targetFrame?.takeIf { current.phase == GuidancePhase.CENTERING && legalWindow(it) }
        val target = modelWindow ?: currentBox
        val destination = if (modelWindow == null && keepSubjectPlacement) GuidePoint(.5f, .5f)
            else GuidePoint(target.centerX, target.centerY)
        val source = if (modelWindow == null) GuideSource.USER_ALIGNMENT else GuideSource.MODEL_FRAMING
        val proposal = nextInstruction(current, currentBox, crop, destination, source, roll, validPose)
        return confirmStep(proposal, observation, destination, abs(roll ?: 0f) >= LEVEL_INTERRUPT_DEG)
    }

    private fun unconfirmedSubject(state: GuidanceState, box: NormalizedBox?, nowMs: Long): GuidancePresentation {
        val reason = state.identityUncertainty
        val recentBox = (box ?: rememberedBox)?.takeIf { nowMs - state.observedAtMs in 0..MAX_GAP_MS }
        if (reason?.endsWith("recovery_window_expired") == true || (state.trackingStatus == TrackingStatus.LOST &&
                state.targetMemoryReady && nowMs - state.observedAtMs > 10_000L)) {
            return GuidancePresentation(GuideVisualPhase.LOST, uncertain = true,
                message = if (state.targetMemoryReady) "已保留主体记忆，请点选继续" else "自动找回已暂停，请点选继续",
                detail = "自动找回的 10 秒窗口已到期，请重新点选原主体以继续锁定")
        }
        if (state.trackingStatus == TrackingStatus.LOST) {
            return GuidancePresentation(GuideVisualPhase.LOST, uncertain = true,
                message = if (state.targetMemoryReady) "已记住主体，正在找回" else "暂时跟丢主体，请重新点选",
                detail = if (state.targetMemoryReady) "请将原主体移回取景范围" else "轻点原主体，重新开始构图")
        }
        if (reason == "identity_refresh_due") {
            return GuidancePresentation(GuideVisualPhase.ANALYZING, subjectBox = recentBox, uncertain = true,
                message = "正在核对主体外观，请保持取景")
        }
        if (reason == "region_awaiting_live_position" ||
            (state.trackingStatus == TrackingStatus.TRACKING && reason == null) ||
            (reason == "detector_observation_missing" && recentBox != null)) {
            return GuidancePresentation(GuideVisualPhase.ANALYZING,
                subjectBox = recentBox.takeIf { reason == "detector_observation_missing" }, uncertain = true,
                message = "正在等待新的主体位置，请保持取景")
        }
        return GuidancePresentation(GuideVisualPhase.RECOVERING, uncertain = true,
            message = "正在确认主体，请保持取景", detail = "保持原主体可见，确认后继续跟随")
    }

    private fun nextInstruction(state: GuidanceState, box: NormalizedBox, crop: NormalizedBox?,
                                destination: GuidePoint, source: GuideSource, roll: Float?,
                                pose: PoseObservation?): GuidancePresentation {
        val previous = shown
        val distance = hypot(destination.x - .5f, destination.y - .5f)
        val moveNeeded = distance > if (state.phase == GuidancePhase.CENTERING) .015f else .055f
        val targetZoom = state.recommendedZoom
        val zoomNeeded = state.phase == GuidancePhase.ZOOMING && targetZoom.isFinite() && targetZoom > 0f &&
            state.currentZoom.isFinite() && state.currentZoom > 0f && abs(targetZoom / state.currentZoom - 1f) > .08f
        val tilt = abs(roll ?: 0f)
        val levelNeeded = tilt > if (previous?.phase == GuideVisualPhase.LEVEL) LEVEL_EXIT_DEG else LEVEL_ENTER_DEG
        // While the user is executing a move or zoom, a modest wrist tilt can wait its turn.
        val continueCurrent = (previous?.phase == GuideVisualPhase.ALIGN && moveNeeded && !zoomNeeded) ||
            (previous?.phase == GuideVisualPhase.ZOOM && zoomNeeded)
        if (levelNeeded && (!continueCurrent || tilt >= LEVEL_INTERRUPT_DEG)) {
            return GuidancePresentation(GuideVisualPhase.LEVEL, subjectBox = box,
                message = "轻轻转动手机，让两条水平线重合")
        }
        if (zoomNeeded) {
            val inset = (1f - (state.currentZoom / targetZoom).coerceIn(.01f, 1f)) / 2f
            return GuidancePresentation(GuideVisualPhase.ZOOM, subjectBox = box,
                cropFrame = NormalizedBox(inset, inset, 1f - inset, 1f - inset),
                message = "调至 ${formatZoom(targetZoom)}，让取景范围吻合",
                recommendedZoom = targetZoom, source = if (state.compositionAnalysis == null)
                    GuideSource.MODEL_FRAMING else GuideSource.SUBJECT_FRAMING)
        }
        if (moveNeeded) {
            return GuidancePresentation(GuideVisualPhase.ALIGN, destination = destination, cropFrame = crop,
                subjectBox = box, message = "请对准彩色圆环", detail = direction(destination), source = source)
        }
        if (pose?.cue != null) {
            return GuidancePresentation(GuideVisualPhase.POSE, subjectBox = box, pose = pose, message = pose.cue.instruction)
        }
        return GuidancePresentation(GuideVisualPhase.HOLD_STILL, destination = destination,
            cropFrame = crop, subjectBox = box, message = "保持一下，正在确认构图", source = source)
    }

    private fun direction(point: GuidePoint): String {
        val dx = point.x - .5f
        val dy = point.y - .5f
        val horizontal = when { dx < -.035f -> "左"; dx > .035f -> "右"; else -> "" }
        val vertical = when { dy < -.035f -> "上"; dy > .035f -> "下"; else -> "" }
        val toward = horizontal + vertical
        return if (toward.isEmpty()) "让白点与彩环重合" else "向${toward}移动手机，让白点与彩环重合"
    }

    private fun confirmStep(proposal: GuidancePresentation, observation: Long,
                            liveDestination: GuidePoint, severeTilt: Boolean): GuidancePresentation {
        val previous = shown
        if (previous == null && proposal.phase == GuideVisualPhase.LEVEL) {
            if (pending?.phase != GuideVisualPhase.LEVEL) {
                pending = proposal
                pendingSince = observation
            }
            if (observation - pendingSince < STEP_CHANGE_MS) return GuidancePresentation(
                GuideVisualPhase.ANALYZING, subjectBox = proposal.subjectBox, message = "正在确认构图")
        }
        if (previous != null && !sameInstruction(previous, proposal)) {
            if (proposal.phase == GuideVisualPhase.ALIGN && previous.phase in listOf(GuideVisualPhase.HOLD_STILL, GuideVisualPhase.ALIGNED)) {
                // A newly measured offset immediately invalidates the centered instruction.
                pending = null
                stableSince = null
                shown = proposal
                return proposal
            }
            if (previous.phase == GuideVisualPhase.HOLD_STILL) stableSince = null
            if (pending?.let { sameInstruction(it, proposal) } != true) {
                pending = proposal
                pendingSince = observation
            }
            val dwell = if (previous.phase == GuideVisualPhase.ALIGNED) LEAVE_READY_MS else STEP_CHANGE_MS
            if (observation - pendingSince < dwell) {
                // Debounce the change of phase while the ring follows the current two-dimensional target.
                if (previous.phase == GuideVisualPhase.ALIGN && proposal.phase == GuideVisualPhase.HOLD_STILL)
                    return previous.copy(subjectBox = proposal.subjectBox,
                    destination = liveDestination, detail = direction(liveDestination), cropFrame = null)
                val smallTiltAtCenter = proposal.phase == GuideVisualPhase.LEVEL && !severeTilt &&
                    hypot(liveDestination.x - .5f, liveDestination.y - .5f) <= .055f
                if (previous.phase == GuideVisualPhase.ZOOM || previous.phase == GuideVisualPhase.ALIGN ||
                    (previous.phase == GuideVisualPhase.ALIGNED && !smallTiltAtCenter)) {
                    stableSince = null
                    return GuidancePresentation(GuideVisualPhase.ANALYZING, subjectBox = proposal.subjectBox,
                        message = "正在确认构图")
                }
                return previous.copy(subjectBox = proposal.subjectBox, cropFrame = null, recommendedZoom = null)
            }
            stableSince = null
        }
        pending = null
        val confirmed = when {
            proposal.phase == GuideVisualPhase.HOLD_STILL -> {
                val since = stableSince ?: observation.also { stableSince = it }
                if (observation - since >= READY_HOLD_MS)
                    proposal.copy(phase = GuideVisualPhase.ALIGNED, message = "已对齐，可以拍摄") else proposal
            }
            previous?.phase == GuideVisualPhase.ZOOM && sameInstruction(previous, proposal) ->
                previous.copy(subjectBox = proposal.subjectBox)
            else -> proposal
        }
        if (confirmed.phase != GuideVisualPhase.ALIGNED && confirmed.phase != GuideVisualPhase.HOLD_STILL) stableSince = null
        shown = confirmed
        return confirmed
    }

    private fun sameInstruction(a: GuidancePresentation, b: GuidancePresentation): Boolean {
        if (a.phase == GuideVisualPhase.ALIGNED && b.phase == GuideVisualPhase.HOLD_STILL) return true
        if (a.phase != b.phase) return false
        return when (a.phase) {
            GuideVisualPhase.POSE -> a.pose?.cue == b.pose?.cue
            GuideVisualPhase.ZOOM -> a.recommendedZoom != null && b.recommendedZoom != null &&
                abs(b.recommendedZoom / a.recommendedZoom - 1f) <= .08f
            else -> true
        }
    }

    private fun resetSteps() {
        shown = null
        pending = null
        stableSince = null
        lastObservation = null
    }

    private companion object {
        const val LEVEL_ENTER_DEG = 5.5f
        const val LEVEL_EXIT_DEG = 2.5f
        const val LEVEL_INTERRUPT_DEG = 12f
        const val STEP_CHANGE_MS = 300L
        const val LEAVE_READY_MS = 500L
        const val READY_HOLD_MS = 450L
        const val MAX_GAP_MS = 600L
    }

    private fun clearProposal() {
        proposalTrack = null; proposalWindow = null; proposalSubject = null; proposalAtMs = Long.MIN_VALUE
    }
    private fun sameSubject(reference: NormalizedBox, current: NormalizedBox): Boolean =
        abs(reference.centerX - current.centerX) <= .035f && abs(reference.centerY - current.centerY) <= .035f &&
            abs(reference.width - current.width) <= .04f && abs(reference.height - current.height) <= .04f
}

internal fun legalWindow(box: NormalizedBox): Boolean = listOf(box.left, box.top, box.right, box.bottom).all { it.isFinite() } &&
    box.left >= 0f && box.top >= 0f && box.right <= 1f && box.bottom <= 1f && box.width > 0f && box.height > 0f
