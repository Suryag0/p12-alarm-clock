package com.riyadm.wakenudge.engine

import android.content.Intent
import com.riyadm.wakenudge.data.backup.CountingSurfaces
import com.riyadm.wakenudge.data.backup.RecordingScheduler
import com.riyadm.wakenudge.data.backup.SilentLog
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmEvent
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.domain.repository.ExceptionRepository
import com.riyadm.wakenudge.domain.repository.GroupRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.engine.notify.Notifier
import com.riyadm.wakenudge.engine.sleeptrack.SmartWaker
import io.mockk.coEvery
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
 * Smart wake rings the next alarm before its time. The rule it must keep: the alarm's own time is the latest it can ring.
 * So an early ring that is slept through is still ringing at that time, the early ring is delivered the way every other
 * ring is, and nothing arms or announces that time a second time once the ring has happened.
 */
class SmartWakeRingTest {
    private val clock = TestClock()
    private val alarms = MemoryAlarms()
    private val history = MemoryHistory()
    private val store = RingSessionStore()
    private val runtime = realRuntime()
    private val notifier = mockk<Notifier>(relaxed = true)
    private val pending = mockk<PendingAlarms>(relaxed = true).also {
        every { it.setAlarmClock(any(), any(), any(), any(), any(), any()) } returns true
        every { it.setExact(any(), any(), any(), any(), any(), any()) } returns true
        every { it.setInexact(any(), any(), any()) } returns true
        every { it.isScheduled(any(), any(), any()) } returns false
        every { it.fallbackCount } returns 0
    }
    private val controller = RingController(
        store, alarms, history, MemoryTimers(), MemorySettings(), RecordingScheduler(), mockk(relaxed = true), pending, runtime, clock, notifier,
        CountingSurfaces(), SilentLog(),
    )
    private val minute = 60_000L

    private fun easy(backups: Int = 0) = alarms.add(
        Alarm(
            label = "work", hour = 7, minute = 0, repeatDaysMask = Alarm.EVERY_DAY_MASK,
            antiOversleep = AntiOversleepSettings(ringTimeoutMinutes = 10, backupEnabled = backups > 0, backupCount = backups, backupDelayMinutes = 10),
        ),
    )

    private suspend fun tickFor(ms: Long) {
        repeat((ms / 1_000).toInt()) {
            clock.now += 1_000
            controller.tick()
        }
    }

    // ---- A4: slept through ----------------------------------------------------------------------------------------

    @Test fun `an early ring that is slept through is still ringing at the alarm's own time`() = runBlocking {
        val a = easy()
        val ownTime = clock.now + 29 * minute
        val s = controller.begin(controller.onAlarmFired(a.id, ownTime)!!)!!
        tickFor(29 * minute)
        assertNotNull("the alarm's own time has come and it rings", store.current)
        assertEquals(AlarmOutcome.RINGING, history.get(s.eventId)!!.outcome)
    }

    @Test fun `its timeout counts from the alarm's own time`() = runBlocking {
        val a = easy()
        val ownTime = clock.now + 29 * minute
        val s = controller.begin(controller.onAlarmFired(a.id, ownTime)!!)!!
        tickFor(29 * minute + 9 * minute + 50_000)
        assertNotNull("not yet ten minutes past its own time", store.current)
        tickFor(15_000)
        assertNull(store.current)
        assertEquals(AlarmOutcome.MISSED, history.get(s.eventId)!!.outcome)
    }

    @Test fun `a touch after the alarm's own time still restarts the timeout from the touch`() = runBlocking {
        val a = easy()
        val s = controller.begin(controller.onAlarmFired(a.id, clock.now + 5 * minute)!!)!!
        tickFor(5 * minute + 8 * minute)
        controller.noteInteraction()
        tickFor(9 * minute)
        assertNotNull(store.current)
        tickFor(minute + 5_000)
        assertEquals(AlarmOutcome.MISSED, history.get(s.eventId)!!.outcome)
    }

    @Test fun `the backups of an early ring count from the alarm's own time`() = runBlocking {
        val a = easy(backups = 2)
        val ownTime = clock.now + 25 * minute
        val request = controller.onAlarmFired(a.id, ownTime)!!
        verify { pending.setAlarmClock(TriggerKind.BACKUP, a.id, ownTime + 10 * minute, 1, request.eventId, any()) }
        verify { pending.setAlarmClock(TriggerKind.BACKUP, a.id, ownTime + 20 * minute, 2, request.eventId, any()) }
        assertEquals(listOf(ownTime + 10 * minute, ownTime + 20 * minute), history.get(request.eventId)!!.pendingBackups)
    }

