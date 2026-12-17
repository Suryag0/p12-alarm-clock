package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.data.backup.CountingSurfaces
import com.riyadm.wakenudge.data.backup.SilentLog
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.engine.notify.Notifier
import io.mockk.clearMocks
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the clock being wrong, or being changed, must not do to an alarm: a phone that boots with its clock years behind
 * arms everything for that old date, and when the real time arrives Android delivers all of it at once.
 */
class ClockJumpTest {
    private val clock = TestClock()
    private val alarms = MemoryAlarms()
    private val history = MemoryHistory()
    private val store = RingSessionStore()
    private val notifier = mockk<Notifier>(relaxed = true)
    private val scheduler = mockk<AlarmScheduler>(relaxed = true)
    private val pending = mockk<PendingAlarms>(relaxed = true).also {
        every { it.setAlarmClock(any(), any(), any(), any(), any(), any()) } returns true
    }
    private val controller = RingController(
        store, alarms, history, MemoryTimers(), MemorySettings(), scheduler, mockk(relaxed = true), pending, realRuntime(), clock, notifier,
        CountingSurfaces(), SilentLog(),
    )
    private val day = 24 * 3_600_000L
    private fun daily() = alarms.add(Alarm(label = "work", hour = 7, minute = 0, repeatDaysMask = Alarm.EVERY_DAY_MASK))
    private fun once() = alarms.add(Alarm(label = "once", hour = 7, minute = 0))

    // ---- A3: a trigger armed under a wrong clock ----------------------------------------------------------------------

    @Test fun `a trigger delivered years late was armed under a wrong clock, and a one-time alarm is not spent on it`() = runBlocking {
        val a = once()
        assertNull("it does not ring out of nowhere", controller.onAlarmFired(a.id, clock.now - 5 * 365 * day))
        assertTrue("it is still on, for its next real time", alarms.rows.getValue(a.id).enabled)
        assertTrue("nothing is recorded as having rung", history.rows.isEmpty())
        coVerify { scheduler.schedule(a.id, 0) }
        verify(exactly = 0) { notifier.showMissed(any(), any()) }
    }

    @Test fun `a repeating alarm delivered years late is armed again from now and does not ring`() = runBlocking {
        val a = daily()
        assertNull(controller.onAlarmFired(a.id, clock.now - 400 * day))
        coVerify { scheduler.schedule(a.id, 0) }
        coVerify(exactly = 0) { scheduler.schedule(a.id, more(0L)) }
        assertTrue(history.rows.isEmpty())
    }

    @Test fun `a trigger that is late by hours or a few days still rings, as it always has`() = runBlocking {
        val a = daily()
        assertNotNull(controller.onAlarmFired(a.id, clock.now - 3 * 3_600_000L))
        val b = daily()
        assertNotNull(controller.onAlarmFired(b.id, clock.now - 6 * day))
        val c = daily()
        assertNotNull("up to the limit", controller.onAlarmFired(c.id, clock.now - ClockJumps.IMPLAUSIBLY_LATE_MS))
    }

    // ---- A11: a one-time alarm switched on again for a time that already rang --------------------------------------------

    @Test fun `a one-time alarm switched on again after the clock went back rings at its time again`() = runBlocking {
        val a = once()
        val at = clock.now
        val first = controller.begin(controller.onAlarmFired(a.id, at)!!)!!
        assertTrue(controller.dismiss(RingTarget.of(first)))
        assertFalse(alarms.rows.getValue(a.id).enabled)

        // The clock is set back ten minutes and the alarm is switched on again: it is armed for the very same instant.
        clock.changeClockBy(-10 * 60_000L)
        alarms.setEnabled(a.id, true)
        clock.now += 10 * 60_000L
        val again = controller.onAlarmFired(a.id, at)
        assertNotNull("the user switched it on again: it rings", again)
        assertNotEquals("as a ring of its own", first.eventId, again!!.eventId)
        assertEquals(AlarmOutcome.DISMISSED, history.get(first.eventId)!!.outcome)
        assertEquals(AlarmOutcome.RINGING, history.get(again.eventId)!!.outcome)
        assertFalse("and it switches itself off again", alarms.rows.getValue(a.id).enabled)
    }

    @Test fun `a one-time alarm that is ringing or snoozed is still not rung a second time by a replayed trigger`() = runBlocking {
        val a = once()
        val at = clock.now
        val s = controller.begin(controller.onAlarmFired(a.id, at)!!)!!
        alarms.setEnabled(a.id, true)
        assertNull("it is on screen", controller.onAlarmFired(a.id, at))
        assertTrue(controller.snooze(RingTarget.of(s)) is SnoozeOutcome.Snoozed)
        alarms.setEnabled(a.id, true)
        assertNull("it is snoozed", controller.onAlarmFired(a.id, at))
        assertEquals(1, history.rows.size)
    }

    @Test fun `a repeating alarm's occurrence still rings only once`() = runBlocking {
        val a = daily()
        val at = clock.now
        val first = controller.begin(controller.onAlarmFired(a.id, at)!!)!!
        assertTrue(controller.dismiss(RingTarget.of(first)))
        clearMocks(notifier, answers = false)
        assertNull(controller.onAlarmFired(a.id, at))
        assertEquals(1, history.rows.size)
    }
}
