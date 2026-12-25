package com.riyadm.wakenudge.domain.scheduling

import com.riyadm.wakenudge.domain.model.Alarm
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * Which days a repeating alarm's pattern lets ring, on top of its weekdays: every week (the default), every 2 to 4 weeks,
 * days on, days off, a day of the month (clamped to the month's last day), or the Nth weekday of the month (5 = last).
 * Pure.
 *
 * Anything that is not a complete, in-range pattern is read as every week, so a corrupt or half-written row rings more
 * often, never less. Skip-once, exception days and vacation apply on top, in [NextTriggerCalculator].
 */
object RepeatRule {
    const val MAX_EVERY_WEEKS = 4
    const val MAX_CYCLE_DAYS = 14

    /** What "monthly on the Nth weekday" offers: 1..4 and 5 for the last one. */
    val NTH_CHOICES = setOf(1, 2, 3, 4, 5)
    const val LAST_NTH = 5

    /** The dates an anchor may be (as in a backup); a value outside it is corrupt. */
    private val ANCHOR_DAYS = 0L..LocalDate.of(2200, 12, 31).toEpochDay()

    sealed interface Pattern {
        data object Weekly : Pattern

        /** The alarm's weekdays in one 7-day block out of [weeks], the first block starting on [anchor]. */
        data class EveryWeeks(val weeks: Int, val anchor: LocalDate) : Pattern

        /** [on] days ringing then [off] days not, from [anchor] on. */
        data class Cycle(val on: Int, val off: Int, val anchor: LocalDate) : Pattern {
            val length: Int get() = on + off
        }

        /** [day] of every month (1 to 31); a month too short rings on its last day. */
        data class MonthlyDay(val day: Int) : Pattern

        /** The [nth] (1 to 4, or 5 for the last) [day] of every month. */
        data class NthWeekday(val nth: Int, val day: DayOfWeek) : Pattern
    }

    fun of(alarm: Alarm): Pattern {
        val anchor = alarm.repeatAnchorEpochDay?.takeIf { it in ANCHOR_DAYS }?.let(LocalDate::ofEpochDay)
        val cycleSet = alarm.cycleOnDays != 0 || alarm.cycleOffDays != 0
        val monthlySet = alarm.repeatMonthDay != 0
        val nthSet = alarm.repeatNthWeekday != 0 || alarm.repeatNthDay != 0
        // Monthly patterns need no start date; only one pattern may be set at a time (otherwise weekly, the safe default).
        return when {
            monthlySet && nthSet -> Pattern.Weekly
            cycleSet && monthlySet -> Pattern.Weekly
            cycleSet && nthSet -> Pattern.Weekly
            monthlySet && alarm.repeatMonthDay in 1..31 -> Pattern.MonthlyDay(alarm.repeatMonthDay)
            monthlySet -> Pattern.Weekly
            nthSet && alarm.repeatNthWeekday in NTH_CHOICES && alarm.repeatNthDay in 1..7 ->
                Pattern.NthWeekday(alarm.repeatNthWeekday, DayOfWeek.of(alarm.repeatNthDay))
            nthSet -> Pattern.Weekly
            anchor == null -> Pattern.Weekly
            cycleSet && alarm.cycleOnDays in 1..MAX_CYCLE_DAYS && alarm.cycleOffDays in 1..MAX_CYCLE_DAYS ->
                Pattern.Cycle(alarm.cycleOnDays, alarm.cycleOffDays, anchor)
            cycleSet -> Pattern.Weekly
            alarm.repeatEveryWeeks in 2..MAX_EVERY_WEEKS -> Pattern.EveryWeeks(alarm.repeatEveryWeeks, anchor)
            else -> Pattern.Weekly
        }
    }

    fun isWeekly(alarm: Alarm): Boolean = of(alarm) == Pattern.Weekly

    fun allows(alarm: Alarm, date: LocalDate): Boolean = allows(of(alarm), date)

    /** For a loop over many days: read the pattern once with [of]. */
    fun allows(pattern: Pattern, date: LocalDate): Boolean = when (pattern) {
        Pattern.Weekly -> true
        is Pattern.EveryWeeks -> {
            val days = date.toEpochDay() - pattern.anchor.toEpochDay()
            days >= 0 && Math.floorMod(Math.floorDiv(days, 7L), pattern.weeks.toLong()) == 0L
        }
        is Pattern.Cycle -> {
            val days = date.toEpochDay() - pattern.anchor.toEpochDay()
            days >= 0 && Math.floorMod(days, pattern.length.toLong()) < pattern.on
        }
        is Pattern.MonthlyDay -> date.dayOfMonth == monthlyDayOfMonth(date.year, date.monthValue, pattern.day)
        is Pattern.NthWeekday -> nthWeekdayOf(date, pattern.day, pattern.nth)
    }

    /** The day of [month] a monthly alarm rings on: [wanted], clamped to the month's last day. */
    fun monthlyDayOfMonth(year: Int, month: Int, wanted: Int): Int =
        wanted.coerceAtMost(YearMonth.of(year, month).lengthOfMonth())

    /** Where [date] sits among its weekday in that month: 1 for the first Monday (say), 2 for the second, 3, 4 or 5. */
    fun nthWeekdayNumber(date: LocalDate): Int = (date.dayOfMonth - 1) / 7 + 1

    /** Whether [date] is the [nth] [day] of its month; [nth] 5 means the last such weekday in a month of any length. */
    fun nthWeekdayOf(date: LocalDate, day: DayOfWeek, nth: Int): Boolean {
        if (date.dayOfWeek != day) return false
        return if (nth == LAST_NTH) date.plusDays(7).monthValue != date.monthValue else nthWeekdayNumber(date) == nth
    }

    /**
     * How many of the pattern's ring days come before [date], counted from its anchor, or null for a weekly alarm. Two
     * rings in a row differ by one, which is what [MissionRotation] needs to change the mission each time.
     */
    fun ringIndex(alarm: Alarm, date: LocalDate): Long? {
        val days = { anchor: LocalDate -> date.toEpochDay() - anchor.toEpochDay() }
        return when (val p = of(alarm)) {
            Pattern.Weekly -> null
            is Pattern.EveryWeeks -> {
                val mask = alarm.repeatDaysMask and Alarm.EVERY_DAY_MASK
                val d = days(p.anchor)
                val block = Math.floorDiv(d, 7L)
                val into = Math.floorMod(d, 7L).toInt()
                val activeBefore = Math.floorDiv(block + p.weeks - 1, p.weeks.toLong())
                val inActiveBlock = Math.floorMod(block, p.weeks.toLong()) == 0L
                val before = if (inActiveBlock) (0 until into).count { alarm.repeatsOn(p.anchor.plusDays(it.toLong()).dayOfWeek) } else 0
                activeBefore * Integer.bitCount(mask) + before
            }
            is Pattern.Cycle -> {
                val d = days(p.anchor)
                Math.floorDiv(d, p.length.toLong()) * p.on + minOf(Math.floorMod(d, p.length.toLong()), p.on.toLong())
            }
            // Monthly patterns ring once a month: months since 2000-01, enough to keep rotation moving every ring.
            is Pattern.MonthlyDay -> (date.year * 12L + (date.monthValue - 1)) - 24_000L
            is Pattern.NthWeekday -> (date.year * 12L + (date.monthValue - 1)) - 24_000L
        }
    }

    /**
     * The alarm with its pattern fields as the pattern reads them: the defaults for every week or a one-time alarm, and
     * every weekday for a cycle. What the editor saves and a backup restores.
     */
    fun normalized(alarm: Alarm): Alarm {
        val weekly = alarm.copy(
            repeatEveryWeeks = 1, cycleOnDays = 0, cycleOffDays = 0, repeatAnchorEpochDay = null,
            repeatMonthDay = 0, repeatNthWeekday = 0, repeatNthDay = 0,
        )
        if (!alarm.isRepeating) return weekly
        return when (val p = of(alarm)) {
            Pattern.Weekly -> weekly
            is Pattern.EveryWeeks -> weekly.copy(repeatEveryWeeks = p.weeks, repeatAnchorEpochDay = p.anchor.toEpochDay())
            is Pattern.Cycle -> weekly.copy(
                repeatDaysMask = Alarm.EVERY_DAY_MASK,
                cycleOnDays = p.on, cycleOffDays = p.off, repeatAnchorEpochDay = p.anchor.toEpochDay(),
            )
            is Pattern.MonthlyDay -> weekly.copy(repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatMonthDay = p.day)
            is Pattern.NthWeekday -> weekly.copy(
                repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatNthWeekday = p.nth, repeatNthDay = p.day.value,
            )
        }
    }

    /** The editor's "Every N weeks" (1 is every week). A start date already set is kept, otherwise [defaultAnchor]. */
    fun everyWeeks(alarm: Alarm, weeks: Int, defaultAnchor: LocalDate): Alarm = normalized(
        alarm.copy(
            repeatEveryWeeks = weeks.coerceIn(1, MAX_EVERY_WEEKS), cycleOnDays = 0, cycleOffDays = 0,
            repeatMonthDay = 0, repeatNthWeekday = 0, repeatNthDay = 0,
            repeatAnchorEpochDay = alarm.repeatAnchorEpochDay ?: defaultAnchor.toEpochDay(),
        ),
    )

    /** The editor's "Days on, days off", on every weekday. A start date already set is kept, otherwise [defaultAnchor]. */
    fun cycle(alarm: Alarm, on: Int, off: Int, defaultAnchor: LocalDate): Alarm = normalized(
        alarm.copy(
            repeatDaysMask = Alarm.EVERY_DAY_MASK, oneTimeEpochDay = null, repeatEveryWeeks = 1,
            cycleOnDays = on.coerceIn(1, MAX_CYCLE_DAYS), cycleOffDays = off.coerceIn(1, MAX_CYCLE_DAYS),
            repeatMonthDay = 0, repeatNthWeekday = 0, repeatNthDay = 0,
            repeatAnchorEpochDay = alarm.repeatAnchorEpochDay ?: defaultAnchor.toEpochDay(),
        ),
    )

    /** The editor's "Every month on day N": every weekday in the mask, painted over by the monthly rule. */
    fun monthlyDay(alarm: Alarm, day: Int): Alarm = normalized(
        alarm.copy(
            repeatDaysMask = Alarm.EVERY_DAY_MASK, oneTimeEpochDay = null, repeatEveryWeeks = 1,
            cycleOnDays = 0, cycleOffDays = 0, repeatAnchorEpochDay = null,
            repeatMonthDay = day.coerceIn(1, 31), repeatNthWeekday = 0, repeatNthDay = 0,
        ),
    )

    /** The editor's "Every month on the Nth weekday" ([nth] 5 = last). */
    fun nthWeekday(alarm: Alarm, nth: Int, day: DayOfWeek): Alarm = normalized(
        alarm.copy(
            repeatDaysMask = Alarm.EVERY_DAY_MASK, oneTimeEpochDay = null, repeatEveryWeeks = 1,
            cycleOnDays = 0, cycleOffDays = 0, repeatAnchorEpochDay = null,
            repeatMonthDay = 0, repeatNthWeekday = nth.takeIf { it in NTH_CHOICES } ?: LAST_NTH, repeatNthDay = day.value,
        ),
    )

    /** Whether two versions of an alarm repeat in the same pattern; changing it is a schedule change. */
    fun samePattern(a: Alarm, b: Alarm): Boolean =
        a.repeatEveryWeeks == b.repeatEveryWeeks && a.cycleOnDays == b.cycleOnDays && a.cycleOffDays == b.cycleOffDays &&
            a.repeatAnchorEpochDay == b.repeatAnchorEpochDay && a.repeatMonthDay == b.repeatMonthDay &&
            a.repeatNthWeekday == b.repeatNthWeekday && a.repeatNthDay == b.repeatNthDay
}
