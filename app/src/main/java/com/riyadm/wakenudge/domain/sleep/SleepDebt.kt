package com.riyadm.wakenudge.domain.sleep

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * How far the user's tracked sleep fell short of their sleep need over the last [WINDOW_DAYS] days. An estimate from
 * movement, for comparing the user's own weeks: not a medical measure, and it never touches an alarm.
 *
 * - A night belongs to the day it ended ([SleepWeeks.nightDate]): the morning you woke up.
 * - A day is tracked when it has a night (a session that is not short) with an estimate in which sleep was found. Naps
 *   with an estimate on a tracked day are added to it. A day with only a nap, or only a session in which no sleep was
 *   found, is left out, because its night was not tracked and counting it would read as a day of almost no sleep.
 * - Days that are not tracked are left out, never counted as no sleep.
 * - The debt is the sum over tracked days of (need minus asleep): a long night pays back some of a short one. The total is
 *   floored at zero; there is no "sleep credit".
 * - With fewer than [MIN_TRACKED_DAYS] tracked days there is no number, only a nudge to track more.
 */
object SleepDebt {
    const val WINDOW_DAYS = 14
    const val MIN_TRACKED_DAYS = 5

    /** The need stepper's range and step; [com.riyadm.wakenudge.domain.model.BedtimeSettings.sleepGoalMinutes] holds it. */
    const val MIN_NEED_MINUTES = 5 * 60
    const val MAX_NEED_MINUTES = 11 * 60
    const val NEED_STEP_MINUTES = 15

    sealed interface Result {
        val trackedDays: Int

        /** [minutes] of debt; 0 is "No sleep debt". */
        data class Debt(val minutes: Int, override val trackedDays: Int) : Result

        data class TooFewNights(override val trackedDays: Int) : Result
    }

    fun windowStart(today: LocalDate): LocalDate = today.minusDays(WINDOW_DAYS - 1L)

    fun of(nights: List<Night>, needMinutes: Int, today: LocalDate, zone: ZoneId): Result {
        val first = windowStart(today)
        val asleepByDay = nights
            .filter { it.summary.hasEstimate }
            .groupBy { SleepWeeks.nightDate(it, zone) }
            .filterKeys { it in first..today }
            // A session in which no sleep was found (no ten calm minutes) says the tracker saw none, not that there was
            // none: like the score, it does not make the day a tracked one.
            .filterValues { day -> day.any { !it.short && it.summary.latencyMs != null } }
            .mapValues { (_, day) -> day.sumOf { it.summary.asleepMs } }
        if (asleepByDay.size < MIN_TRACKED_DAYS) return Result.TooFewNights(asleepByDay.size)
        val needMs = needMinutes.coerceAtLeast(0) * MINUTE_MS
        val debtMs = asleepByDay.values.sumOf { needMs - it }.coerceAtLeast(0)
        return Result.Debt((debtMs.toDouble() / MINUTE_MS).roundToInt(), asleepByDay.size)
    }

    /**
     * The next need on the stepper's grid. A stored value off the grid or out of range (an older backup accepts 2 to 18
     * hours) comes back onto it.
     */
    fun stepNeed(current: Int, up: Boolean): Int {
        val next = if (up) {
            (Math.floorDiv(current, NEED_STEP_MINUTES) + 1) * NEED_STEP_MINUTES
        } else {
            (Math.floorDiv(current + NEED_STEP_MINUTES - 1, NEED_STEP_MINUTES) - 1) * NEED_STEP_MINUTES
        }
        return next.coerceIn(MIN_NEED_MINUTES, MAX_NEED_MINUTES)
    }

    fun canStep(current: Int, up: Boolean): Boolean = if (up) current < MAX_NEED_MINUTES else current > MIN_NEED_MINUTES

    private const val MINUTE_MS = 60_000L
}
