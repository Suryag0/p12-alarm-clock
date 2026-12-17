package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.domain.model.Alarm
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice announcement holds its tongue whenever the tone does: an Emergency pause, a call, a mute, a key silence. */
@OptIn(ExperimentalCoroutinesApi::class)
class RingVoiceTest {
    private val now = 500_000L
    private fun session(block: RingSession.() -> RingSession = { this }) =
        RingSession(Alarm(id = 4), RingKind.PRIMARY, RingPhase.RINGING, eventId = 9, scheduledAt = 1, startedAt = 1).block()

    @Test fun `a ring that is simply ringing may speak`() {
        assertFalse(RingSilence.silenced(session(), now, quietForCall = false))
        assertFalse(RingSilence.paused(session(), now, quietForCall = false))
    }

    @Test fun `an Emergency pause that silences the alarm silences the voice too`() {
        val paused = session { copy(pausedUntil = now + 180_000, pauseSilences = true) }
        assertTrue(RingSilence.silenced(paused, now, quietForCall = false))
        assertTrue(RingSilence.paused(paused, now, quietForCall = false))
        assertFalse("the pause is over", RingSilence.silenced(paused, now + 180_000, quietForCall = false))
    }

    @Test fun `a later pause that leaves the sound on leaves the voice on`() {
        val third = session { copy(pausedUntil = now + 180_000, pauseSilences = false) }
        assertFalse(RingSilence.silenced(third, now, quietForCall = false))
    }

    @Test fun `a mute in a mission or a key silence stops the voice, not the vibration`() {
        val muted = session { copy(silencedUntil = now + 30_000, muteStartedAt = now) }
        assertTrue(RingSilence.silenced(muted, now, quietForCall = false))
        assertFalse("vibration carries on through a mute", RingSilence.paused(muted, now, quietForCall = false))
        assertFalse(RingSilence.silenced(muted, now + 30_000, quietForCall = false))
    }

    @Test fun `a call the ring waits for silences the voice`() {
        assertTrue(RingSilence.silenced(session(), now, quietForCall = true))
        assertTrue(RingSilence.paused(session(), now, quietForCall = true))
    }

    @Test fun `the announcement repeats, and says nothing while the ring is quiet`() = runTest {
        var quiet = false
        val said = mutableListOf<Long>()
        val job = launch { AnnouncementLoop(firstDelayMs = 2_500, repeatMs = 10_000, quiet = { quiet }) { said += currentTime }.run() }
        advanceTimeBy(13_000)
        assertEquals(listOf(2_500L, 12_500L), said)

        // Emergency: three minutes to make a call. Not a word in them.
        quiet = true
        advanceTimeBy(180_000)
        assertEquals("nothing is said during the pause", 2, said.size)

        quiet = false
        advanceTimeBy(10_000)
        assertEquals("it speaks again at its next turn", 3, said.size)
        assertTrue(said.last() > 193_000)
        job.cancel()
    }
}
