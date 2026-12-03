package com.example.ai_camera.camera

import org.junit.Assert.*
import org.junit.Test
import java.util.ArrayDeque

class PhotoSequenceTest {
    private val scheduled = ArrayDeque<() -> Unit>()
    private val saves = ArrayDeque<(Boolean) -> Unit>()
    private val sequence = PhotoSequence({ _, action -> scheduled.add(action) }, { saves.add(it) }, {})

    @Test fun cancelledCountdownCannotShootIntoAnotherSession() {
        sequence.start(3, 0)
        sequence.cancel()
        sequence.start(5, 0)
        scheduled.remove()()
        assertEquals(5, sequence.remainingSeconds)
        repeat(5) { scheduled.remove()() }
        assertEquals(1, saves.size)
    }

    @Test fun intervalBurstWaitsForSaveAndStopsAfterChosenCount() {
        sequence.start(0, 3)
        repeat(3) { index ->
            assertEquals(0, scheduled.size)
            saves.remove()(true)
            if (index < 2) scheduled.remove()()
        }
        assertFalse(sequence.active)
        assertEquals(3, sequence.saved)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun releasingHoldOrFailingSaveStopsFollowupShots() {
        sequence.start(0, 0, hold = true)
        sequence.release()
        sequence.start(0, 3)
        saves.remove()(true)
        assertTrue(scheduled.isEmpty())
        saves.remove()(false)
        assertFalse(sequence.active)
        assertTrue(scheduled.isEmpty())
    }
}
