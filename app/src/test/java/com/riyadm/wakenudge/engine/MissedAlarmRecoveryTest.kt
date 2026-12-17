package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.data.backup.CountingSurfaces
import com.riyadm.wakenudge.data.backup.RecordingScheduler
import com.riyadm.wakenudge.data.backup.SilentLog
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmEvent
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.engine.notify.Notifier
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An alarm that fell due while the phone was off rings if the phone is back within the alarm's window, and is reported as missed if not. */
class MissedAlarmRecoveryTest {
    private val clock = TestClock()
    private val alarms = MemoryAlarms()
    private val history = MemoryHistory()
    private val notifier = mockk<Notifier>(relaxed = true)
    private val pending = mockk<PendingAlarms>(relaxed = true).also {
        every { it.setAlarmClock(any(), any(), any(), any(), any(), any()) } returns true
    }
    private val scheduler = RecordingScheduler()
    private val log = SilentLog()
    private val runtime = realRuntime()
    private val started = mutableListOf<RingRequest>()
    private val controller = RingController(
        RingSessionStore(), alarms, history, MemoryTimers(), MemorySettings(), scheduler, mockk(relaxed = true), pending, runtime, clock, notifier, CountingSurfaces(), log,
    )
    private val recovery = MissedAlarmRecovery(alarms, history, controller, { started += it }, scheduler, notifier, clock, log)

    private fun alarm(window: Int) = alarms.add(
        Alarm(label = "work", hour = 7, minute = 0, repeatDaysMask = Alarm.EVERY_DAY_MASK, antiOversleep = AntiOversleepSettings(resumeWindowMinutes = window)),
    )

    private fun lateBy(window: Int, minutes: Long, rings: Boolean) = runBlocking {
        val a = alarm(window)
        val at = clock.now - minutes * 60_000L
        recovery.process(mapOf(a.id to at), dueBy = clock.now)
        assertEquals("$minutes min late on a $window min window", rings, started.any { it.alarmId == a.id })
        val event = history.rows.values.single { it.alarmId == a.id }
        if (rings) {
            assertEquals(AlarmOutcome.RINGING, event.outcome)
            verify(exactly = 0) { notifier.showMissed(any(), any()) }
        } else {
            assertEquals(AlarmOutcome.MISSED, event.outcome)
            verify { notifier.showMissed(any(), at) }
        }
    }

    @Test fun `Easy rings within 10 minutes`() = lateBy(10, 10, true)

    @Test fun `Easy past 10 minutes is missed`() = lateBy(10, 11, false)

    @Test fun `Normal rings within 2 hours`() = lateBy(120, 120, true)

    @Test fun `Normal past 2 hours is missed`() = lateBy(120, 121, false)

    @Test fun `Hard and No mercy ring within 12 hours`() = lateBy(720, 720, true)

    @Test fun `Hard and No mercy past 12 hours are missed`() = lateBy(720, 721, false)

    @Test fun `a window shorter than 10 minutes keeps the 10 minutes every alarm has always had`() = lateBy(0, 10, true)

    @Test fun `an occurrence that already rang is not repeated`() = runBlocking {
        val a = alarm(720)
        val at = clock.now - 60 * 60_000L
        history.start(AlarmEvent(alarmId = a.id, label = "work", scheduledAt = at, firedAt = at, outcome = AlarmOutcome.DISMISSED))
        recovery.process(mapOf(a.id to at), dueBy = clock.now)
        assertTrue(started.isEmpty())
    }

    @Test fun `a one-time alarm past its window is switched off, not left for tomorrow`() = runBlocking {
        val a = alarms.add(Alarm(label = "once", hour = 7, minute = 0, antiOversleep = AntiOversleepSettings(resumeWindowMinutes = 120)))
        recovery.process(mapOf(a.id to clock.now - 121 * 60_000L), dueBy = clock.now)
        assertFalse(alarms.rows.getValue(a.id).enabled)
    }

    // ---- a clock that was wrong ---------------------------------------------------------------------------------------

    @Test fun `a time years in the past is a clock that was wrong - a one-time alarm stays on and nothing is reported`() = runBlocking {
        // The phone booted with its clock reset, armed "the next 07:00" of that old date, and then got the real time.
        val once = alarms.add(Alarm(label = "once", hour = 7, minute = 0))
        val daily = alarm(120)
        val longAgo = clock.now - 5 * 365 * 24 * 3_600_000L
        recovery.process(mapOf(once.id to longAgo, daily.id to longAgo + 60_000), dueBy = clock.now)
        assertTrue("tomorrow's one-time alarm is still on", alarms.rows.getValue(once.id).enabled)
        assertTrue("no missed alarm dated years ago", history.rows.isEmpty())
        assertTrue("and nothing rings out of nowhere", started.isEmpty())
        verify(exactly = 0) { notifier.showMissed(any(), any()) }
    }

