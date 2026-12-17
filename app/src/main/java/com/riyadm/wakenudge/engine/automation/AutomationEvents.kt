package com.riyadm.wakenudge.engine.automation

import com.riyadm.wakenudge.domain.model.AlarmEvent
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.WakeCheckStatus
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession

/**
 * The broadcasts automation apps (Tasker, MacroDroid, Home Assistant's companion app…) can react to, when the user switched
 * them on in Settings. The names are a public contract: they never change, whatever the build (the debug build's package
 * name does not leak into them). docs/ARCHITECTURE.md lists them for users.
 */
object AutomationContract {
    private const val ACTION = "com.riyadm.wakenudge.action."

    /** An alarm (or a test alarm) started to sound. Not the silent sunrise glow before it. */
    const val ACTION_RINGING = ACTION + "ALARM_RINGING"
    const val ACTION_SNOOZED = ACTION + "ALARM_SNOOZED"
    /** Dismissed, or stopped with Emergency stop ([EXTRA_EMERGENCY_STOP]). */
    const val ACTION_DISMISSED = ACTION + "ALARM_DISMISSED"
    /** Rang until its ring timeout without an answer; a backup ring may follow. */
    const val ACTION_MISSED = ACTION + "ALARM_MISSED"
    const val ACTION_WAKE_CHECK_PASSED = ACTION + "WAKE_CHECK_PASSED"
    const val ACTION_WAKE_CHECK_FAILED = ACTION + "WAKE_CHECK_FAILED"

    /** Long: the alarm's id, stable while the alarm exists. */
    const val EXTRA_ALARM_ID = "alarm_id"
    /** String: the alarm's label; empty when it has none. */
    const val EXTRA_LABEL = "label"
    /** Long: when the alarm was set to ring, epoch milliseconds; for a snooze or backup ring, the original time. */
    const val EXTRA_SCHEDULED_AT = "scheduled_at"
    /** Boolean: a test alarm (Alarm Health). On every event. */
    const val EXTRA_TEST = "test"
    /** String, on [ACTION_RINGING]: see [ringKindName]. */
    const val EXTRA_RING_KIND = "ring_kind"
    /** Long, on [ACTION_SNOOZED]: when the snooze ends and the alarm rings again, epoch milliseconds. */
    const val EXTRA_SNOOZE_UNTIL = "snooze_until"
    /** Boolean, on [ACTION_DISMISSED]: the ring was ended with Emergency stop rather than dismissed. */
    const val EXTRA_EMERGENCY_STOP = "emergency_stop"

    /** `primary`, `snooze_return`, `backup`, `wake_check_rering` or `test`. Timers are never sent. */
    fun ringKindName(kind: RingKind): String = kind.name.lowercase()
}

/** One broadcast: its action and its extras (each a Long, a String or a Boolean). */
data class AutomationEvent(val action: String, val extras: Map<String, Any>)

/** What is remembered of a ring that was announced, to tell its outcome once it has gone. */
data class RingSnapshot(
    val alarmId: Long,
    val eventId: Long,
    val label: String,
    val scheduledAt: Long,
    val test: Boolean,
) {
    fun base(): Map<String, Any> = mapOf(
        AutomationContract.EXTRA_ALARM_ID to alarmId,
        AutomationContract.EXTRA_LABEL to label,
        AutomationContract.EXTRA_SCHEDULED_AT to scheduledAt,
        AutomationContract.EXTRA_TEST to test,
    )
}

/**
 * Turns the ring session, as [com.riyadm.wakenudge.engine.RingSessionStore.session] emits it, into broadcasts. Feed every
 * value, in order. A ring is one (alarm, timer, history row): the many updates while it rings (louder, a mission done, a
 * mute, a backup taking over in place) are not new rings. Timers and the silent sunrise glow are never announced.
 */
class RingTransitions {
    sealed interface Step {
        /** Send this now. */
        data class Send(val event: AutomationEvent) : Step
        /** An announced ring has gone: read its outcome from the history (see [RingOutcome]). */
        data class Ended(val ring: RingSnapshot) : Step
    }

    private data class Key(val alarmId: Long, val timerId: Long, val eventId: Long)

    private var announced: Pair<Key, RingSnapshot>? = null

    fun onSession(session: RingSession?): List<Step> {
        val ringing = session?.takeIf { it.phase == RingPhase.RINGING && !it.isTimer }
        val key = ringing?.let { Key(it.alarm.id, it.timerId, it.eventId) }
        val previous = announced
        if (previous != null && previous.first == key) return emptyList()
        val steps = mutableListOf<Step>()
        if (previous != null) {
            steps += Step.Ended(previous.second)
            announced = null
        }
        if (ringing != null && key != null) {
            val snapshot = RingSnapshot(ringing.alarm.id, ringing.eventId, ringing.alarm.label, ringing.scheduledAt, ringing.isTest)
            announced = key to snapshot
            steps += Step.Send(
                AutomationEvent(AutomationContract.ACTION_RINGING, snapshot.base() + (AutomationContract.EXTRA_RING_KIND to AutomationContract.ringKindName(ringing.kind))),
            )
        }
        return steps
    }
}

/** What a ring that has gone ended as, from its history row. */
object RingOutcome {
    sealed interface Resolution {
        data class Send(val event: AutomationEvent) : Resolution
        /** The history still says ringing with no snooze: it has not caught up. Look again a little later. */
        data object Undecided : Resolution
        /** Nothing can be said for sure, so nothing is sent: a wrong event is worse than none. */
        data object Nothing : Resolution
    }

