package com.example.ai_camera.ui

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.DetectionFrame
import com.example.ai_camera.guidance.NormalizedBox

/** Deterministic, explicitly labelled input for developing guidance without a camera/model. */
object DemoDetectionSource {
    val names = arrayOf(
        "真实检测",
        "演示：寻找主体",
        "演示：向左取景",
        "演示：建议放大",
        "演示：建议缩小",
        "演示：构图就绪",
        "演示：目标丢失",
        "演示：短暂漏检",
        "演示：横向主体",
    )

    fun frame(
        scenario: Int,
        timestampMs: Long,
        zoom: Float = 1f,
        initialZoom: Float = 1f,
    ): DetectionFrame {
        if (scenario !in 2..5 && scenario != 8) return DetectionFrame(emptyList(), timestampMs)
        val factor = if (zoom.isFinite() && initialZoom.isFinite() && zoom > 0f && initialZoom > 0f) {
            (zoom / initialZoom).coerceIn(0.01f, 100f)
        } else 1f
        val (width, height) = when (scenario) {
            2 -> 0.25f to 0.25f
            3 -> (0.2f * factor) to (0.2f * factor)
            4 -> (0.995f * factor) to (0.995f * factor)
            8 -> (0.9f * factor) to (0.45f * factor)
            else -> 0.9f to 0.9f
        }
        val fittingScale = (0.995f / maxOf(width, height)).coerceAtMost(1f)
        val halfWidth = (width * fittingScale).coerceAtLeast(0.01f) / 2f
        val halfHeight = (height * fittingScale).coerceAtLeast(0.01f) / 2f
        val centerX = if (scenario == 2) 0.23f else 0.5f
        val target = DetectedObject(if (scenario == 8) "laptop" else "cup", 0.96f, NormalizedBox(
            centerX - halfWidth, 0.5f - halfHeight, centerX + halfWidth, 0.5f + halfHeight,
        ))
        return DetectionFrame(listOf(target), timestampMs)
    }
}
