package com.example.ai_camera.ai

import android.content.Context
import android.util.Log
import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.GuidePoint
import com.example.ai_camera.guidance.GuidanceState
import com.example.ai_camera.tracking.AssociationEngine
import com.example.ai_camera.guidance.PoseObservation
import com.example.ai_camera.guidance.TargetOrigin
import com.example.ai_camera.guidance.TrackingStatus
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

/** Called by the sequential detector worker. Reuses its upright frame and selected identity. */
internal class SelectedPersonPose(private val context: Context) : AutoCloseable {
    private var landmarker: PoseLandmarker? = null
    private var retryAtMs = 0L
    private var previous: PoseObservation? = null

    fun observe(image: MPImage, objects: List<DetectedObject>, selected: GuidanceState?, nowMs: Long): PoseObservation? {
        val person = selected?.target
        val track = selected?.trackId
        if (person?.label != "person" || track == null || selected.targetOrigin != TargetOrigin.USER_OBJECT ||
            selected.trackingStatus != TrackingStatus.TRACKING || selected.identityUncertainty != null ||
            nowMs < retryAtMs) {
            previous = null
            return null
        }
        val people = objects.filter { it.label == "person" && it.score >= .5f }
        val subject = people.maxByOrNull { AssociationEngine.iou(it.box, person.box) }
            ?.takeIf { AssociationEngine.iou(it.box, person.box) >= .55f } ?: return null
        previous?.takeIf { nowMs - it.timestampMs in 0..249 && it.matches(selected, nowMs) }?.let { return it }
        return try {
            val model = landmarker ?: PoseLandmarker.createFromOptions(context,
                PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build())
                    .setNumPoses(3)
                    .build()).also { landmarker = it }
            val poses = model.detect(image).landmarks()
            val matches = poses.mapNotNull { landmarks ->
                fun point(i: Int): GuidePoint? = landmarks.getOrNull(i)?.takeIf {
                    it.visibility().orElse(0f) >= .65f && it.presence().orElse(1f) >= .65f
                }?.let { GuidePoint(it.x(), it.y()) }
                val nose = point(0) ?: return@mapNotNull null
                val left = point(11) ?: return@mapNotNull null
                val right = point(12) ?: return@mapNotNull null
                // Reject overlapping people when their noses and shoulders fit the same detections.
                if (people.any { other -> other !== subject && listOf(nose, left, right).all {
                        it.x in other.box.left..other.box.right && it.y in other.box.top..other.box.bottom
                    } }) return@mapNotNull null
                PoseObservation.measure(track, nowMs, subject.box, image.width, image.height,
                    nose, left, right, point(2), point(5))
            }
            matches.singleOrNull().also { previous = it }
        } catch (failure: Exception) {
            unavailable(failure, nowMs)
        } catch (failure: LinkageError) {
            unavailable(failure, nowMs)
        } catch (failure: OutOfMemoryError) {
            unavailable(failure, nowMs)
        }
    }

    private fun unavailable(cause: Throwable, nowMs: Long): PoseObservation? {
        Log.w("SelectedPersonPose", "Skipping pose suggestion", cause)
        close()
        retryAtMs = nowMs + 30_000L
        return null
    }

    override fun close() {
        previous = null
        landmarker?.close()
        landmarker = null
    }

    companion object {
        const val MODEL_ASSET = "models/pose_landmarker_lite.task"
    }
}