    /**
     * [event] is the ring's history row ([readable] false when reading it failed). A test alarm has no history and no snooze:
     * gone means dismissed (its time-out cannot be told apart).
     */
    fun resolve(ring: RingSnapshot, event: AlarmEvent?, readable: Boolean): Resolution {
        if (ring.test) return dismissed(ring, emergency = false)
        if (!readable || event == null || event.alarmId != ring.alarmId) return Resolution.Nothing
        return when (event.outcome) {
            AlarmOutcome.DISMISSED -> dismissed(ring, emergency = false)
            AlarmOutcome.EMERGENCY_STOPPED -> dismissed(ring, emergency = true)
            AlarmOutcome.MISSED -> Resolution.Send(AutomationEvent(AutomationContract.ACTION_MISSED, ring.base()))
            AlarmOutcome.RINGING ->
                if (event.snoozeUntil > 0) {
                    Resolution.Send(AutomationEvent(AutomationContract.ACTION_SNOOZED, ring.base() + (AutomationContract.EXTRA_SNOOZE_UNTIL to event.snoozeUntil)))
                } else {
                    Resolution.Undecided
                }
        }
    }

    private fun dismissed(ring: RingSnapshot, emergency: Boolean) =
        Resolution.Send(AutomationEvent(AutomationContract.ACTION_DISMISSED, ring.base() + (AutomationContract.EXTRA_EMERGENCY_STOP to emergency)))
}

/**
 * The still-awake check's result, from the history: a row whose check was pending and is now passed or failed is sent once.
 * The first list seen only sets the starting point, so switching the feature on does not replay old checks.
 */
class WakeCheckWatch {
    private var pending: Set<Long>? = null

    fun onHistory(events: List<AlarmEvent>): List<AutomationEvent> {
        val before = pending
        pending = events.filter { it.wakeCheck == WakeCheckStatus.PENDING }.map { it.id }.toSet()
        if (before == null) return emptyList()
        return events.filter { it.id in before }.mapNotNull { e ->
            val action = when (e.wakeCheck) {
                WakeCheckStatus.PASSED -> AutomationContract.ACTION_WAKE_CHECK_PASSED
                WakeCheckStatus.FAILED -> AutomationContract.ACTION_WAKE_CHECK_FAILED
                else -> return@mapNotNull null
            }
            AutomationEvent(action, RingSnapshot(e.alarmId, e.id, e.label, e.scheduledAt, test = false).base())
        }
    }
}

/**
 * A snoozed alarm that is dismissed with no ring on screen: Dismiss on the snoozed notification, or the alarm being
 * switched off or deleted while its snooze waits. No ring session exists then, so [RingTransitions] never hears of it; only
 * the history row changes, from ringing with a snooze to dismissed. Feed every history list, in order.
 *
 * A dismissal can be seen twice, here and by the ring that went away (snooze, then Dismiss on the notification before the
 * ring's outcome is read). [claim] lets whichever sees it first send it, once. Called from two coroutines, hence the locks.
 *
 * The first list only sets the starting point, so switching the feature on replays nothing. With [watchingSince] (when
 * this process started, if the feature was already on) the first list also tells of a snoozed alarm dismissed since then:
 * the tap on Dismiss may be what started the process, and the row can say dismissed before it is first read.
 */
class SnoozeDismissalWatch(private val watchingSince: Long? = null) {
    /** Enough to know the row is still the same ring: a restore can put another one under the same id. */
    private data class Snoozed(val alarmId: Long, val scheduledAt: Long)

    private var snoozed: Map<Long, Snoozed>? = null
    private val told = hashSetOf<Long>()

    /** A ring of this history row was announced: its next dismissal is a new one (a still-awake re-ring, a backup). */
    @Synchronized fun onRingAnnounced(eventId: Long) {
        told -= eventId
    }

    /** Whether this row's dismissal is still to be sent. A ring without a history row (a test alarm) is never held back. */
    @Synchronized fun claim(eventId: Long): Boolean = eventId <= 0 || told.add(eventId)

    @Synchronized fun onHistory(events: List<AlarmEvent>): List<AutomationEvent> {
        val before = snoozed
        snoozed = events.filter { it.outcome == AlarmOutcome.RINGING && it.snoozeUntil > 0 }.associate { it.id to Snoozed(it.alarmId, it.scheduledAt) }
        val ended = events.filter { it.outcome == AlarmOutcome.DISMISSED || it.outcome == AlarmOutcome.EMERGENCY_STOPPED }
        val withoutRing = if (before == null) {
            val since = watchingSince ?: return emptyList()
            ended.filter { it.snoozeCount > 0 && (it.endedAt ?: return@filter false) >= since }
        } else {
            ended.filter { before[it.id] == Snoozed(it.alarmId, it.scheduledAt) }
        }
        return withoutRing.filter { claim(it.id) }.map { e ->
            AutomationEvent(
                AutomationContract.ACTION_DISMISSED,
                RingSnapshot(e.alarmId, e.id, e.label, e.scheduledAt, test = false).base() +
                    (AutomationContract.EXTRA_EMERGENCY_STOP to (e.outcome == AlarmOutcome.EMERGENCY_STOPPED)),
            )
        }
    }
}
