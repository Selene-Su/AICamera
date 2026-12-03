package com.example.ai_camera.guidance

import com.example.ai_camera.tracking.GrayFrame
import com.example.ai_camera.tracking.TrackedAnchor
import org.junit.Assert.*
import org.junit.Test

class CloudCropGeometryTest {
    private val frame = GrayFrame(ByteArray(200 * 150), 200, 150, 100L, 20L, 3, 4)
    private val reference = TrackedAnchor(NormalizedPoint(.66f, .42f), 1.12f, 17L, 1.5f,
        NormalizedBox(.5f, .29f, .83f, .71f), frame)
    private val crop = NormalizedBox(.32f, .15f, .92f, .75f)
    private fun plan(anchor: TrackedAnchor = reference) =
        checkNotNull(CloudCropGeometry.create(crop, anchor, 1.5f, .5f, 5f))

    @Test fun offCenterPanAndZoomPreserveOneAbsoluteTarget() {
        val plan = plan()
        assertEquals(.62f, checkNotNull(plan.project(reference)).centerX, .0001f)
        assertEquals(2.5f, plan.targetZoom, .0001f)
        // Pan so that the original crop center is at (.5,.5). The anchor remains off-center.
        val panned = reference.copy(point = NormalizedPoint(.54f, .47f))
        for (z in listOf(1.5f, 1.75f, 2.25f, 2.5f, 2.5f)) {
            val ratio = z / 1.5f
            val current = panned.copy(point = NormalizedPoint(.5f + .04f * ratio, .5f - .03f * ratio),
                scale = reference.scale * ratio, zoomRatio = z)
            val projected = checkNotNull(plan.project(current))
            assertEquals(.5f, projected.centerX, .0001f)
            assertEquals(.5f, projected.centerY, .0001f)
            assertEquals(.6f * ratio, projected.width, .0001f)
            assertEquals(2.5f, plan.targetZoom, .0001f)
        }
    }

    @Test fun staleOrPhysicallyImpossibleGeometryPauses() {
        assertNull(CloudCropGeometry.create(crop, reference, 1.5f, .5f, 2f))
        assertNull(CloudCropGeometry.create(crop.copy(top = .2f), reference, 1.5f, .5f, 4f))
        assertNull(CloudCropGeometry.create(crop, reference.copy(point = NormalizedPoint(.2f,.42f)), 1.5f,.5f,5f))
        val plan = plan()
        assertNull(plan.project(reference.copy(seedId = 18L)))
        assertNull(plan.project(reference.copy(frame = frame.copy(cameraSessionId = 5))))
        assertNull(plan.project(reference.copy(frame = frame.copy(epoch = 5))))
        assertNull(plan.project(reference.copy(frame = frame.copy(sensorTimestampNs = 80))))
        assertNull(plan.project(reference.copy(scale = .7f)))
        assertNull(plan.project(reference.copy(zoomRatio = Float.NaN)))
    }

    @Test fun stationaryBackgroundContradictsIndependentSubjectMotion() {
        val pixels = ByteArray(frame.pixels.size).also { java.util.Random(725).nextBytes(it) }
        val textured = frame.copy(pixels = pixels)
        val anchor = reference.copy(frame = textured)
        val plan = plan(anchor)
        assertNotNull(plan.project(anchor.copy(frame = textured.copy(sensorTimestampNs = 101))))
        assertNull(plan.project(anchor.copy(point = NormalizedPoint(.58f, .32f),
            frame = textured.copy(sensorTimestampNs = 102))))
    }

    @Test fun matchingImagePanDoesNotTriggerBackgroundReplan() {
        val pixels = ByteArray(frame.pixels.size).also { java.util.Random(725).nextBytes(it) }
        val dx = 14
        val shifted = ByteArray(pixels.size) { i ->
            if (i % frame.width < dx) 0 else pixels[i - dx]
        }
        val textured = reference.copy(frame = frame.copy(pixels = pixels))
        val current = textured.copy(point = textured.point.copy(x = textured.point.x + dx / (frame.width - 1f)),
            frame = frame.copy(pixels = shifted, sensorTimestampNs = 101))
        assertNotNull(plan(textured).project(current))
    }
}
