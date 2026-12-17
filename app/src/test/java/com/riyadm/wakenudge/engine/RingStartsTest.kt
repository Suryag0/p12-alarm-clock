package com.riyadm.wakenudge.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ring that ends must not stop the ring service while another ring's start is still on its way to it. */
class RingStartsTest {
    private val starts = RingStarts()

    @Test fun `nothing asked for, nothing on its way`() {
        assertFalse(starts.anyOnTheWay(1_000))
    }

    @Test fun `a start counts from the moment it is asked for until it reaches the service`() {
        val token = starts.asked(1_000)
        // The ring on screen ends here, before the main thread has run onStartCommand for the new one.
        assertTrue("the service must stay up for it", starts.anyOnTheWay(1_005))
        starts.settled(token)
        assertFalse(starts.anyOnTheWay(1_010))
    }

    @Test fun `a start Android refused is not waited for`() {
        val token = starts.asked(1_000)
        starts.settled(token)
        assertFalse(starts.anyOnTheWay(1_000))
    }

    @Test fun `two starts are told apart`() {
        val first = starts.asked(1_000)
        val second = starts.asked(1_001)
        assertNotEquals(first, second)
        starts.settled(first)
        assertTrue(starts.anyOnTheWay(1_002))
        starts.settled(second)
        assertFalse(starts.anyOnTheWay(1_003))
    }

    @Test fun `a start that never arrives does not keep the service up for good`() {
        starts.asked(1_000)
        assertTrue(starts.anyOnTheWay(1_000 + RingStarts.GRACE_MS))
        assertFalse(starts.anyOnTheWay(1_001 + RingStarts.GRACE_MS))
        assertFalse("and it is forgotten", starts.anyOnTheWay(1_000))
    }

    @Test fun `a token from an intent without one, or from an earlier process, settles nothing`() {
        val token = starts.asked(1_000)
        starts.settled(RingStarts.NO_TOKEN)
        starts.settled(token + 1_000_000)
        assertTrue(starts.anyOnTheWay(1_001))
        assertNotEquals(RingStarts.NO_TOKEN, token)
    }

    @Test fun `the elapsed clock starting again does not leave an old start counting`() {
        starts.asked(500_000)
        assertFalse("asked 'in the future' means the clock restarted: not waited for", starts.anyOnTheWay(20_000))
    }
}
