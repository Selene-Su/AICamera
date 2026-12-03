package com.example.ai_camera.guidance

/** Coordinates in the upright, visible camera preview, with each axis in 0..1. */
data class NormalizedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class DetectedObject(
    val label: String, val score: Float, val box: NormalizedBox,
    /** Optional learned visual feature. Never substitute a histogram or detector confidence. */
    val appearance: List<Float>? = null,
    /** Exact encoder identity/preprocessing contract; incompatible vectors cannot be compared. */
    val appearanceModelId: String? = null,
)

/** timestampMs must increase monotonically; use capture/analysis-start time, not callback completion. */
data class DetectionFrame(
    val objects: List<DetectedObject>,
    val timestampMs: Long,
    val frameId: Long = 0L,
    val requestEpoch: Long = 0L,
    val cameraSessionId: Int = -1,
    /** Original camera timestamp, used only to find the same source frame. */
    val sensorTimestampNs: Long = 0L,
    val selectionId: Long = 0L,
    val pose: PoseObservation? = null,
)

enum class GuidancePhase { SEARCHING, CENTERING, ZOOMING, READY }

/** RECOVERING retains identity and a cached box, but must not offer movement/zoom actions. */
enum class TrackingStatus { SEARCHING, TRACKING, RECOVERING, LOST }

/** USER_REGION identifies a user-defined area. TrackingStatus reports subsequent visual evidence. */
enum class TargetOrigin { AUTOMATIC, USER_OBJECT, USER_REGION }

/** The subject's aspect ratio determines which safe-area boundary is reached first. */
enum class FramingAxis { WIDTH, HEIGHT, BOTH }

/** The direction in which to pan the phone to bring the selected object into the center. */
enum class MoveDirection { LEFT, RIGHT, UP, DOWN }

data class GuidanceState(
    val phase: GuidancePhase,
    val target: DetectedObject?,
    val horizontal: MoveDirection?,
    val vertical: MoveDirection?,
    /** Absolute camera zoom ratio, already clamped to the camera's supported range. */
    val recommendedZoom: Float,
    val currentZoom: Float,
    val trackingStatus: TrackingStatus = if (target == null) TrackingStatus.SEARCHING else TrackingStatus.TRACKING,
    /** Centered reference outline that preserves the selected subject's current aspect ratio. */
    val targetFrame: NormalizedBox? = null,
    val framingAxis: FramingAxis = FramingAxis.BOTH,
    /** True if the camera cannot reach the ideal safe-area fit with its available zoom range. */
    val zoomAtLimit: Boolean = false,
    /** Geometry from the current visible box, not a learned aesthetic assessment. */
    val compositionAnalysis: CompositionAnalysis? = null,
    val targetOrigin: TargetOrigin = TargetOrigin.AUTOMATIC,
    /** Visual tracker quality, distinct from detector confidence; null if unavailable. */
    val trackingQuality: Float? = null,
    val trackId: Long? = null,
    val identityConfidence: Float? = null,
    /** Diagnostic reason only; presentation must map this to human language. */
    val identityUncertainty: String? = null,
    /** Source observation uptime; presentation must not renew this when redrawing a cached box. */
    val observedAtMs: Long = 0L,
    /** True only after a source-time appearance observation has been attached to this selection. */
    val targetMemoryReady: Boolean = false,
)
