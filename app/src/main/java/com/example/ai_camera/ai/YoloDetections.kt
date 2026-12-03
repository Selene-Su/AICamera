package com.example.ai_camera.ai

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.tracking.AssociationEngine

/** The non-end-to-end export returns 8400 anchors, normalized center/size and 80 class scores. */
internal class YoloDetections(private val labels: List<String>) {
    init {
        require(labels.size == 80 && labels.all { it.isNotBlank() } && labels.toSet().size == labels.size)
    }

    private val scores = FloatArray(ANCHORS)
    private val classes = IntArray(ANCHORS)

    private data class Candidate(val classId: Int, val score: Float, val modelBox: NormalizedBox)

    fun decode(raw: FloatArray, mapping: YoloLetterbox): List<DetectedObject> {
        require(raw.size == ELEMENTS)
        scores.fill(0f)
        // The class planes are contiguous in this tensor. Each anchor contributes its best class.
        for (classId in labels.indices) {
            val offset = (4 + classId) * ANCHORS
            for (anchor in 0 until ANCHORS) {
                val score = raw[offset + anchor]
                if (score > scores[anchor] && score <= 1f) {
                    scores[anchor] = score
                    classes[anchor] = classId
                }
            }
        }
        val candidates = ArrayList<Candidate>()
        for (anchor in 0 until ANCHORS) {
            val score = scores[anchor]
            if (score < SCORE_THRESHOLD) continue
            val cx = raw[anchor]
            val cy = raw[ANCHORS + anchor]
            val halfWidth = raw[2 * ANCHORS + anchor] * 0.5f
            val halfHeight = raw[3 * ANCHORS + anchor] * 0.5f
            val box = NormalizedBox(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
            if (box.width > 0f && box.height > 0f) candidates.add(Candidate(classes[anchor], score, box))
        }
        candidates.sortWith(compareByDescending<Candidate> { it.score }.thenBy { it.classId }
            .thenBy { it.modelBox.left }.thenBy { it.modelBox.top }
            .thenBy { it.modelBox.right }.thenBy { it.modelBox.bottom })
        val selected = ArrayList<Candidate>()
        val detections = ArrayList<DetectedObject>()
        for (candidate in candidates) {
            val box = candidate.modelBox
            val preview = mapping.toPreview(box) ?: continue
            if (selected.any { it.classId == candidate.classId && AssociationEngine.iou(it.modelBox, box) > IOU_THRESHOLD }) continue
            selected.add(candidate)
            detections.add(DetectedObject(labels[candidate.classId], candidate.score, preview))
            if (detections.size == MAX_RESULTS) break
        }
        return detections
    }

    companion object {
        const val ANCHORS = 8400
        const val ELEMENTS = 84 * ANCHORS
        const val SCORE_THRESHOLD = 0.30f
        const val MAX_RESULTS = 20
        private const val IOU_THRESHOLD = 0.7f
    }
}
