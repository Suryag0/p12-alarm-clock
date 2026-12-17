package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.data.backup.CountingSurfaces
import com.riyadm.wakenudge.data.backup.RecordingScheduler
import com.riyadm.wakenudge.data.backup.SilentLog
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.domain.model.CountdownTimer
import com.riyadm.wakenudge.domain.model.TimerState
import com.riyadm.wakenudge.domain.model.VolumeSettings
import com.riyadm.wakenudge.engine.notify.Notifier
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A call keeps a ring quiet, so nobody has heard it yet: it must not run out, or count as ignored, while it is quiet. An
 * alarm that timed out silently during a call, with its backups silent too, never made a sound.
 */
class CallQuietTimeoutTest {
    private val clock = TestClock()
    private val alarms = MemoryAlarms()
    private val history = MemoryHistory()
    private val timers = MemoryTimers()
    private val store = RingSessionStore()
    private val notifier = mockk<Notifier>(relaxed = true)
    private val pending = mockk<PendingAlarms>(relaxed = true).also {
        every { it.setAlarmClock(any(), any(), any(), any(), any(), any()) } returns true
        every { it.isScheduled(any(), any(), any()) } returns false
    }
    private val controller = RingController(
        store, alarms, history, timers, MemorySettings(), RecordingScheduler(), mockk(relaxed = true), pending, realRuntime(), clock, notifier,
        CountingSurfaces(), SilentLog(),
    )

    private fun easy(timeoutMinutes: Int = 10) = alarms.add(
        Alarm(
            label = "work", hour = 7, minute = 0, repeatDaysMask = Alarm.EVERY_DAY_MASK,
            antiOversleep = AntiOversleepSettings(ringTimeoutMinutes = timeoutMinutes, backupEnabled = false),
        ),
    )

    private suspend fun ring(a: Alarm): RingSession = controller.begin(controller.onAlarmFired(a.id, clock.now)!!)!!

    /** The service's second: the controller's tick, then what the phone says about calls. */
    private suspend fun seconds(count: Int, onCall: Boolean) {
        repeat(count) {
            clock.now += 1_000
            controller.tick()
            store.current?.let { controller.noteCallQuiet(RingTarget.of(it), onCall) }
        }
    }

    @Test fun `a ring that nobody touches times out, as before`() = runBlocking {
        val s = ring(easy())
        seconds(10 * 60 + 1, onCall = false)
        assertNull(store.current)
        assertEquals(AlarmOutcome.MISSED, history.get(s.eventId)!!.outcome)
    }

    @Test fun `a ring kept quiet by a call does not time out during the call`() = runBlocking {
        val s = ring(easy())
        controller.noteCallQuiet(RingTarget.of(s), true)
        seconds(25 * 60, onCall = true)
        assertNotNull("still on after a 25 minute call", store.current)
        assertEquals(AlarmOutcome.RINGING, history.get(s.eventId)!!.outcome)
    }

    @Test fun `when the call ends the ring has its whole timeout ahead of it`() = runBlocking {
        val s = ring(easy())
        controller.noteCallQuiet(RingTarget.of(s), true)
        seconds(25 * 60, onCall = true)
        // The call is over: the ring sounds now, and the ten minutes count from here.
        seconds(9 * 60 + 58, onCall = false)
        assertNotNull("heard for less than its timeout", store.current)
        seconds(5, onCall = false)
        assertNull(store.current)
        assertEquals(AlarmOutcome.MISSED, history.get(s.eventId)!!.outcome)
    }

    @Test fun `a short timeout does not end a ring that was quiet from start to end`() = runBlocking {
        val s = ring(easy(timeoutMinutes = 5))
        controller.noteCallQuiet(RingTarget.of(s), true)
        seconds(10 * 60, onCall = true)
        assertNotNull(store.current)
        assertEquals(AlarmOutcome.RINGING, history.get(s.eventId)!!.outcome)
    }

