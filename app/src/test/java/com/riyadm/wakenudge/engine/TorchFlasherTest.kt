package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.data.backup.SilentLog
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.engine.audio.Torch
import com.riyadm.wakenudge.engine.audio.TorchFlashPolicy
import com.riyadm.wakenudge.engine.audio.TorchFlasher
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The torch for an ignored alarm: only when set and ignored, never faster than once a second, off when it should be. */
@OptIn(ExperimentalCoroutinesApi::class)
class TorchFlasherTest {
    private class RecordingTorch(private val now: () -> Long) : Torch {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        var lit = false
        var works = true
        override fun set(on: Boolean): Boolean {
            if (!works) return false
            calls += now() to on
            lit = on
            return true
        }
    }

    private fun session(torch: Boolean = true, intensified: Boolean = true, kind: RingKind = RingKind.PRIMARY, phase: RingPhase = RingPhase.RINGING) = RingSession(
        alarm = Alarm(id = 1, antiOversleep = AntiOversleepSettings(torchWhenIgnored = torch)),
        kind = kind, phase = phase, eventId = 1, scheduledAt = 0, startedAt = 0, intensified = intensified,
    )

    private class Rig(scope: TestScope) {
        val store = RingSessionStore()
        val camera = MutableStateFlow(0)
        val time = object : TimeSource {
            override fun nowMillis() = scope.testScheduler.currentTime
            override fun zone(): ZoneId = ZoneId.of("UTC")
        }
        val torch = RecordingTorch { scope.testScheduler.currentTime }
        val flasher = TorchFlasher(store, time, torch, SilentLog(), camera)
    }

    @Test fun `an ignored alarm set to flash flashes once a second, never faster`() = runTest {
        val rig = Rig(this)
        rig.flasher.start(backgroundScope)
        rig.store.set(session())
        advanceTimeBy(20_000)
        val ons = rig.torch.calls.filter { it.second }.map { it.first }
        assertTrue("it flashes: ${ons.size}", ons.size in 18..21)
        ons.zipWithNext { a, b -> assertTrue("on again after ${b - a} ms", b - a >= 1_000) }
        val all = rig.torch.calls.map { it.first }
        all.zipWithNext { a, b -> assertTrue("a change every ${b - a} ms", b - a >= TorchFlashPolicy.HALF_PERIOD_MS) }
        rig.store.set(null)
        runCurrent()
        assertFalse("off when the ring ends", rig.torch.lit)
    }

    /** No two switch-ons less than a second apart, and no two changes less than half a second apart. */
    private fun assertNeverFaster(calls: List<Pair<Long, Boolean>>) {
        val ons = calls.filter { it.second }.map { it.first }
        ons.zipWithNext { x, y -> assertTrue("on again after ${y - x} ms (at $y)", y - x >= 2 * TorchFlashPolicy.HALF_PERIOD_MS) }
        // Off straight after on is always allowed (the camera needs it, the ring ended); on straight after off is not.
        calls.zipWithNext { x, y -> if (y.second) assertTrue("on ${y.first - x.first} ms after the last change", y.first - x.first >= TorchFlashPolicy.HALF_PERIOD_MS) }
    }

    @Test fun `a session that changes many times a second does not make the torch flicker`() = runTest {
        // A backup ring stays escalated, so every sensor sample of its Shake mission writes the session again. Each new
        // session used to start the flash loop afresh: off, and on again at once.
        val rig = Rig(this)
        rig.flasher.start(backgroundScope)
        rig.store.set(session(kind = RingKind.BACKUP))
        repeat(400) {
            advanceTimeBy(50)
            rig.store.update { it.copy(lastInteractionAt = currentTime, lastProgressAt = currentTime) }
        }
        val ons = rig.torch.calls.count { it.second }
        assertTrue("it still flashes, once a second: $ons in 20 s", ons in 18..21)
        assertNeverFaster(rig.torch.calls)
    }