    @Test fun `days late is still a phone that was off - reported as missed, and a one-time alarm switched off`() = runBlocking {
        val once = alarms.add(Alarm(label = "once", hour = 7, minute = 0))
        val at = clock.now - 6 * 24 * 3_600_000L
        recovery.process(mapOf(once.id to at), dueBy = clock.now)
        assertFalse(alarms.rows.getValue(once.id).enabled)
        assertEquals(AlarmOutcome.MISSED, history.rows.values.single().outcome)
        verify { notifier.showMissed(any(), at) }
    }

    // ---- the watchdog --------------------------------------------------------------------------------------------------

    private fun watchdog(): android.content.Intent = mockk {
        every { action } returns Triggers.action(TriggerKind.WATCHDOG)
        every { getLongExtra(any(), any()) } answers { secondArg() }
        every { getIntExtra(any(), any()) } returns 0
    }

    /** A handler whose reschedule moves the alarm on to tomorrow, as the real one does. */
    private fun handler(alarmId: Long): TriggerHandler {
        val rescheduling = mockk<com.riyadm.wakenudge.domain.scheduling.AlarmScheduler>(relaxed = true)
        io.mockk.coEvery { rescheduling.rescheduleAll(any()) } coAnswers { runtime.setRegisteredTriggers(mapOf(alarmId to clock.now + 23 * 3_600_000L)) }
        return TriggerHandler(
            controller, mockk(relaxed = true), { started += it }, rescheduling, notifier, MemorySettings(), runtime, clock, log, mockk(relaxed = true), recovery,
        )
    }

    @Test fun `the watchdog finds an alarm whose trigger was lost and reports it, instead of quietly moving it on`() = runBlocking {
        val a = alarm(10)
        val at = clock.now - 20 * 60_000L
        runtime.setRegisteredTriggers(mapOf(a.id to at))
        handler(a.id).handle(watchdog())
        assertEquals(AlarmOutcome.MISSED, history.rows.values.single { it.alarmId == a.id }.outcome)
        verify { notifier.showMissed(any(), at) }
    }

    @Test fun `the watchdog rings an alarm whose trigger was lost a moment ago`() = runBlocking {
        val a = alarm(10)
        runtime.setRegisteredTriggers(mapOf(a.id to clock.now - 3 * 60_000L))
        handler(a.id).handle(watchdog())
        assertEquals(1, started.count { it.alarmId == a.id })
    }

    @Test fun `the watchdog leaves alone an alarm that rang, and one that is not due yet`() = runBlocking {
        val rang = alarm(10)
        val later = alarm(10)
        val at = clock.now - 20 * 60_000L
        history.start(AlarmEvent(alarmId = rang.id, label = "work", scheduledAt = at, firedAt = at, outcome = AlarmOutcome.DISMISSED))
        runtime.setRegisteredTriggers(mapOf(rang.id to at, later.id to clock.now + 60_000L))
        handler(rang.id).handle(watchdog())
        assertTrue(started.isEmpty())
        assertEquals(1, history.rows.size)
        verify(exactly = 0) { notifier.showMissed(any(), any()) }
    }

    @Test fun `an unreadable database still rings an overdue alarm, within the window its saved copy has`() = runBlocking {
        val a = alarm(720).copy(missions = listOf(com.riyadm.wakenudge.domain.model.MissionConfig(com.riyadm.wakenudge.domain.model.MissionType.MATH)))
        AlarmSnapshots(runtime, log).update(a)
        alarms.failReads = IOException("database unreadable")
        history.failure = IOException("database unreadable")
        recovery.process(mapOf(a.id to clock.now - 300 * 60_000L), dueBy = clock.now)
        assertEquals(1, started.count { it.alarmId == a.id })
    }

    @Test fun `an unreadable database with no saved copy rings within the plain 10 minutes and not after`() = runBlocking {
        alarms.failReads = IOException("database unreadable")
        history.failure = IOException("database unreadable")
        recovery.process(mapOf(41L to clock.now - 9 * 60_000L, 42L to clock.now - 11 * 60_000L), dueBy = clock.now)
        assertEquals(listOf(41L), started.map { it.alarmId })
    }

    @Test fun `an unreadable history alone still rings an overdue alarm`() = runBlocking {
        val a = alarm(120)
        history.failure = IOException("database unreadable")
        recovery.process(mapOf(a.id to clock.now - 60 * 60_000L), dueBy = clock.now)
        assertEquals(1, started.count { it.alarmId == a.id })
    }

    @Test fun `past the window with an unwritable history the user is still told`() = runBlocking {
        val a = alarm(10)
        history.failure = IOException("disk full")
        val at = clock.now - 60 * 60_000L
        recovery.process(mapOf(a.id to at), dueBy = clock.now)
        assertTrue(started.isEmpty())
        verify { notifier.showMissed(any(), at) }
    }
}