    @Test fun `a ring at its own time times out and arms its backups as it always has`() = runBlocking {
        val a = easy(backups = 1)
        val fired = clock.now
        val request = controller.onAlarmFired(a.id, fired)!!
        verify { pending.setAlarmClock(TriggerKind.BACKUP, a.id, fired + 10 * minute, 1, request.eventId, any()) }
        controller.begin(request)
        tickFor(10 * minute + 2_000)
        assertNull(store.current)
    }

    @Test fun `a ring that began at its own time is judged by the last touch alone`() = runBlocking {
        val a = easy()
        controller.begin(controller.onAlarmFired(a.id, clock.now)!!)
        // Ignored for longer than its timeout, however that came about: the alarm's own time plays no part.
        store.update { it.copy(lastInteractionAt = clock.elapsedMillis() - 11 * minute) }
        controller.tick()
        assertNull(store.current)
    }

    @Test fun `the clock set back during an early ring does not keep it ringing without end`() = runBlocking {
        val a = easy()
        val s = controller.begin(controller.onAlarmFired(a.id, clock.now + 20 * minute)!!)!!
        clock.changeClockBy(-6 * 60 * minute)
        tickFor(10 * minute + 2_000)
        assertNull(store.current)
        assertEquals(AlarmOutcome.MISSED, history.get(s.eventId)!!.outcome)
    }

    @Test fun `a time far further ahead than smart wake reaches is a changed clock, not an early ring`() = runBlocking {
        val a = easy()
        // The clock was set back three hours while this trigger was on its way.
        val s = controller.begin(controller.onAlarmFired(a.id, clock.now + 180 * minute)!!)!!
        tickFor(10 * minute + 2_000)
        assertNull("it must not ring for three hours and ten minutes", store.current)
        assertEquals(AlarmOutcome.MISSED, history.get(s.eventId)!!.outcome)
    }

    // ---- A6: how the early ring is delivered ----------------------------------------------------------------------

    private val scheduler = mockk<AlarmScheduler>(relaxed = true)
    private val waker = SmartWaker(scheduler, pending, runtime, clock)

    @Test fun `smart wake asks for the ring with an alarm-clock trigger for now that carries the alarm's own time`() {
        val ownTime = clock.now + 20 * minute
        runtime.setRegisteredTriggers(mapOf(4L to ownTime))
        every { pending.isScheduled(TriggerKind.ALARM, 4, 0) } returns true
        assertTrue(waker.ringNow(4, ownTime))
        verify { pending.setAlarmClock(TriggerKind.SMART_WAKE, 4, clock.now, 0, -1, ownTime) }
    }

    @Test fun `smart wake leaves alone an alarm that is not armed for the time it looked at`() {
        val ownTime = clock.now + 20 * minute
        every { pending.isScheduled(TriggerKind.ALARM, 4, 0) } returns true
        assertFalse("nothing registered", waker.ringNow(4, ownTime))
        runtime.setRegisteredTriggers(mapOf(4L to ownTime + 60 * minute))
        assertFalse("armed for another time", waker.ringNow(4, ownTime))
        runtime.setRegisteredTriggers(mapOf(4L to ownTime))
        every { pending.isScheduled(TriggerKind.ALARM, 4, 0) } returns false
        assertFalse("Android holds no trigger for it", waker.ringNow(4, ownTime))
        verify(exactly = 0) { pending.setAlarmClock(TriggerKind.SMART_WAKE, any(), any(), any(), any(), any()) }
    }