    @Test fun `a camera that comes and goes does not make the torch flicker either`() = runTest {
        val rig = Rig(this)
        rig.flasher.start(backgroundScope)
        rig.store.set(session())
        advanceTimeBy(2_100)
        repeat(40) {
            rig.camera.value = 1
            advanceTimeBy(70)
            assertFalse("off at once while the camera is open", rig.torch.lit)
            rig.camera.value = 0
            advanceTimeBy(130)
        }
        advanceTimeBy(3_000)
        assertNeverFaster(rig.torch.calls)
        assertTrue("it flashes again once the camera is left alone", rig.torch.calls.count { it.second && it.first > 10_100 } >= 2)
    }

    @Test fun `one ring handing over to the next does not flash twice within a second`() = runTest {
        val rig = Rig(this)
        rig.flasher.start(backgroundScope)
        rig.store.set(session())
        advanceTimeBy(2_100)
        rig.store.set(null)
        runCurrent()
        assertFalse(rig.torch.lit)
        rig.store.set(session().let { it.copy(alarm = it.alarm.copy(id = 2), eventId = 2) })
        advanceTimeBy(5_000)
        assertNeverFaster(rig.torch.calls)
        assertTrue(rig.torch.calls.count { it.second && it.first > 2_100 } >= 4)
    }

    @Test fun `how long the torch stays dark before it may come on`() {
        assertEquals("never lit yet", 0L, TorchFlashPolicy.waitBeforeOn(now = 0, lastOnAt = Long.MIN_VALUE / 2, lastChangeAt = Long.MIN_VALUE / 2))
        assertEquals("the usual rhythm: on at 0, off at 500, on again at 1000", 0L, TorchFlashPolicy.waitBeforeOn(1_000, 0, 500))
        assertEquals("a full second after it last came on", 900L, TorchFlashPolicy.waitBeforeOn(100, 0, 100))
        assertEquals("half a second after it went off", 300L, TorchFlashPolicy.waitBeforeOn(5_200, 1_000, 5_000))
        assertEquals("a clock that went back does not ask for a negative wait", 0L, TorchFlashPolicy.waitBeforeOn(10_000, 3_000, 3_500))
    }

    @Test fun `with the setting off, or before it is ignored, the torch is never touched`() = runTest {
        for (s in listOf(session(torch = false), session(intensified = false), session(kind = RingKind.TIMER), session(phase = RingPhase.SUNRISE))) {
            val rig = Rig(this)
            rig.flasher.start(backgroundScope)
            rig.store.set(s)
            advanceTimeBy(5_000)
            assertEquals("$s", emptyList<Pair<Long, Boolean>>(), rig.torch.calls)
        }
    }

    @Test fun `it stops while a camera mission is open, and during a pause or a mute`() = runTest {
        val rig = Rig(this)
        rig.flasher.start(backgroundScope)
        rig.store.set(session())
        advanceTimeBy(3_000)
        rig.camera.value = 1
        runCurrent()
        assertFalse("off at once for the camera", rig.torch.lit)
        val before = rig.torch.calls.size
        advanceTimeBy(5_000)
        assertEquals("nothing while the camera is open", before, rig.torch.calls.size)
        rig.camera.value = 0
        advanceTimeBy(3_000)
        assertTrue(rig.torch.calls.size > before)

        rig.store.update { it.copy(pausedUntil = currentTime + 10_000) }
        advanceTimeBy(1_000)
        val paused = rig.torch.calls.size
        advanceTimeBy(5_000)
        assertFalse(rig.torch.lit)
        assertEquals("nothing during an Emergency pause", paused, rig.torch.calls.size)

        rig.store.update { it.copy(pausedUntil = 0, muteStartedAt = currentTime) }
        advanceTimeBy(1_000)
        val muted = rig.torch.calls.size
        advanceTimeBy(5_000)
        assertEquals("nothing during a mute", muted, rig.torch.calls.size)
        assertFalse(rig.torch.lit)
    }

    @Test fun `a torch that will not switch on is tried again no faster, and a lit one is put out when it stops`() = runTest {
        val rig = Rig(this)
        rig.torch.works = false
        rig.flasher.start(backgroundScope)
        rig.store.set(session())
        advanceTimeBy(5_000)
        assertTrue(rig.torch.calls.isEmpty())
        rig.torch.works = true
        advanceTimeBy(5_000)
        assertTrue(rig.torch.calls.isNotEmpty())
        backgroundScope.cancel()
    }
}