    @Test fun `a ring quiet for a call is not counted as ignored`() = runBlocking {
        val a = alarms.add(
            Alarm(
                label = "work", hour = 7, minute = 0, repeatDaysMask = Alarm.EVERY_DAY_MASK,
                volume = VolumeSettings(escalateWhenIgnored = true),
                antiOversleep = AntiOversleepSettings(ringTimeoutMinutes = 10, backupEnabled = false),
            ),
        )
        val s = ring(a)
        controller.noteCallQuiet(RingTarget.of(s), true)
        seconds(120, onCall = true)
        assertFalse("nobody ignored a ring nobody heard", store.current!!.intensified)
        seconds(RingIds.INACTIVITY_ESCALATION_MS.toInt() / 1_000 + 2, onCall = false)
        assertTrue("ignored for 40 s after the call", store.current!!.intensified)
    }

    @Test fun `a timer that ends during a call waits for the call instead of running out unheard`() = runBlocking {
        val id = timers.save(CountdownTimer(label = "tea", durationMs = 60_000, state = TimerState.RUNNING, endsAtMillis = clock.now))
        val s = controller.begin(controller.onTimerFired(id)!!)!!
        controller.noteCallQuiet(RingTarget.of(s), true)
        seconds(5 * 60, onCall = true)
        assertNotNull("the timer's 3 minutes did not run during the call", store.current)
        seconds(3 * 60 + 2, onCall = false)
        assertNull(store.current)
    }

    @Test fun `what is said about another ring changes nothing for this one`() = runBlocking {
        val s = ring(easy())
        controller.noteCallQuiet(RingTarget(s.alarm.id + 1, eventId = s.eventId + 1), true)
        seconds(10 * 60 + 1, onCall = false)
        assertNull("a quiet reported for a ring that is not on does not hold this one", store.current)
    }

    @Test fun `the next ring does not inherit the quiet of the one before`() = runBlocking {
        val first = ring(easy())
        controller.noteCallQuiet(RingTarget.of(first), true)
        assertTrue(controller.dismiss(RingTarget.of(first)))
        // The same alarm rings again the next day, with nobody on a call.
        clock.now += 24 * 3_600_000L
        val second = ring(alarms.rows.getValue(first.alarm.id))
        repeat(10 * 60 + 1) {
            clock.now += 1_000
            controller.tick()
        }
        assertNull(store.current)
        assertEquals(AlarmOutcome.MISSED, history.get(second.eventId)!!.outcome)
    }

    // ---- the budget of a call in an app -------------------------------------------------------------------------

    @Test fun `the budget of a call in an app belongs to the occurrence, so a backup or a snooze return gets no new one`() {
        val primary = CallPause.keyOf(eventId = 12, startedAt = 1_000_000, alarmId = 3)
        val backup = CallPause.keyOf(eventId = 12, startedAt = 1_600_000, alarmId = 3)
        assertEquals(primary, backup)
        assertNotEquals(primary, CallPause.keyOf(eventId = 13, startedAt = 1_000_000, alarmId = 3))

        val pause = CallPause().also { it.reset(primary) }
        var t = 0L
        while (t <= CallPause.COMMUNICATION_BUDGET_MS) { pause.quiet(CallMode.COMMUNICATION, t); t += 1_000 }
        assertFalse("the first ring used the budget up", pause.quiet(CallMode.COMMUNICATION, t))
        pause.reset(backup)
        assertFalse("the backup of the same occurrence is not quiet for the same call", pause.quiet(CallMode.COMMUNICATION, t + 1_000))
    }

    @Test fun `a ring with no history row keeps a budget of its own`() {
        val test = CallPause.keyOf(eventId = -1, startedAt = 1_000_000, alarmId = RingIds.TEST_ALARM_ID)
        val later = CallPause.keyOf(eventId = -1, startedAt = 2_000_000, alarmId = RingIds.TEST_ALARM_ID)
        assertNotEquals(test, later)
        assertTrue("never mistaken for a history row", test < 0 && later < 0)
    }
}
