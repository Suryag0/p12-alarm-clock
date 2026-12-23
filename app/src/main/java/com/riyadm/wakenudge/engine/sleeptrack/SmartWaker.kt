package com.riyadm.wakenudge.engine.sleeptrack

import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.scheduling.NextAlarm
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.engine.PendingAlarms
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RuntimeState
import com.riyadm.wakenudge.engine.TriggerKind
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one place sleep tracking reaches the alarm, and only for smart wake. It never calls the ring controller and takes
 * none of its locks: it asks AlarmManager for an alarm-clock trigger for "now" that carries the alarm's own time
 * ([TriggerKind.SMART_WAKE]). The engine then receives the occurrence Android would have delivered at the alarm time and
 * decides as it always does (duplicates, disabled alarms, an alarm already handled), and it checks once more that the
 * alarm is still armed for that time.
 *
 * It goes through AlarmManager because that is how a ring may start: the delivery of an alarm-clock trigger carries the
 * system's leave to start a foreground service from the background (Android 12 and later), which a `PendingIntent` sent
 * by the app itself does not. Sent that way, the early ring began with the fallback notification's tone and a
 * start-failure warning, and reached the ring service only through the retry.
 *
 * The alarm's own registration is not touched, so if the early trigger is lost or refused the alarm rings at its time:
 * that time stays the latest it can ring.
 *
 * Smart wake uses this phone's own sensing only, also when the reports use sleep from Health Connect: other apps write a
 * night after it is over, too late to wake anyone, and no other app's data may move an alarm.
 */
@Singleton
class SmartWaker @Inject constructor(
    private val scheduler: AlarmScheduler,
    private val pending: PendingAlarms,
    private val runtime: RuntimeState,
    private val time: TimeSource,
) {
    /** The next alarm, or null when there is none or it cannot be read. */
    suspend fun nextAlarm(): NextAlarm? = runCatching { scheduler.nextAlarm() }.getOrNull()

    /** Rings [alarmId] now through its registered trigger. False when it has no trigger registered. */
    /**
     * Asks for the ring of [alarmId], due at [at], now. False when the alarm is not armed for that time, or the system
     * would not take the trigger; it then rings at its own time. Android delivers a trigger set for "now" a few seconds later.
     */
    fun ringNow(alarmId: Long, at: Long): Boolean {
        if (runtime.registeredTriggers()[alarmId] != at || !pending.isScheduled(TriggerKind.ALARM, alarmId)) return false
        return pending.setAlarmClock(TriggerKind.SMART_WAKE, alarmId, time.nowMillis(), payloadAt = at)
    }

    companion object {
        /**
         * Whether the ring session that is on, if any, leaves room for smart wake to ring [alarmId]. Nothing rings over a
         * ring, a timer or another alarm's lead-in. The alarm's own silent sunrise glow is not in the way: it is on for the
         * very minutes smart wake is for, and the engine turns a glow into the ring when the alarm fires.
         */
        fun unobstructed(current: RingSession?, alarmId: Long): Boolean =
            current == null || (current.phase == RingPhase.SUNRISE && current.alarm.id == alarmId)
    }
}