    @Test fun `the smart wake trigger rings the alarm as its own occurrence`() = runBlocking {
        val ring = mockk<RingController>(relaxed = true)
        val started = mutableListOf<RingRequest>()
        val handler = TriggerHandler(
            ring, mockk(relaxed = true), RingStarter { started += it }, scheduler, notifier, MemorySettings(), runtime, clock, SilentLog(),
            mockk(relaxed = true), mockk(relaxed = true),
        )
        val ownTime = clock.now + 20 * minute
        val request = RingRequest(4, 7, ownTime, RingKind.PRIMARY)
        coEvery { ring.onAlarmFired(4, ownTime, early = true) } returns request
        val intent = mockk<Intent> {
            every { action } returns Triggers.action(TriggerKind.SMART_WAKE)
            every { getLongExtra(Triggers.EXTRA_ID, any()) } returns 4
            every { getLongExtra(Triggers.EXTRA_AT, any()) } returns ownTime
            every { getLongExtra(Triggers.EXTRA_EVENT_ID, any()) } returns -1
            every { getIntExtra(Triggers.EXTRA_INDEX, any()) } returns 0
        }
        handler.handle(intent)
        assertEquals(listOf(request), started)
        coVerify(exactly = 0) { ring.onAlarmFired(4, ownTime, early = false) }
    }

    @Test fun `an early ring asked for an alarm that has since been moved, switched off or rung does not ring`() = runBlocking {
        val a = easy()
        val ownTime = clock.now + 20 * minute
        // Moved to another time between smart wake asking and the trigger arriving.
        runtime.setRegisteredTriggers(mapOf(a.id to ownTime + 60 * minute))
        assertNull(controller.onAlarmFired(a.id, ownTime, early = true))
        // No longer armed at all.
        runtime.setRegisteredTriggers(emptyMap())
        assertNull(controller.onAlarmFired(a.id, ownTime, early = true))
        assertTrue("nothing was recorded for a ring that did not happen", history.rows.isEmpty())

        runtime.setRegisteredTriggers(mapOf(a.id to ownTime))
        val request = controller.onAlarmFired(a.id, ownTime, early = true)
        assertNotNull(request)
        assertEquals(ownTime, request!!.scheduledAt)
        assertEquals(ownTime, history.get(request.eventId)!!.scheduledAt)
    }

    // ---- A7: the time that already rang is not armed or announced again --------------------------------------------

    private val groups = mockk<GroupRepository>().also { coEvery { it.getGroups() } returns emptyList() }
    private val exceptions = mockk<ExceptionRepository>().also { coEvery { it.getDates() } returns emptyList() }
    private val sessions = RingSessionStore()
    private val realScheduler = AlarmSchedulerImpl(
        alarms, MemoryTimers(), mockk(relaxed = true) { coEvery { getAll() } returns emptyList() }, history, MemorySettings(), NextTriggerCalculator(),
        SchedulingContextProvider(MemorySettings(), groups, exceptions, mockk(relaxed = true), clock),
        pending, clock, runtime, CountingSurfaces(), SilentLog(), mockk(relaxed = true), sessions, notifier,
    )
    private val day = 24 * 60 * minute

    /** An alarm for one hour from the test clock's start (08:00 UTC), with the heads-up and the sunrise glow on. */
    private fun nineOClock(repeating: Boolean = true) = alarms.add(
        Alarm(
            label = "work", hour = 9, minute = 0, repeatDaysMask = if (repeating) Alarm.EVERY_DAY_MASK else 0, upcomingNoticeMinutes = 30,
            sunrise = com.riyadm.wakenudge.domain.model.SunriseSettings(enabled = true, leadMinutes = 10),
        ),
    )

    private suspend fun rangEarly(a: Alarm, at: Long, outcome: AlarmOutcome = AlarmOutcome.DISMISSED): AlarmEvent {
        val id = history.start(AlarmEvent(alarmId = a.id, label = a.label, scheduledAt = at, firedAt = clock.now, endedAt = clock.now.takeIf { outcome != AlarmOutcome.RINGING }, outcome = outcome))
        return history.get(id)!!
    }

    @Test fun `after an early ring the next alarm is tomorrow's, for the list, the widgets and the re-arm before the alarm`() = runBlocking {
        val a = nineOClock()
        val today = realScheduler.nextTriggerOf(a.id)!!
        assertEquals(clock.now + 60 * minute, today)
        rangEarly(a, today)
        assertEquals(today + day, realScheduler.nextTriggerOf(a.id))
        assertEquals(today + day, realScheduler.nextAlarm()!!.at.toInstant().toEpochMilli())
    }

