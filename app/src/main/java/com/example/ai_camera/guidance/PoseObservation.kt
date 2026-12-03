package com.example.ai_camera.guidance

import kotlin.math.abs
import kotlin.math.hypot

enum class PoseCue(val instruction: String) {
    SHOULDERS("肩膀放松，让两侧肩线接近水平"),
    HEAD("头部轻轻侧转"),
}

data class PoseObservation(
    val trackId: Long,
    val timestampMs: Long,
    val subject: NormalizedBox,
    val nose: GuidePoint,
    val leftShoulder: GuidePoint,
    val rightShoulder: GuidePoint,
    val cue: PoseCue?,
) {
    fun matches(state: GuidanceState, nowMs: Long): Boolean {
        val target = state.target ?: return false
        val box = target.box
        return target.label == "person" && state.targetOrigin == TargetOrigin.USER_OBJECT &&
            state.trackId == trackId && nowMs - timestampMs in 0..800L &&
            abs(box.centerX - subject.centerX) < .08f && abs(box.centerY - subject.centerY) < .08f &&
            abs(box.width - subject.width) < .1f && abs(box.height - subject.height) < .1f
    }

    companion object {
        /** Only offer a pose adjustment when the visible landmarks support that specific cue. */
        fun measure(trackId: Long, timestampMs: Long, subject: NormalizedBox, width: Int, height: Int,
                    nose: GuidePoint, leftShoulder: GuidePoint, rightShoulder: GuidePoint,
                    leftEye: GuidePoint?, rightEye: GuidePoint?): PoseObservation? {
            fun inside(p: GuidePoint) = p.x in subject.left..subject.right && p.y in subject.top..subject.bottom
            if (width <= 0 || height <= 0 || !inside(nose) || !inside(leftShoulder) || !inside(rightShoulder)) return null
            val dx = (leftShoulder.x - rightShoulder.x) * width
            val dy = (leftShoulder.y - rightShoulder.y) * height
            val shoulderSpan = hypot(dx, dy)
            if (shoulderSpan < 9f || nose.y >= maxOf(leftShoulder.y, rightShoulder.y)) return null
            val cue = when {
                abs(dy) / shoulderSpan > .22f -> PoseCue.SHOULDERS
                leftEye != null && rightEye != null && inside(leftEye) && inside(rightEye) -> {
                    // Project the nose offset onto the eye line; camera roll does not mimic a turn.
                    val ex = (leftEye.x - rightEye.x) * width
                    val ey = (leftEye.y - rightEye.y) * height
                    val nx = (nose.x - (leftEye.x + rightEye.x) * .5f) * width
                    val ny = (nose.y - (leftEye.y + rightEye.y) * .5f) * height
                    val spanSquared = ex * ex + ey * ey
                    if (spanSquared > 16f && abs(nx * ex + ny * ey) < .12f * spanSquared) PoseCue.HEAD else null
                }
                else -> null
            }
            return PoseObservation(trackId, timestampMs, subject, nose, leftShoulder, rightShoulder, cue)
        }
    }
}
