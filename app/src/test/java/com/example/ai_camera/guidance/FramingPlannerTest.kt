package com.example.ai_camera.guidance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingPlannerTest {
    private val planner = FramingPlanner()

    private fun input(focus: NormalizedBox? = NormalizedBox(.4f, .4f, .6f, .6f),
                      intent: FramingIntent = FramingIntent.EMPHASIZE_SUBJECT,
                      current: Float = 1f, max: Float = 4f) =
        FramingInput(focus, 1200, 1600, intent, current, .5f, max)

    @Test fun proposalsPreserveRatioContainFocusAndRespectZoomBudget() {
        val request = input()
        val plan = planner.plan(request)
        assertEquals(5, plan.candidates.size)
        for (candidate in plan.candidates) {
            val w = candidate.window
            assertEquals(w.width, w.height, .00001f)
            assertEquals(3f / 4f, w.width * request.sourceWidth / (w.height * request.sourceHeight), .00001f)
            assertTrue(w.left <= request.focus!!.left && w.right >= request.focus.right)
            assertTrue(w.top <= request.focus.top && w.bottom >= request.focus.bottom)
            assertTrue(candidate.targetZoom in request.minZoom..request.maxZoom)
        }
        assertEquals(FramingAction.KEEP, plan.candidates.first().action)
    }

    @Test fun offCenterWindowRequiresTurningBeforeZoom() {
        val plan = planner.plan(input(NormalizedBox(.85f, .3f, .98f, .55f)))
        val candidate = plan.candidates.first { it.action == FramingAction.TURN_THEN_ZOOM }
        assertTrue(candidate.turnOffsetX > 0f)
        assertTrue(candidate.window.right >= .98f)
    }

    @Test fun centeredWindowCanUseDirectZoom() {
        val candidate = planner.plan(input()).candidates.first { it.action == FramingAction.CENTERED_ZOOM }
        assertEquals(1f / candidate.window.width, candidate.targetZoom, .00001f)
    }

    @Test fun environmentWithoutDetectionKeepsOriginal() {
        val plan = planner.plan(input(null, FramingIntent.PRESERVE_ENVIRONMENT))
        assertEquals(FramingAction.KEEP, plan.recommended.action)
        assertTrue(plan.candidates.size >= 3)
    }

    @Test fun smallImprovementRetainsOriginal() {
        val plan = planner.plan(input(NormalizedBox(.22f, .22f, .78f, .78f)))
        assertEquals(FramingAction.KEEP, plan.recommended.action)
    }

    @Test fun noZoomHeadroomOrFullFrameFocusHasOnlyOriginal() {
        assertEquals(1, planner.plan(input(current = 2f, max = 2f)).candidates.size)
        assertEquals(1, planner.plan(input(NormalizedBox(0f, 0f, 1f, 1f))).candidates.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFocusOutsideTheVisibleFrame() {
        planner.plan(input(NormalizedBox(-.1f, 0f, .5f, .5f)))
    }
}