    @Test fun `a reschedule after an early ring arms tomorrow, with no glow or heads-up for the ring that already happened`() = runBlocking {
        val a = nineOClock()
        val today = realScheduler.nextTriggerOf(a.id)!!
        rangEarly(a, today)
        realScheduler.rescheduleAll("test")
        assertEquals(today + day, runtime.registeredTriggers()[a.id])
        verify(exactly = 0) { pending.setAlarmClock(TriggerKind.ALARM, a.id, today, any(), any(), any()) }
        verify(exactly = 0) { pending.setExact(TriggerKind.SUNRISE, a.id, any(), any(), any(), today) }
        verify(exactly = 0) { pending.setExact(TriggerKind.UPCOMING, a.id, any(), any(), any(), today) }

        realScheduler.schedule(a.id)
        assertEquals(today + day, runtime.registeredTriggers()[a.id])
        verify(exactly = 0) { pending.setAlarmClock(TriggerKind.ALARM, a.id, today, any(), any(), any()) }
    }

    @Test fun `while the early ring is still on, or snoozed, its time is not armed again either`() = runBlocking {
        val a = nineOClock()
        val today = realScheduler.nextTriggerOf(a.id)!!
        val event = rangEarly(a, today, AlarmOutcome.RINGING)
        sessions.set(RingSession(a, RingKind.PRIMARY, RingPhase.RINGING, eventId = event.id, scheduledAt = today, startedAt = clock.now))
        assertEquals(today + day, realScheduler.nextTriggerOf(a.id))
        sessions.set(null)
        history.update(event.copy(snoozeUntil = clock.now + 5 * minute))
        assertEquals(today + day, realScheduler.nextTriggerOf(a.id))
    }

    @Test fun `a ring that was cut off and is not on keeps its time armed, so the trigger can still bring it back`() = runBlocking {
        val a = nineOClock()
        val today = realScheduler.nextTriggerOf(a.id)!!
        rangEarly(a, today, AlarmOutcome.RINGING)
        assertEquals("only a time whose trigger would be turned away as a duplicate is passed over", today, realScheduler.nextTriggerOf(a.id))
    }

    @Test fun `an unreadable history never keeps an alarm from being armed for its time`() = runBlocking {
        val a = nineOClock()
        val today = realScheduler.nextTriggerOf(a.id)!!
        history.failure = java.io.IOException("database unreadable")
        realScheduler.rescheduleAll("test")
        assertEquals(today, runtime.registeredTriggers()[a.id])
    }

    @Test fun `a one-time alarm switched on again after its early ring is armed for its time`() = runBlocking {
        val a = nineOClock(repeating = false)
        val today = realScheduler.nextTriggerOf(a.id)!!
        rangEarly(a, today)
        assertEquals("the user asked for it again: it rings", today, realScheduler.nextTriggerOf(a.id))
    }

    // ---- A9: the sunrise glow ----------------------------------------------------------------------------------------

    @Test fun `smart wake acts during the alarm's own sunrise glow, and never during a ring or another alarm's glow`() {
        val a = Alarm(id = 4)
        fun session(alarm: Alarm, phase: RingPhase) = RingSession(alarm, RingKind.PRIMARY, phase, eventId = -1, scheduledAt = clock.now, startedAt = clock.now)
        assertTrue(SmartWaker.unobstructed(null, 4))
        assertTrue("its own glow is only a lead-in", SmartWaker.unobstructed(session(a, RingPhase.SUNRISE), 4))
        assertFalse(SmartWaker.unobstructed(session(a, RingPhase.RINGING), 4))
        assertFalse(SmartWaker.unobstructed(session(Alarm(id = 5), RingPhase.SUNRISE), 4))
        assertFalse(SmartWaker.unobstructed(session(Alarm(id = 5), RingPhase.RINGING), 4))
    }

    @Test fun `an early ring during the glow takes the glow over`() = runBlocking {
        val a = easy()
        val ownTime = clock.now + 10 * minute
        runtime.setRegisteredTriggers(mapOf(a.id to ownTime))
        val glow = controller.begin(controller.onSunrise(a.id, ownTime)!!)!!
        assertEquals(RingPhase.SUNRISE, glow.phase)
        val ring = controller.begin(controller.onAlarmFired(a.id, ownTime, early = true)!!)!!
        assertEquals(RingPhase.RINGING, ring.phase)
        assertEquals(ownTime, ring.scheduledAt)
        assertNotEquals(-1L, ring.eventId)
    }
}
