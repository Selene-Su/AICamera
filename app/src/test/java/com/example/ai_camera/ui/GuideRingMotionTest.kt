package com.example.ai_camera.ui

import com.example.ai_camera.guidance.GuidePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideRingMotionTest {
    @Test fun ringRejectsTinyJitterAndSmoothsBothCoordinatesTogether() {
        val motion = GuideRingMotion()
        val start = GuidePoint(.53f, .64f)
        assertEquals(start, motion.sample(start, 10))
        repeat(8) { tick ->
            val jitter = if (tick % 2 == 0) .002f else -.002f
            assertEquals(start, motion.sample(GuidePoint(start.x + jitter, start.y - jitter), 26L + tick * 16))
        }
        // Crossing the center line in x is part of the same diagonal movement.
        val goal = GuidePoint(.47f, .55f)
        val first = motion.sample(goal, 154)
        assertTrue(first.x < start.x && first.x > goal.x)
        assertTrue(first.y < start.y && first.y > goal.y)
        assertEquals((first.x - start.x) / (goal.x - start.x), (first.y - start.y) / (goal.y - start.y), .0001f)
        assertTrue(motion.moving)
        repeat(24) { tick -> motion.sample(goal, 170L + tick * 16) }
        val settled = motion.sample(goal, 554)
        assertEquals(goal.x, settled.x, .004f)
        assertEquals(goal.y, settled.y, .004f)
        assertFalse(motion.moving)
    }

    @Test fun newSubjectLargeDisplacementAndFrameGapStartAtTheMeasuredPosition() {
        val motion = GuideRingMotion()
        motion.sample(GuidePoint(.6f, .5f), 50)
        val jump = GuidePoint(.34f, .61f)
        assertEquals(jump, motion.sample(jump, 66))
        assertFalse(motion.moving)
        motion.clear()
        val newSubject = GuidePoint(.41f, .65f)
        assertEquals(newSubject, motion.sample(newSubject, 100))
        val afterGap = GuidePoint(.45f, .63f)
        assertEquals(afterGap, motion.sample(afterGap, 900))
    }
}
