package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.core.WakeJson
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.BedtimeSettings
import com.riyadm.wakenudge.domain.model.TimerState
import com.riyadm.wakenudge.domain.model.WakeCheck
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.DiagnosticsLog
import com.riyadm.wakenudge.domain.repository.HistoryRepository
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.repository.TimerRepository
import com.riyadm.wakenudge.domain.repository.WakeCheckRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.scheduling.NextAlarm
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.domain.scheduling.SurfaceRefresher
import com.riyadm.wakenudge.engine.notify.Notifier
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.VacationMode
import com.riyadm.wakenudge.domain.model.WakeCheckStatus
import java.time.Duration
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Turns stored alarms into OS triggers. All registration funnels through one mutex so concurrent callers (UI edits,
 * boot, time-zone changes, the watchdog) can never interleave half-written schedules.
 */
@Singleton
class AlarmSchedulerImpl @Inject constructor(
    private val alarms: AlarmRepository,
    private val timers: TimerRepository,
    private val wakeChecks: WakeCheckRepository,
    private val history: HistoryRepository,
    private val settings: SettingsRepository,
    private val calculator: NextTriggerCalculator,
    private val contextProvider: SchedulingContextProvider,
    private val pending: PendingAlarms,
    private val time: TimeSource,
    private val runtime: RuntimeState,
    private val surfaces: SurfaceRefresher,
    private val diagnostics: DiagnosticsLog,
    private val wakeCheckController: WakeCheckController,
    private val sessions: RingSessionStore,
    private val notifier: Notifier,
) : AlarmScheduler {

    private val lock = Mutex()
    private val armedCopies = AlarmSnapshots(runtime, diagnostics)

    /** The global heads-up lead time, read once per scheduling pass so the hot loop never suspends on settings. */
    private var noticeDefault = 0

    /** Set by [scheduleOne] when the OS would not take an alarm; read and cleared under [lock] by [schedule]. */
    private var refusedByOs = false

    override suspend fun rescheduleAll(reason: String) = lock.withLock {
        val now = time.now()
        val nowMs = now.toInstant().toEpochMilli()
        val today = now.toLocalDate().toEpochDay()
        val fallbacksBefore = pending.fallbackCount
        val inexactBefore = pending.inexactFallbackCount
        // The watchdog first: it is what repairs everything else, so a pass that fails half-way (an unreadable
        // database, say) must still leave it armed for the next attempt.
        step("arming the watchdog") { scheduleWatchdog(nowMs) }
        // Arming the alarms comes first and depends on as little as possible. Settings, vacation and the like are
        // read with safe defaults: if the store is unreadable, alarms are armed as if nothing were paused.
        step("ending an expired vacation") { expireVacation(today) }
        noticeDefault = guarded("reading settings", 0) { settings.current().upcomingNoticeMinutes }

        val ctx = guarded("loading the scheduling context", null) { contextProvider.load() }
            ?: LoadedSchedulingContext(VacationMode(), emptySet(), emptyMap())
        val all = alarms.getAlarms()

        // Anything we registered for an alarm that no longer exists must go, follow-ups included.
        val known = all.map { it.id }.toSet()
        for (gone in runtime.registeredTriggers().keys.filter { it !in known }) {
            step("cancelling the triggers of removed alarm $gone") {
                cancelAlarmTriggers(gone)
                cancelFollowUpsLocked(gone)
            }
        }

        // Plan first, register second: one broken alarm must not stop the others, and when the OS's 500-alarm cap
        // is near, the soonest alarms are the ones that must win.
        val plans = ArrayList<Pair<Alarm, ZonedDateTime>>()
        var failures = 0
        for (alarm in all) {
            try {
                // The alarm trigger itself is left in place until it is replaced below: cancelling every alarm first
                // and registering them afterwards left the phone with none armed if the process died in between.
                cancelAuxiliaryTriggers(alarm.id)
                val live = alarm.copy(skipEpochDay = alarm.skipEpochDay?.takeIf { it >= today })
                // Tidying a stale "skip" is bookkeeping; if it cannot be written the alarm is still planned.
                if (alarm.skipEpochDay != null && live.skipEpochDay == null) step("clearing the stale skip of alarm ${alarm.id}") { alarms.setSkipDay(alarm.id, null) }
                nextRing(live, now, ctx)?.let { plans += alarm to it }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                failures++
                diagnostics.error("Scheduler", "alarm ${alarm.id} could not be planned and was skipped", t)
            }
        }
        plans.sortBy { it.second.toInstant() }

        val registered = HashMap<Long, Long>()
        var used = 0
        var overflow = 0
        var refused = 0
        for ((alarm, next) in plans) {
            if (used >= MAX_ARMED_ALARMS) { overflow++; continue }
            val at = next.toInstant().toEpochMilli()
            if (pending.setAlarmClock(TriggerKind.ALARM, alarm.id, at)) {
                registered[alarm.id] = at
                used++
            } else {
                refused++
                diagnostics.error("Scheduler", "OS refused alarm ${alarm.id}: ${pending.lastFailure}")
            }
        }
        failures += refused
        // Alarms that will not ring (switched off, paused, past) or that the OS refused lose their old trigger now.
        for (alarm in all) if (alarm.id !in registered) step("cancelling the trigger of alarm ${alarm.id}") { pending.cancel(TriggerKind.ALARM, alarm.id) }
        // Lead-in and heads-up triggers are a bonus: only for alarms in the next day and a half, budget permitting.
        for ((alarm, _) in plans) {
            val at = registered[alarm.id] ?: continue
            if (at - nowMs > AUX_WINDOW_MS || used >= AUX_BUDGET) break
            used += registerAuxiliary(alarm, at, nowMs)
        }
        if (overflow > 0) diagnostics.warn("Scheduler", "$overflow alarms are beyond the OS limit of concurrent alarms and not armed")
        runtime.setRegisteredTriggers(registered)
        armedCopies.sync(all)
        reportArming(nowMs, unarmed = refused + overflow, usedFallback = pending.fallbackCount > fallbacksBefore, inexact = pending.inexactFallbackCount > inexactBefore)

        // Everything below is a safety net or a convenience: each runs on its own so a failing one cannot skip the rest,
        // above all the watchdog that re-validates the whole schedule every few hours.
        step("restoring snoozes and backup alarms") { restoreFollowUps(nowMs) }
        step("restoring still-awake checks") { restoreWakeChecks(nowMs) }
        step("restoring timers") { restoreTimers(nowMs) }
        step("scheduling the bedtime reminder") { scheduleBedtime(guarded("reading settings", BedtimeSettings()) { settings.current().bedtime }, now) }
        step("arming the watchdog") { scheduleWatchdog(nowMs) }
        step("arming the low-battery check") { scheduleBatteryCheck(registered.values, nowMs) }

        runtime.lastRescheduleAt = nowMs
        runtime.lastRescheduleReason = reason
        diagnostics.info("Scheduler", "rescheduleAll($reason): ${all.size} alarms, ${registered.size} armed" + if (failures > 0) ", $failures problems" else "")
        surfaces.refreshAll()
    }

    /**
     * Tells the user when alarms could not be armed (the OS refused or ran out of room) or only got a second-best
     * registration, and clears the notice once everything is armed properly. Alarm Health shows the details.
     */
    private fun reportArming(nowMs: Long, unarmed: Int, usedFallback: Boolean, inexact: Boolean) {
        runtime.lastSchedulingProblem = when {
            unarmed > 0 -> "$nowMs|$unarmed alarm(s) could not be armed: ${pending.lastFailure ?: "limit reached"}"
            usedFallback -> "$nowMs|${pending.lastFallback?.substringAfter('|').orEmpty()}"
            else -> ""
        }
        when {
            unarmed > 0 -> notifier.showSchedulingProblem(unarmed)
            // Armed, but only inexactly (Android 12 with "Alarms & reminders" switched off): it may ring an hour late,
            // which for an alarm clock is a failure the user must hear about, not only see in Alarm Health.
            inexact -> notifier.showAlarmsMayBeLate()
            else -> notifier.cancelSchedulingProblem()
        }
    }

    private inline fun step(what: String, block: () -> Unit) {
        try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            diagnostics.error("Scheduler", "$what failed; continuing", t)
        }
    }

    private inline fun <T> guarded(what: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        diagnostics.error("Scheduler", "$what failed; using a safe default", t)
        fallback
    }

    override suspend fun schedule(alarmId: Long, afterMillis: Long) = lock.withLock {
        val alarm = alarms.getAlarm(alarmId)
        if (alarm == null) {
            cancelAlarmTriggers(alarmId)
            armedCopies.forget(alarmId)
        } else {
            armedCopies.update(alarm)
            // Something about this alarm may have changed, so whatever was found about it earlier no longer counts.
            runtime.tonightCheckedFor = 0
            val now = time.now()
            val from = if (afterMillis > now.toInstant().toEpochMilli()) {
                java.time.Instant.ofEpochMilli(afterMillis).atZone(now.zone)
            } else {
                now
            }
            val at = try {
                scheduleOne(alarm, contextProvider.load(), from)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                diagnostics.error("Scheduler", "alarm ${alarm.id} could not be scheduled", t)
                null
            }
            if (refusedByOs) {
                refusedByOs = false
                runtime.lastSchedulingProblem = "${time.nowMillis()}|1 alarm(s) could not be armed: ${pending.lastFailure ?: "refused by the OS"}"
                notifier.showSchedulingProblem(1)
            }
            val map = runtime.registeredTriggers().toMutableMap()
            if (at == null) map.remove(alarmId) else map[alarmId] = at
            runtime.setRegisteredTriggers(map)
            scheduleBatteryCheck(map.values, time.nowMillis())
            // A fresh install has no watchdog until something calls rescheduleAll; the first saved alarm must not wait for a reboot.
            if (!pending.isScheduled(TriggerKind.WATCHDOG, 0)) scheduleWatchdog(time.nowMillis())
        }
        surfaces.refreshAll()
    }

    override suspend fun rearm(alarmId: Long, atMillis: Long): Boolean = lock.withLock {
        val armed = pending.setAlarmClock(TriggerKind.ALARM, alarmId, atMillis)
        if (armed) {
            val map = runtime.registeredTriggers()
            if (map[alarmId] != atMillis) runtime.setRegisteredTriggers(map + (alarmId to atMillis))
        }
        armed
    }

    override suspend fun cancel(alarmId: Long, byUser: Boolean) = lock.withLock {
        val keep = byUser && liveStrictRing(alarmId)
        cancelAlarmTriggers(alarmId)
        if (!keep) cancelFollowUpsLocked(alarmId)
        armedCopies.forget(alarmId)
        val left = runtime.registeredTriggers() - alarmId
        runtime.setRegisteredTriggers(left)
        scheduleBatteryCheck(left.values, time.nowMillis())
        surfaces.refreshAll()
    }

    override suspend fun cancelFollowUps(alarmId: Long, byUser: Boolean) = lock.withLock {
        if (!(byUser && liveStrictRing(alarmId))) cancelFollowUpsLocked(alarmId)
        surfaces.refreshAll()
    }

    /**
     * Whether a change made by the user would end a ring or snooze of an alarm with a mission from outside the ring
     * screen. Edit protection refuses those first; this is the engine refusing too, so no future way in can close one as
     * dismissed and skip the mission. A look-up that fails counts as "no", as the cancel did before.
     */
    private suspend fun liveStrictRing(alarmId: Long): Boolean {
        val live = sessions.current?.takeIf { it.alarm.id == alarmId && !it.isTimer }
        val alarm = live?.alarm ?: guarded("reading alarm $alarmId", null) { alarms.getAlarm(alarmId) } ?: armedCopies.get(alarmId)
        if (alarm == null || alarm.missions.isEmpty()) return false
        val snoozed = live == null && (pending.isScheduled(TriggerKind.SNOOZE, alarmId) ||
            guarded("reading the snoozes of alarm $alarmId", false) { history.withFollowUps().any { it.alarmId == alarmId && it.snoozeUntil > 0 } })
        if (live == null && !snoozed) return false
        diagnostics.warn("Scheduler", "kept the ${if (live != null) "ring" else "snooze"} of alarm $alarmId: it ends with its mission")
        return true
    }

    /** Snooze, backups, still-awake check and their notifications; closes the events they belonged to. */
    private suspend fun cancelFollowUpsLocked(alarmId: Long) {
        pending.cancel(TriggerKind.SNOOZE, alarmId)
        for (i in 1..RingIds.MAX_BACKUPS) pending.cancel(TriggerKind.BACKUP, alarmId, i)
        wakeCheckController.abandon(alarmId, WakeCheckStatus.CANCELLED, checkOver = false)
        notifier.cancelSnoozed(alarmId)
        notifier.cancelUpcoming(alarmId)
        val ringingNow = sessions.current?.takeIf { it.alarm.id == alarmId }
        val nowMs = time.nowMillis()
        for (event in history.withFollowUps().filter { it.alarmId == alarmId }) {
            val keepOpen = ringingNow != null && ringingNow.eventId == event.id
            history.update(
                event.copy(
                    snoozeUntil = 0,
                    pendingBackups = emptyList(),
                    outcome = if (!keepOpen && event.outcome == AlarmOutcome.RINGING) AlarmOutcome.DISMISSED else event.outcome,
                    endedAt = if (!keepOpen) event.endedAt ?: nowMs else event.endedAt,
                ),
            )
        }
    }

    /** A vacation whose resume day has arrived is over; clear the flag so nothing keeps claiming alarms are paused. */
    private suspend fun expireVacation(todayEpochDay: Long) {
        val v = settings.current().vacation
        if (v.enabled && v.resumeEpochDay != null && !v.activeOn(todayEpochDay)) {
            settings.update { it.copy(vacation = VacationMode()) }
            diagnostics.info("Scheduler", "vacation ended; alarms are back on")
        }
    }

    /** Registers the sunrise lead-in and heads-up for [alarm]; returns how many triggers that used. */
    private fun registerAuxiliary(alarm: Alarm, at: Long, nowMs: Long): Int {
        var used = 0
        if (alarm.sunrise.enabled && alarm.sunrise.leadMinutes > 0) {
            val sunriseAt = at - alarm.sunrise.leadMinutes * 60_000L
            if (sunriseAt > nowMs && pending.setExact(TriggerKind.SUNRISE, alarm.id, sunriseAt, payloadAt = at)) used++
        }
        val notice = alarm.upcomingNoticeMinutes.takeIf { it > 0 } ?: noticeDefault
        if (notice > 0) {
            val noticeAt = at - notice * 60_000L
            if (noticeAt > nowMs && pending.setExact(TriggerKind.UPCOMING, alarm.id, noticeAt, payloadAt = at)) used++
        }
        return used
    }

    override suspend fun nextAlarm(): NextAlarm? {
        val ctx = contextProvider.load()
        val now = time.now()
        return alarms.getAlarms()
            .mapNotNull { a -> nextRing(a, now, ctx)?.let { NextAlarm(a, it) } }
            .minByOrNull { it.at.toInstant() }
    }

    override suspend fun nextTriggerOf(alarmId: Long): Long? {
        val alarm = alarms.getAlarm(alarmId) ?: return null
        val now = time.now()
        return nextRing(alarm, now, contextProvider.load())?.toInstant()?.toEpochMilli()
    }

    /**
     * The alarm's next ring from [from], passing over an occurrence that has already rung. Smart wake rings an alarm up to
     * half an hour before its time, and the calculator, which only knows the clock, would name that time again until it
     * came: the widgets and the system's next-alarm icon showed it, and a reschedule in between armed it once more with
     * its sunrise glow and its heads-up, for a ring that was not going to happen.
     *
     * Only a time whose trigger the engine would turn away as a duplicate is passed over (the same test as
     * `RingController.onAlarmFired`: the occurrence is closed, on screen, or snoozed), so this never takes a ring away.
     * A one-time alarm is left alone: it switches itself off when it rings, so one that is on was switched on again and
     * is meant to ring. When the history cannot be read the time stands.
     */
    private suspend fun nextRing(alarm: Alarm, from: ZonedDateTime, ctx: LoadedSchedulingContext): ZonedDateTime? {
        val next = calculator.next(alarm, from, ctx.forAlarm(alarm)) ?: return null
        if (!alarm.isRepeating) return next
        val at = next.toInstant().toEpochMilli()
        val rang = guarded("looking up whether alarm ${alarm.id} already rang", null) { history.findOccurrence(alarm.id, at) } ?: return next
        val onScreen = sessions.current?.alarm?.id == alarm.id
        val handled = rang.outcome != AlarmOutcome.RINGING || onScreen || rang.snoozeUntil > time.nowMillis()
        return if (handled) calculator.next(alarm, next.plusSeconds(1), ctx.forAlarm(alarm)) else next
    }

    override fun dropUpcomingNotice(alarmId: Long) = notifier.cancelUpcoming(alarmId)

    override suspend fun refreshBedtime() = lock.withLock {
        scheduleBedtime(settings.current().bedtime, time.now())
    }

    override suspend fun scheduleTestAlarm(delaySeconds: Int): Long {
        val at = time.nowMillis() + delaySeconds * 1000L
        val test = Alarm(
            id = TEST_ALARM_ID,
            label = "Test alarm",
            hour = time.now().hour,
            minute = time.now().minute,
            antiOversleep = com.riyadm.wakenudge.domain.model.AntiOversleepSettings(backupEnabled = false, ringTimeoutMinutes = 2),
            snooze = com.riyadm.wakenudge.domain.model.SnoozeSettings(enabled = true, minutes = 1, maxCount = 0),
        ).let { base ->
            val d = settings.current().defaults
            base.copy(sound = d.sound, volume = d.volume, vibration = d.vibration)
        }
        runtime.testAlarmJson = WakeJson.instance.encodeToString(Alarm.serializer(), test)
        // A plain test alarm is not a rehearsal of anything, even if one was left unfinished.
        runtime.rehearsalOf = -1
        pending.setAlarmClock(TriggerKind.ALARM, TEST_ALARM_ID, at)
        diagnostics.info("Scheduler", "test alarm armed for +${delaySeconds}s")
        return at
    }

    // ---- internals -----------------------------------------------------------------------------------------

    /** Registers the alarm's triggers; returns the ring time (epoch millis) or null when it will not ring. */
    private suspend fun scheduleOne(alarm: Alarm, ctx: LoadedSchedulingContext, now: ZonedDateTime): Long? {
        cancelAlarmTriggers(alarm.id)

        val today = now.toLocalDate().toEpochDay()
        if (alarm.skipEpochDay != null && alarm.skipEpochDay < today) step("clearing the stale skip of alarm ${alarm.id}") { alarms.setSkipDay(alarm.id, null) }

        val next = nextRing(alarm.copy(skipEpochDay = alarm.skipEpochDay?.takeIf { it >= today }), now, ctx)
            ?: return null
        val at = next.toInstant().toEpochMilli()
        if (!pending.setAlarmClock(TriggerKind.ALARM, alarm.id, at)) {
            diagnostics.error("Scheduler", "OS refused alarm ${alarm.id}: ${pending.lastFailure}")
            refusedByOs = true
            return null
        }
        noticeDefault = guarded("reading settings", 0) { settings.current().upcomingNoticeMinutes }
        registerAuxiliary(alarm, at, now.toInstant().toEpochMilli())
        return at
    }

    private fun cancelAlarmTriggers(alarmId: Long) {
        pending.cancel(TriggerKind.ALARM, alarmId)
        cancelAuxiliaryTriggers(alarmId)
    }

    private fun cancelAuxiliaryTriggers(alarmId: Long) {
        pending.cancel(TriggerKind.SUNRISE, alarmId)
        pending.cancel(TriggerKind.UPCOMING, alarmId)
    }

    /**
     * Snoozes and backup alarms live only in AlarmManager, which forgets them on reboot, app update and force-stop.
     * They are also persisted on the history event; re-arm them here. One that came due while the phone was off rings
     * right away (within an hour, or the alarm's own resume window if that is longer), since the user asked to be woken.
     */
    private suspend fun restoreFollowUps(nowMs: Long) {
        val all = alarms.getAlarms().associateBy { it.id }
        val known = all.keys
        for (event in history.withFollowUps()) {
            val stale = maxOf(STALE_FOLLOW_UP_MS, (all[event.alarmId]?.antiOversleep?.resumeWindowMinutes ?: 0) * 60_000L)
            // The alarm was deleted (or replaced by a restore) after this ring: there is nothing left to wake.
            if (event.alarmId !in known && event.alarmId >= 0) {
                cancelFollowUpsLocked(event.alarmId)
                continue
            }
            if (event.snoozeUntil > 0) {
                val at = if (event.snoozeUntil <= nowMs) nowMs + FOLLOW_UP_DELAY_MS else event.snoozeUntil
                if (nowMs - event.snoozeUntil <= stale) pending.setAlarmClock(TriggerKind.SNOOZE, event.alarmId, at, eventId = event.id)
            }
            event.pendingBackups.forEachIndexed { i, backupAt ->
                val index = i + 1
                if (nowMs - backupAt > stale) return@forEachIndexed
                val at = if (backupAt <= nowMs) nowMs + FOLLOW_UP_DELAY_MS * index else backupAt
                pending.setAlarmClock(TriggerKind.BACKUP, event.alarmId, at, index = index, eventId = event.id)
            }
        }
    }

    private suspend fun restoreWakeChecks(nowMs: Long) {
        for (check in wakeChecks.getAll()) {
            when (check.phase) {
                WakeCheck.Phase.WAITING ->
                    pending.setExact(TriggerKind.WAKE_CHECK_PROMPT, check.alarmId, maxOf(check.promptAt, nowMs + 1_000))
                // No deadline means it already fired and rang the alarm again; arming it anew would ring out of nowhere.
                WakeCheck.Phase.PROMPTED -> if (check.deadlineAt > 0) {
                    pending.setAlarmClock(TriggerKind.WAKE_CHECK_DEADLINE, check.alarmId, maxOf(check.deadlineAt, nowMs + 1_000))
                }
            }
        }
    }

    private suspend fun restoreTimers(nowMs: Long) {
        for (timer in timers.getTimers()) {
            if (timer.state == TimerState.RUNNING) {
                pending.setExact(TriggerKind.TIMER, timer.id, maxOf(timer.endsAtMillis, nowMs + 500))
            }
        }
    }

    private fun scheduleBedtime(bedtime: BedtimeSettings, now: ZonedDateTime) {
        pending.cancel(TriggerKind.BEDTIME, 0)
        if (!bedtime.enabled || bedtime.daysMask == 0) return
        val reminder = nextBedtimeReminder(bedtime, now) ?: return
        pending.setExact(TriggerKind.BEDTIME, 0, reminder.toInstant().toEpochMilli())
    }

    /**
     * One look before the soonest armed alarm worth checking for, and one silent re-arm shortly before it; that is all the
     * wake-ups a night costs, because an alarm already looked at is not looked at again however often this runs. A warning,
     * so an inexact wake-up is precise enough. An alarm about to ring (or a stale entry) is skipped rather than leaving the
     * next one unchecked.
     */
    private fun scheduleBatteryCheck(armedAt: Collection<Long>, nowMs: Long) {
        pending.cancel(TriggerKind.BATTERY_CHECK, 0)
        pending.cancel(TriggerKind.BATTERY_CHECK, 0, TonightCheckPolicy.REARM_INDEX)
        val next = armedAt.filter { it - nowMs >= LowBatteryPolicy.MIN_AHEAD_MS }.minOrNull() ?: return
        if (runtime.tonightCheckedFor != next) LowBatteryPolicy.checkAt(next, nowMs)?.let { pending.setInexact(TriggerKind.BATTERY_CHECK, 0, it) }
        TonightCheckPolicy.rearmAt(next, nowMs)?.let { pending.setInexact(TriggerKind.BATTERY_CHECK, 0, it, TonightCheckPolicy.REARM_INDEX) }
    }

    private fun scheduleWatchdog(nowMs: Long) {
        pending.setInexact(TriggerKind.WATCHDOG, 0, nowMs + WATCHDOG_INTERVAL.toMillis())
    }

    companion object {
        const val TEST_ALARM_ID = -1L

        /** Android allows 500 concurrent alarms per app; keep headroom for snoozes, backups, timers and the watchdog. */
        private const val MAX_ARMED_ALARMS = 440
        private const val AUX_BUDGET = 470
        private const val AUX_WINDOW_MS = 36 * 3_600_000L
        private const val FOLLOW_UP_DELAY_MS = 2_000L
        private const val STALE_FOLLOW_UP_MS = 60 * 60_000L
        private val WATCHDOG_INTERVAL: Duration = Duration.ofHours(6)

        /** Next moment (after [now]) at which the "time to wind down" reminder is due. Exposed for tests and the UI. */
        fun nextBedtimeReminder(bedtime: BedtimeSettings, now: ZonedDateTime): ZonedDateTime? {
            for (offset in 0..7) {
                val date = now.toLocalDate().plusDays(offset.toLong())
                val bedtimeAt = ZonedDateTime.of(date, java.time.LocalTime.of(bedtime.hour, bedtime.minute), now.zone)
                // The day bit refers to the evening the user goes to bed.
                if (bedtime.daysMask and (1 shl (date.dayOfWeek.value - 1)) == 0) continue
                val reminder = bedtimeAt.minusMinutes(bedtime.reminderLeadMinutes.toLong())
                if (reminder.isAfter(now)) return reminder
            }
            return null
        }
    }
}
