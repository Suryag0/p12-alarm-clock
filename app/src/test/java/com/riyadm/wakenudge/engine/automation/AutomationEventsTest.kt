package com.riyadm.wakenudge.engine.automation

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmEvent
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.WakeCheckStatus
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.automation.AutomationContract.ACTION_DISMISSED
import com.riyadm.wakenudge.engine.automation.AutomationContract.ACTION_MISSED
import com.riyadm.wakenudge.engine.automation.AutomationContract.ACTION_RINGING
import com.riyadm.wakenudge.engine.automation.AutomationContract.ACTION_SNOOZED
import com.riyadm.wakenudge.engine.automation.AutomationContract.ACTION_WAKE_CHECK_FAILED
import com.riyadm.wakenudge.engine.automation.AutomationContract.ACTION_WAKE_CHECK_PASSED
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_ALARM_ID
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_EMERGENCY_STOP
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_LABEL
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_RING_KIND
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_SCHEDULED_AT
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_SNOOZE_UNTIL
import com.riyadm.wakenudge.engine.automation.AutomationContract.EXTRA_TEST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationEventsTest {
    private val scheduled = 1_764_565_200_000L // 2025-12-01T05:00Z

    private fun ring(
        id: Long = 7,
        label: String = "Work",
        kind: RingKind = RingKind.PRIMARY,
        phase: RingPhase = RingPhase.RINGING,
        eventId: Long = 40,
        timerId: Long = 0,
        startedAt: Long = scheduled,
    ) = RingSession(Alarm(id = id, label = label), kind, phase, eventId, scheduled, startedAt, timerId = timerId)

    private fun history(
        id: Long = 40,
        outcome: AlarmOutcome = AlarmOutcome.RINGING,
        snoozeUntil: Long = 0,
        wakeCheck: WakeCheckStatus = WakeCheckStatus.NONE,
        alarmId: Long = 7,
        label: String = "Work",
    ) = AlarmEvent(id = id, alarmId = alarmId, label = label, scheduledAt = scheduled, firedAt = scheduled, outcome = outcome, snoozeUntil = snoozeUntil, wakeCheck = wakeCheck)

    // ---- the contract --------------------------------------------------------------------------------------------

    @Test fun `the action and extra names are stable`() {
        assertEquals("com.riyadm.wakenudge.action.ALARM_RINGING", ACTION_RINGING)
        assertEquals("com.riyadm.wakenudge.action.ALARM_SNOOZED", ACTION_SNOOZED)
        assertEquals("com.riyadm.wakenudge.action.ALARM_DISMISSED", ACTION_DISMISSED)
        assertEquals("com.riyadm.wakenudge.action.ALARM_MISSED", ACTION_MISSED)
        assertEquals("com.riyadm.wakenudge.action.WAKE_CHECK_PASSED", ACTION_WAKE_CHECK_PASSED)
        assertEquals("com.riyadm.wakenudge.action.WAKE_CHECK_FAILED", ACTION_WAKE_CHECK_FAILED)
        assertEquals(
            listOf("alarm_id", "label", "scheduled_at", "test", "ring_kind", "snooze_until", "emergency_stop"),
            listOf(EXTRA_ALARM_ID, EXTRA_LABEL, EXTRA_SCHEDULED_AT, EXTRA_TEST, EXTRA_RING_KIND, EXTRA_SNOOZE_UNTIL, EXTRA_EMERGENCY_STOP),
        )
    }

    // ---- which ring change sends what ----------------------------------------------------------------------------

    @Test fun `an alarm starting to ring is announced once with its extras`() {
        val t = RingTransitions()
        val steps = t.onSession(ring())
        val announce = steps.single() as RingTransitions.Step.Send
        assertEquals(ACTION_RINGING, announce.event.action)
        assertEquals(
            mapOf(EXTRA_ALARM_ID to 7L, EXTRA_LABEL to "Work", EXTRA_SCHEDULED_AT to scheduled, EXTRA_TEST to false, EXTRA_RING_KIND to "primary"),
            announce.event.extras,
        )
        // The session changes many times while it rings (intensified, missions, mutes): none of that is a new ring.
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(ring().copy(intensified = true, missionsDone = 1)))
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(ring().copy(silencedUntil = 99)))
    }

    @Test fun `the silent sunrise glow is not a ring, the sound after it is`() {
        val t = RingTransitions()
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(ring(phase = RingPhase.SUNRISE)))
        assertEquals(ACTION_RINGING, (t.onSession(ring()).single() as RingTransitions.Step.Send).event.action)
    }

    @Test fun `a sunrise glow that goes away without ringing sends nothing`() {
        val t = RingTransitions()
        t.onSession(ring(phase = RingPhase.SUNRISE))
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(null))
    }

    @Test fun `a ring going away asks for its outcome`() {
        val t = RingTransitions()
        t.onSession(ring())
        val ended = t.onSession(null).single() as RingTransitions.Step.Ended
        assertEquals(40L, ended.ring.eventId)
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(null))
    }

    @Test fun `timers are never sent`() {
        val t = RingTransitions()
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(ring(kind = RingKind.TIMER, eventId = -1, timerId = 3)))
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(null))
    }

    @Test fun `an alarm taking over from a timer is announced`() {
        val t = RingTransitions()
        t.onSession(ring(kind = RingKind.TIMER, eventId = -1, timerId = 3))
        assertEquals(ACTION_RINGING, (t.onSession(ring()).single() as RingTransitions.Step.Send).event.action)
    }

    @Test fun `a timer taking over from an alarm ends the alarm and announces nothing`() {
        val t = RingTransitions()
        t.onSession(ring())
        val steps = t.onSession(ring(kind = RingKind.TIMER, eventId = -1, timerId = 3))
        assertEquals(40L, (steps.single() as RingTransitions.Step.Ended).ring.eventId)
    }

    @Test fun `another alarm taking over ends the first and announces the second`() {
        val t = RingTransitions()
        t.onSession(ring())
        val steps = t.onSession(ring(id = 8, label = "Gym", eventId = 41))
        assertEquals(2, steps.size)
        assertEquals(40L, (steps[0] as RingTransitions.Step.Ended).ring.eventId)
        assertEquals(8L, (steps[1] as RingTransitions.Step.Send).event.extras[EXTRA_ALARM_ID])
    }

    @Test fun `a backup taking over the same ring in place is not a new ring`() {
        val t = RingTransitions()
        t.onSession(ring())
        assertEquals(emptyList<RingTransitions.Step>(), t.onSession(ring(kind = RingKind.BACKUP).copy(intensified = true)))
    }

    @Test fun `a snooze coming back is announced again, with its kind`() {
        val t = RingTransitions()
        t.onSession(ring())
        t.onSession(null)
        val again = t.onSession(ring(kind = RingKind.SNOOZE_RETURN, startedAt = scheduled + 600_000)).single() as RingTransitions.Step.Send
        assertEquals("snooze_return", again.event.extras[EXTRA_RING_KIND])
        assertEquals(scheduled, again.event.extras[EXTRA_SCHEDULED_AT])
    }

    @Test fun `each ring kind has a stable name`() {
        assertEquals(
            mapOf(
                RingKind.PRIMARY to "primary", RingKind.SNOOZE_RETURN to "snooze_return", RingKind.BACKUP to "backup",
                RingKind.WAKE_CHECK_RERING to "wake_check_rering", RingKind.TEST to "test",
            ),
            RingKind.entries.filter { it != RingKind.TIMER }.associateWith { AutomationContract.ringKindName(it) },
        )
    }

    @Test fun `a test alarm is sent, marked as a test`() {
        val t = RingTransitions()
        val send = t.onSession(ring(kind = RingKind.TEST, eventId = -1)).single() as RingTransitions.Step.Send
        assertEquals(true, send.event.extras[EXTRA_TEST])
        assertEquals("test", send.event.extras[EXTRA_RING_KIND])
    }

    @Test fun `an empty label is sent as empty text`() {
        val send = RingTransitions().onSession(ring(label = "")).single() as RingTransitions.Step.Send
        assertEquals("", send.event.extras[EXTRA_LABEL])
    }

    // ---- the outcome, from the history -------------------------------------------------------------------------------

    private fun ended(session: RingSession = ring()): RingSnapshot {
        val t = RingTransitions()
        t.onSession(session)
        return (t.onSession(null).single() as RingTransitions.Step.Ended).ring
    }

    @Test fun `a dismissal sends dismissed`() {
        val r = RingOutcome.resolve(ended(), history(outcome = AlarmOutcome.DISMISSED), readable = true) as RingOutcome.Resolution.Send
        assertEquals(ACTION_DISMISSED, r.event.action)
        assertEquals(
            mapOf(EXTRA_ALARM_ID to 7L, EXTRA_LABEL to "Work", EXTRA_SCHEDULED_AT to scheduled, EXTRA_TEST to false, EXTRA_EMERGENCY_STOP to false),
            r.event.extras,
        )
    }

    @Test fun `an Emergency stop sends dismissed, marked as such`() {
        val r = RingOutcome.resolve(ended(), history(outcome = AlarmOutcome.EMERGENCY_STOPPED), readable = true) as RingOutcome.Resolution.Send
        assertEquals(ACTION_DISMISSED, r.event.action)
        assertEquals(true, r.event.extras[EXTRA_EMERGENCY_STOP])
    }

    @Test fun `a snooze sends snoozed with the time it rings again`() {
        val until = scheduled + 9 * 60_000
        val r = RingOutcome.resolve(ended(), history(snoozeUntil = until), readable = true) as RingOutcome.Resolution.Send
        assertEquals(ACTION_SNOOZED, r.event.action)
        assertEquals(
            mapOf(EXTRA_ALARM_ID to 7L, EXTRA_LABEL to "Work", EXTRA_SCHEDULED_AT to scheduled, EXTRA_TEST to false, EXTRA_SNOOZE_UNTIL to until),
            r.event.extras,
        )
    }

    @Test fun `a ring left unanswered sends missed`() {
        val r = RingOutcome.resolve(ended(), history(outcome = AlarmOutcome.MISSED), readable = true) as RingOutcome.Resolution.Send
        assertEquals(ACTION_MISSED, r.event.action)
    }

    @Test fun `a history that has not caught up yet is undecided`() {
        assertEquals(RingOutcome.Resolution.Undecided, RingOutcome.resolve(ended(), history(), readable = true))
    }

    @Test fun `an unreadable or missing history sends nothing rather than a guess`() {
        assertEquals(RingOutcome.Resolution.Nothing, RingOutcome.resolve(ended(), null, readable = false))
        assertEquals(RingOutcome.Resolution.Nothing, RingOutcome.resolve(ended(), null, readable = true))
    }

    @Test fun `a test alarm has no history so gone means dismissed, marked as a test`() {
        val r = RingOutcome.resolve(ended(ring(kind = RingKind.TEST, eventId = -1)), null, readable = true) as RingOutcome.Resolution.Send
        assertEquals(ACTION_DISMISSED, r.event.action)
        assertEquals(true, r.event.extras[EXTRA_TEST])
        assertEquals(false, r.event.extras[EXTRA_EMERGENCY_STOP])
    }

    @Test fun `the label and time come from the ring, not a history row of another alarm`() {
        val r = RingOutcome.resolve(ended(), history(outcome = AlarmOutcome.DISMISSED, alarmId = 99, label = "Other"), readable = true)
        assertEquals(RingOutcome.Resolution.Nothing, r)
    }

    // ---- the still-awake check ---------------------------------------------------------------------------------------

    @Test fun `the first look at the history only remembers what is pending`() {
        val w = WakeCheckWatch()
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(history(wakeCheck = WakeCheckStatus.PASSED), history(id = 41, wakeCheck = WakeCheckStatus.PENDING))))
    }

    @Test fun `a pending check that passes or fails is sent once`() {
        val w = WakeCheckWatch()
        w.onHistory(listOf(history(id = 40, wakeCheck = WakeCheckStatus.PENDING), history(id = 41, wakeCheck = WakeCheckStatus.PENDING)))
        val sent = w.onHistory(listOf(history(id = 40, wakeCheck = WakeCheckStatus.PASSED), history(id = 41, wakeCheck = WakeCheckStatus.FAILED)))
        assertEquals(listOf(ACTION_WAKE_CHECK_PASSED, ACTION_WAKE_CHECK_FAILED), sent.map { it.action })
        assertEquals(mapOf(EXTRA_ALARM_ID to 7L, EXTRA_LABEL to "Work", EXTRA_SCHEDULED_AT to scheduled, EXTRA_TEST to false), sent[0].extras)
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(history(id = 40, wakeCheck = WakeCheckStatus.PASSED), history(id = 41, wakeCheck = WakeCheckStatus.FAILED))))
    }

    @Test fun `a cancelled check or one that was never pending sends nothing`() {
        val w = WakeCheckWatch()
        w.onHistory(listOf(history(id = 40, wakeCheck = WakeCheckStatus.PENDING)))
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(history(id = 40, wakeCheck = WakeCheckStatus.CANCELLED))))
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(history(id = 40, wakeCheck = WakeCheckStatus.CANCELLED), history(id = 42, wakeCheck = WakeCheckStatus.PASSED))))
    }

    @Test fun `a check that becomes pending later is followed too`() {
        val w = WakeCheckWatch()
        w.onHistory(emptyList())
        w.onHistory(listOf(history(id = 40, outcome = AlarmOutcome.DISMISSED, wakeCheck = WakeCheckStatus.PENDING)))
        val sent = w.onHistory(listOf(history(id = 40, outcome = AlarmOutcome.DISMISSED, wakeCheck = WakeCheckStatus.FAILED)))
        assertEquals(ACTION_WAKE_CHECK_FAILED, sent.single().action)
    }

    // ---- a snoozed alarm dismissed with no ring on screen -----------------------------------------------------------

    private fun snoozed(id: Long = 40, until: Long = scheduled + 300_000) = history(id = id, snoozeUntil = until).copy(snoozeCount = 1)

    private fun dismissedLater(id: Long = 40, outcome: AlarmOutcome = AlarmOutcome.DISMISSED, endedAt: Long = scheduled + 60_000) =
        history(id = id, outcome = outcome).copy(snoozeCount = 1, endedAt = endedAt)

    @Test fun `a snoozed alarm dismissed from its notification is sent as dismissed`() {
        // No ring session exists then, so nothing but the history tells of it.
        val w = SnoozeDismissalWatch()
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(snoozed())))
        val sent = w.onHistory(listOf(dismissedLater())).single()
        assertEquals(ACTION_DISMISSED, sent.action)
        assertEquals(
            mapOf(EXTRA_ALARM_ID to 7L, EXTRA_LABEL to "Work", EXTRA_SCHEDULED_AT to scheduled, EXTRA_TEST to false, EXTRA_EMERGENCY_STOP to false),
            sent.extras,
        )
        assertEquals("only once", emptyList<AutomationEvent>(), w.onHistory(listOf(dismissedLater())))
    }

    @Test fun `a snoozed alarm ended as an Emergency stop says so`() {
        val w = SnoozeDismissalWatch()
        w.onHistory(listOf(snoozed()))
        assertEquals(true, w.onHistory(listOf(dismissedLater(outcome = AlarmOutcome.EMERGENCY_STOPPED))).single().extras[EXTRA_EMERGENCY_STOP])
    }

    @Test fun `a snooze that rings again and is dismissed on the ring screen is left to the ring`() {
        // The engine clears the snooze as the ring comes back, so the row was not waiting when it was dismissed.
        val w = SnoozeDismissalWatch()
        w.onHistory(listOf(snoozed()))
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(history(snoozeUntil = 0).copy(snoozeCount = 1))))
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(dismissedLater())))
        assertTrue("the ring's own outcome is still to be sent", w.claim(40))
    }

    @Test fun `a dismissal seen by both the history and the ring is sent once`() {
        // Snoozed and dismissed from the notification within the moment the ring's outcome is read: both see "dismissed".
        val w = SnoozeDismissalWatch()
        w.onHistory(listOf(snoozed()))
        assertEquals(1, w.onHistory(listOf(dismissedLater())).size)
        assertEquals(false, w.claim(40))
        // The other way round: the ring sent it first.
        val other = SnoozeDismissalWatch()
        other.onHistory(listOf(snoozed()))
        assertTrue(other.claim(40))
        assertEquals(emptyList<AutomationEvent>(), other.onHistory(listOf(dismissedLater())))
    }

    @Test fun `a row that rings again can be dismissed again`() {
        // A still-awake re-ring opens the same history row a second time.
        val w = SnoozeDismissalWatch()
        assertTrue(w.claim(40))
        assertEquals(false, w.claim(40))
        w.onRingAnnounced(40)
        assertTrue(w.claim(40))
    }

    @Test fun `a test alarm has no history row and is never held back`() {
        val w = SnoozeDismissalWatch()
        assertTrue(w.claim(-1))
        assertTrue(w.claim(-1))
    }

    @Test fun `the first look at the history replays nothing when the feature was just switched on`() {
        val w = SnoozeDismissalWatch()
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(dismissedLater(), dismissedLater(id = 41))))
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(dismissedLater(), dismissedLater(id = 41))))
    }

    @Test fun `a dismissal that woke the app is not lost to the first look`() {
        // The tap on Dismiss started the process: the row can already say dismissed when the history is first read.
        val started = scheduled + 50_000
        val w = SnoozeDismissalWatch(watchingSince = started)
        val first = listOf(
            dismissedLater(id = 40, endedAt = started + 200),
            // Before this process started: not ours to tell.
            dismissedLater(id = 41, endedAt = started - 1).copy(alarmId = 8),
            // Never snoozed: a ring ended it, and the ring tells of it.
            history(id = 42, outcome = AlarmOutcome.DISMISSED, alarmId = 9).copy(endedAt = started + 200),
            history(id = 43, outcome = AlarmOutcome.MISSED, alarmId = 10).copy(snoozeCount = 1, endedAt = started + 200),
        )
        assertEquals(listOf<Any?>(7L), w.onHistory(first).map { it.extras[EXTRA_ALARM_ID] })
        assertEquals("only once", emptyList<AutomationEvent>(), w.onHistory(first))
        assertEquals("and the ring's reading of the same row is held back", false, w.claim(40))
    }

    @Test fun `a snoozed alarm that is missed, or a row of another ring, sends nothing`() {
        val w = SnoozeDismissalWatch()
        w.onHistory(listOf(snoozed()))
        assertEquals(emptyList<AutomationEvent>(), w.onHistory(listOf(history(outcome = AlarmOutcome.MISSED).copy(snoozeCount = 1))))
        // A restore can put another ring under the same row id.
        val other = SnoozeDismissalWatch()
        other.onHistory(listOf(snoozed()))
        assertEquals(emptyList<AutomationEvent>(), other.onHistory(listOf(dismissedLater().copy(alarmId = 9))))
        val moved = SnoozeDismissalWatch()
        moved.onHistory(listOf(snoozed()))
        assertEquals(emptyList<AutomationEvent>(), moved.onHistory(listOf(dismissedLater().copy(scheduledAt = scheduled - 86_400_000))))
    }

    @Test fun `a snooze taken later is followed too`() {
        val w = SnoozeDismissalWatch()
        w.onHistory(listOf(history()))
        w.onHistory(listOf(snoozed()))
        assertEquals(ACTION_DISMISSED, w.onHistory(listOf(dismissedLater())).single().action)
    }

    @Test fun `every extra is a long, text or a boolean`() {
        val t = RingTransitions()
        val all = listOf((t.onSession(ring()).single() as RingTransitions.Step.Send).event) +
            (RingOutcome.resolve(ended(), history(snoozeUntil = 5), true) as RingOutcome.Resolution.Send).event
        assertTrue(all.flatMap { it.extras.values }.all { it is Long || it is String || it is Boolean })
    }
}
