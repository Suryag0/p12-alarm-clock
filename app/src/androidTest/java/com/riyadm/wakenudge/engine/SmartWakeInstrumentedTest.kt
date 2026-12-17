package com.riyadm.wakenudge.engine

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.domain.model.VibrationSettings
import com.riyadm.wakenudge.domain.model.VolumeSettings
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.HistoryRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.engine.sleeptrack.SmartWaker
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smart wake's one way into the alarm: an alarm-clock trigger for "now" that carries the next alarm's own time, delivered
 * by AlarmManager through the real AlarmReceiver, trigger handler and ring controller. The ring must belong to the
 * alarm's real occurrence, and that occurrence must never ring, or be offered, a second time at its own time.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class SmartWakeInstrumentedTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var alarms: AlarmRepository
    @Inject lateinit var history: HistoryRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var ring: RingController
    @Inject lateinit var store: RingSessionStore
    @Inject lateinit var pending: PendingAlarms
    @Inject lateinit var time: TimeSource
    @Inject lateinit var runtime: RuntimeState
    @Inject lateinit var waker: SmartWaker
    /** Tests record ring requests instead of starting the real service; the request is what the trigger produced. */
    @Inject lateinit var starter: com.riyadm.wakenudge.RecordingStarter
    @Inject lateinit var diagnostics: com.riyadm.wakenudge.domain.repository.DiagnosticsLog

    private val created = mutableListOf<Long>()

    @Before fun setUp() {
        hilt.inject()
        starter.requests.clear()
    }

    /** Waits for the trigger to ask for this alarm's ring, then starts it the way the ring service would. */
    private suspend fun awaitRing(id: Long): RingRequest {
        await("the trigger to ask for alarm $id to ring") { starter.requests.any { it.alarmId == id } }
        val request = starter.requests.first { it.alarmId == id }
        assertNotNull("the ring begins", ring.begin(request))
        return request
    }

    @After fun tearDown() = runBlocking {
        if (store.current != null) ring.dismiss()
        for (id in created) {
            scheduler.cancel(id)
            alarms.getAlarm(id)?.let { alarms.delete(it.id) }
            for (kind in TriggerKind.entries) for (i in 0..3) pending.cancel(kind, id, i)
        }
        store.set(null)
        runtime.clearDurableRing()
        pending.cancel(TriggerKind.RING_SENTINEL, RingIds.SENTINEL_TRIGGER_ID)
    }

    /** Quiet, no backup, no vibration: a real ring, as short and soft as a test can make it. */
    private fun quietAlarmIn(minutes: Long, repeatMask: Int): Alarm {
        val at = time.now().plusMinutes(minutes)
        return Alarm(
            label = "smart wake test", hour = at.hour, minute = at.minute, repeatDaysMask = repeatMask,
            volume = VolumeSettings(level = 1, rampSeconds = 0, rampStartPercent = 100, escalateWhenIgnored = false),
            vibration = VibrationSettings(enabled = false),
            antiOversleep = AntiOversleepSettings(backupEnabled = false),
        )
    }

    /** Long enough for AlarmManager: it delivers a trigger set for "now" a few seconds later. */
    private fun await(what: String, timeoutMs: Long = 40_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            Thread.sleep(50)
        }
        val log = runBlocking { diagnostics.recent(30) }.joinToString("\n") { it.toString() }
        fail("timed out waiting for: $what; service start failure: ${runtime.lastServiceStartFailure}; current: ${store.current}\n$log")
    }

    @Test fun ringingEarlyRingsTheRealOccurrenceOnceAndArmsTheNextDay() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, Alarm.EVERY_DAY_MASK)).also { created += it }
        scheduler.schedule(id)
        val scheduledAt = scheduler.nextTriggerOf(id)!!
        assertEquals("smart wake looks at this alarm", id, waker.nextAlarm()?.alarm?.id)

        assertTrue("the early trigger was registered", waker.ringNow(id, scheduledAt))
        assertTrue("the alarm's own trigger is still in place while the early one is on its way", pending.isScheduled(TriggerKind.ALARM, id))
        val request = awaitRing(id)
        assertEquals("the ring is for the alarm's own time", scheduledAt, request.scheduledAt)
        assertEquals(RingKind.PRIMARY, request.kind)

        val event = history.findOccurrence(id, scheduledAt)
        assertNotNull("the ring is recorded as the alarm's own occurrence", event)
        assertEquals(scheduledAt, event!!.scheduledAt)
        assertTrue("it fired before its time", event.firedAt < scheduledAt)
        assertEquals(AlarmOutcome.RINGING, event.outcome)
        assertTrue("the next occurrence is armed", pending.isScheduled(TriggerKind.ALARM, id))
        assertTrue("and it is a later one", runtime.registeredTriggers().getValue(id) > scheduledAt)

        assertTrue(ring.dismiss())
        await("the ring to end") { store.current == null }
        assertEquals(AlarmOutcome.DISMISSED, history.findOccurrence(id, scheduledAt)!!.outcome)
        // The alarm time comes: the same occurrence delivered again must not ring a second time.
        assertNull("no second ring at the alarm time", ring.onAlarmFired(id, scheduledAt))
        // Anything that reschedules before that time must not arm or show it again.
        scheduler.rescheduleAll("test")
        assertTrue("the time that already rang is not offered again", scheduler.nextTriggerOf(id)!! > scheduledAt)
        assertTrue(runtime.registeredTriggers().getValue(id) > scheduledAt)
    }

    @Test fun anEarlyRingAskedForATimeTheAlarmIsNoLongerArmedForDoesNotRing() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, Alarm.EVERY_DAY_MASK)).also { created += it }
        scheduler.schedule(id)
        val scheduledAt = scheduler.nextTriggerOf(id)!!
        assertFalse("smart wake itself refuses a time the alarm is not armed for", waker.ringNow(id, scheduledAt + 60_000))
        // The alarm was moved after smart wake asked: the trigger arrives with the old time and is turned away.
        assertNull(ring.onAlarmFired(id, scheduledAt - 60_000, early = true))
        assertNull("nothing was recorded", history.findOccurrence(id, scheduledAt - 60_000))
        assertTrue("the alarm is still armed for its own time", pending.isScheduled(TriggerKind.ALARM, id))
        assertEquals(scheduledAt, runtime.registeredTriggers()[id])
    }

    @Test fun aOneTimeAlarmRungEarlySwitchesItselfOffAndKeepsNoTrigger() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, 0)).also { created += it }
        scheduler.schedule(id)
        val scheduledAt = scheduler.nextTriggerOf(id)!!

        assertTrue(waker.ringNow(id, scheduledAt))
        awaitRing(id)
        assertEquals(scheduledAt, history.findOccurrence(id, scheduledAt)!!.scheduledAt)
        assertFalse("a one-time alarm is off once it has rung", alarms.getAlarm(id)!!.enabled)
        assertFalse("and nothing is left to ring at its time", pending.isScheduled(TriggerKind.ALARM, id))
        assertTrue(ring.dismiss())
    }

    @Test fun anAlarmWithNoRegisteredTriggerIsNotRung() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, Alarm.EVERY_DAY_MASK).copy(enabled = false)).also { created += it }
        scheduler.schedule(id)
        assertFalse(pending.isScheduled(TriggerKind.ALARM, id))
        assertFalse(waker.ringNow(id, time.nowMillis() + 20 * 60_000L))
        Thread.sleep(1_500)
        assertTrue("nothing asked to ring", starter.requests.none { it.alarmId == id })
    }
}
