package com.riyadm.wakenudge.missions

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a chain of missions counts as done. */
class MissionChainTest {
    @Test fun `a chain is finished when all of its missions are, and not before`() {
        assertFalse(MissionChain.finished(0, 1))
        assertFalse(MissionChain.finished(2, 3))
        assertTrue(MissionChain.finished(1, 1))
        assertTrue(MissionChain.finished(3, 3))
        assertTrue("a count that ran ahead still ends it", MissionChain.finished(4, 3))
    }

    @Test fun `a chain of no missions is never finished`() {
        // It used to be: nothing of nothing was "all done", and a ring with no missions, drawn for a moment on the mission
        // screen of the ring before it, was dismissed without a touch.
        for (completed in listOf(-1, 0, 1, 5)) assertFalse("$completed of 0", MissionChain.finished(completed, 0))
        assertFalse(MissionChain.finished(0, -1))
    }
}
