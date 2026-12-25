package com.riyadm.wakenudge.domain

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.VacationMode
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator.Suppression
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import com.riyadm.wakenudge.domain.scheduling.SchedulingContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextTriggerCalculatorTest {
    private val calc = NextTriggerCalculator()
    private val utc = ZoneId.of("UTC")
    private val newYork = ZoneId.of("America/New_York")

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, zone: ZoneId = utc, sec: Int = 0) =
        ZonedDateTime.of(LocalDateTime.of(y, m, d, h, min, sec), zone)

    private fun alarm(
        hour: Int = 7,
        minute: Int = 0,
        days: Collection<DayOfWeek> = emptyList(),
        enabled: Boolean = true,
        block: Alarm.() -> Alarm = { this },
    ) = Alarm(id = 1, hour = hour, minute = minute, enabled = enabled, repeatDaysMask = Alarm.maskOf(days)).block()

    private val weekdays = listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

    // 2026-10-21 is a Wednesday.
    @Test fun `one-time alarm later today rings today`() {
        assertEquals(at(2026, 10, 21, 7, 0), calc.next(alarm(), at(2026, 10, 21, 6, 0)))
    }

    @Test fun `one-time alarm already passed rings tomorrow`() {
        assertEquals(at(2026, 10, 22, 7, 0), calc.next(alarm(), at(2026, 10, 21, 7, 30)))
    }

    @Test fun `alarm exactly at now rings next day, never twice`() {
        assertEquals(at(2026, 10, 22, 7, 0), calc.next(alarm(), at(2026, 10, 21, 7, 0)))
        assertEquals(at(2026, 10, 22, 7, 0), calc.next(alarm(), at(2026, 10, 21, 7, 0, sec = 0)))
    }

    @Test fun `disabled alarm never rings`() {
        assertNull(calc.next(alarm(enabled = false), at(2026, 10, 21, 6, 0)))
    }

    @Test fun `weekday alarm on Friday evening rings Monday`() {
        // 2026-10-23 is Friday.
        assertEquals(at(2026, 10, 26, 7, 0), calc.next(alarm(days = weekdays), at(2026, 10, 23, 8, 0)))
    }

    @Test fun `weekend alarm on a Wednesday rings Saturday`() {
        assertEquals(at(2026, 10, 24, 9, 30), calc.next(alarm(9, 30, listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)), at(2026, 10, 21, 12, 0)))
    }

    @Test fun `pinned date in the future rings then, in the past never`() {
        val future = alarm { copy(oneTimeEpochDay = LocalDate.of(2026, 12, 25).toEpochDay()) }
        assertEquals(at(2026, 12, 25, 7, 0), calc.next(future, at(2026, 10, 21, 6, 0)))
        val past = alarm { copy(oneTimeEpochDay = LocalDate.of(2026, 1, 1).toEpochDay()) }
        assertNull(calc.next(past, at(2026, 10, 21, 6, 0)))
    }

    @Test fun `skip next suppresses exactly one occurrence`() {
        val a = alarm(days = weekdays) { copy(skipEpochDay = LocalDate.of(2026, 10, 22).toEpochDay()) }
        // Wed 06:00 -> Wed 07:00 still rings; Thu is skipped.
        assertEquals(at(2026, 10, 21, 7, 0), calc.next(a, at(2026, 10, 21, 6, 0)))
        assertEquals(at(2026, 10, 23, 7, 0), calc.next(a, at(2026, 10, 21, 8, 0)))
    }

    @Test fun `exception dates are skipped for alarms that respect them`() {
        val christmas = LocalDate.of(2026, 12, 25).toEpochDay()
        val ctx = SchedulingContext(exceptionDays = setOf(christmas))
        val a = alarm(days = DayOfWeek.entries)
        assertEquals(at(2026, 12, 26, 7, 0), calc.next(a, at(2026, 12, 24, 8, 0), ctx))
        assertEquals(at(2026, 12, 25, 7, 0), calc.next(a.copy(respectExceptions = false), at(2026, 12, 24, 8, 0), ctx))
    }

    @Test fun `exceptions do not affect one-time alarms`() {
        val ctx = SchedulingContext(exceptionDays = setOf(LocalDate.of(2026, 10, 22).toEpochDay()))
        assertEquals(at(2026, 10, 22, 7, 0), calc.next(alarm(), at(2026, 10, 21, 8, 0), ctx))
    }

    @Test fun `vacation with a resume date pushes the next ring to that day`() {
        val resume = LocalDate.of(2026, 11, 2).toEpochDay()
        val ctx = SchedulingContext(vacation = VacationMode(enabled = true, resumeEpochDay = resume))
        val a = alarm(days = DayOfWeek.entries)
        assertEquals(at(2026, 11, 2, 7, 0), calc.next(a, at(2026, 10, 21, 8, 0), ctx))
    }

    @Test fun `indefinite vacation silences everything except flagged alarms`() {
        val ctx = SchedulingContext(vacation = VacationMode(enabled = true, resumeEpochDay = null))
        assertNull(calc.next(alarm(days = weekdays), at(2026, 10, 21, 6, 0), ctx))
        assertNull(calc.next(alarm(), at(2026, 10, 21, 6, 0), ctx))
        assertEquals(at(2026, 10, 21, 7, 0), calc.next(alarm { copy(ignoreVacation = true) }, at(2026, 10, 21, 6, 0), ctx))
    }

    @Test fun `disabled group silences its alarms`() {
        assertNull(calc.next(alarm(days = weekdays), at(2026, 10, 21, 6, 0), SchedulingContext(groupEnabled = false)))
    }

    @Test fun `spring-forward gap moves a nonexistent time forward instead of dropping the alarm`() {
        // New York 2026-03-08: 02:00 jumps to 03:00, so 02:30 does not exist.
        val next = calc.next(alarm(2, 30), at(2026, 3, 8, 0, 30, newYork))!!
        assertEquals(LocalDate.of(2026, 3, 8), next.toLocalDate())
        assertEquals(3, next.hour)
        assertEquals(30, next.minute)
    }

    @Test fun `fall-back overlap rings once at the first occurrence`() {
        // New York 2026-11-01: 01:30 happens twice (EDT then EST).
        val next = calc.next(alarm(1, 30), at(2026, 11, 1, 0, 0, newYork))!!
        assertEquals(java.time.ZoneOffset.ofHours(-4), next.offset)
        // After the first 01:30 has passed, the next ring is the following day, not the repeated hour.
        val after = calc.next(alarm(1, 30), next.plusMinutes(1))!!
        assertEquals(LocalDate.of(2026, 11, 2), after.toLocalDate())
    }

    @Test fun `a daily alarm keeps its wall-clock time across the DST change`() {
        val a = alarm(7, 0, DayOfWeek.entries)
        // Mar 7 07:00 EST (before the jump) and Mar 8 07:00 EDT (after it).
        val beforeChange = calc.next(a, at(2026, 3, 7, 6, 0, newYork))!!
        val afterChange = calc.next(a, at(2026, 3, 7, 8, 0, newYork))!!
        assertEquals(java.time.ZoneOffset.ofHours(-5), beforeChange.offset)
        assertEquals(java.time.ZoneOffset.ofHours(-4), afterChange.offset)
        assertEquals(7, beforeChange.hour)
        assertEquals(7, afterChange.hour)
        // 23 hours apart in absolute time because the clocks jumped, yet 07:00 both days.
        assertEquals(23, java.time.Duration.between(beforeChange, afterChange).toHours())
    }

    @Test fun `the same alarm lands on different instants in different zones`() {
        val a = alarm(7, 0)
        val tokyo = calc.next(a, at(2026, 10, 21, 0, 0, ZoneId.of("Asia/Tokyo")))!!
        val la = calc.next(a, at(2026, 10, 21, 0, 0, ZoneId.of("America/Los_Angeles")))!!
        assertNotEquals(tokyo.toInstant(), la.toInstant())
        assertEquals(7, tokyo.hour)
        assertEquals(7, la.hour)
    }

    @Test fun `upcoming lists consecutive occurrences`() {
        val list = calc.upcoming(alarm(days = weekdays), at(2026, 10, 23, 8, 0), count = 3)
        assertEquals(listOf(26, 27, 28), list.map { it.dayOfMonth })
    }

    @Test fun `leap day and far-future gaps are found within the horizon`() {
        val a = alarm(days = listOf(DayOfWeek.MONDAY))
        val ctx = SchedulingContext(exceptionDays = (0..60).map { LocalDate.of(2026, 10, 21).plusDays(it.toLong()).toEpochDay() }.toSet())
        val next = calc.next(a, at(2026, 10, 21, 8, 0), ctx)!!
        assertTrue(next.toLocalDate().isAfter(LocalDate.of(2026, 12, 20)))
        assertEquals(DayOfWeek.MONDAY, next.dayOfWeek)
    }

    @Test fun `suppression explains why the natural next ring is skipped`() {
        val christmas = LocalDate.of(2026, 12, 25)
        val ctx = SchedulingContext(exceptionDays = setOf(christmas.toEpochDay()))
        val a = alarm(days = DayOfWeek.entries)
        assertEquals(Suppression.Exception(christmas), calc.suppressionOfNaturalNext(a, at(2026, 12, 24, 8, 0), ctx))
        assertNull(calc.suppressionOfNaturalNext(a, at(2026, 12, 20, 8, 0), ctx))

        val skipped = a.copy(skipEpochDay = LocalDate.of(2026, 10, 22).toEpochDay())
        assertEquals(Suppression.SkippedOnce(LocalDate.of(2026, 10, 22)), calc.suppressionOfNaturalNext(skipped, at(2026, 10, 21, 8, 0), SchedulingContext()))
    }

    // ---- rotating repeats ----------------------------------------------------------------------------------------

    /** Today's rule, written out on its own: the alarm's weekdays, nothing else. The oracle for "defaults change nothing". */
    private fun weeklyOracle(mask: Int, hour: Int, minute: Int, now: ZonedDateTime): List<ZonedDateTime> {
        val today = now.toLocalDate()
        return (0L..400L).map { today.plusDays(it) }
            .filter { mask and (1 shl (it.dayOfWeek.value - 1)) != 0 }
            .map { ZonedDateTime.of(it, java.time.LocalTime.of(hour, minute), now.zone) }
            .filter { it.isAfter(now) }
    }

    private val monday = LocalDate.of(2026, 12, 7)
    private val monWed = listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY)
    private fun everyWeeks(n: Int, anchor: LocalDate = monday, days: Collection<DayOfWeek> = monWed, hour: Int = 7, minute: Int = 0) =
        alarm(hour, minute, days) { copy(repeatEveryWeeks = n, repeatAnchorEpochDay = anchor.toEpochDay()) }
    private fun cycle(on: Int, off: Int, anchor: LocalDate = monday, hour: Int = 7, minute: Int = 0) =
        alarm(hour, minute, DayOfWeek.entries) { copy(cycleOnDays = on, cycleOffDays = off, repeatAnchorEpochDay = anchor.toEpochDay()) }
    private fun dates(list: List<ZonedDateTime>) = list.map { it.toLocalDate() }

    @Test fun `defaults give identical output to today across 400 days for every mask`() {
        val starts = listOf(at(2026, 12, 9, 6, 0), at(2026, 12, 31, 23, 59), at(2028, 2, 28, 7, 0), at(2026, 3, 7, 12, 0, newYork))
        for (mask in 1..Alarm.EVERY_DAY_MASK) {
            for (now in starts) {
                val a = Alarm(id = 1, hour = 7, minute = 0, repeatDaysMask = mask)
                assertEquals("mask $mask from $now", weeklyOracle(mask, 7, 0, now), calc.upcoming(a, now, count = 500))
            }
        }
        // And every single day as "now" for a few masks: next() is the oracle's first.
        for (mask in listOf(Alarm.EVERY_DAY_MASK, Alarm.WEEKDAYS_MASK, Alarm.maskOf(listOf(DayOfWeek.SUNDAY)))) {
            var now = at(2026, 12, 9, 7, 30)
            repeat(400) {
                assertEquals(weeklyOracle(mask, 7, 0, now).first(), calc.next(Alarm(id = 1, repeatDaysMask = mask), now))
                now = now.plusDays(1)
            }
        }
    }

    @Test fun `corrupt or missing pattern data rings weekly`() {
        val weekly = alarm(days = monWed)
        val now = at(2026, 12, 9, 6, 0)
        val expected = calc.upcoming(weekly, now, count = 100)
        val corrupt = listOf(
            weekly.copy(repeatEveryWeeks = 2, repeatAnchorEpochDay = null),
            weekly.copy(repeatEveryWeeks = 0, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(repeatEveryWeeks = -1, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(repeatEveryWeeks = 9, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(repeatEveryWeeks = 2, repeatAnchorEpochDay = Long.MAX_VALUE),
            weekly.copy(repeatEveryWeeks = 2, repeatAnchorEpochDay = -5),
            weekly.copy(cycleOnDays = 4, cycleOffDays = 4, repeatAnchorEpochDay = null),
            weekly.copy(cycleOnDays = 4, cycleOffDays = 0, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(cycleOnDays = 0, cycleOffDays = 4, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(cycleOnDays = 99, cycleOffDays = 4, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(cycleOnDays = -4, cycleOffDays = -4, repeatAnchorEpochDay = monday.toEpochDay()),
            weekly.copy(repeatAnchorEpochDay = monday.toEpochDay()),
        )
        for (a in corrupt) assertEquals("$a", expected, calc.upcoming(a, now, count = 100))
    }

    @Test fun `every 2 weeks rings on its days in every other 7-day block, across the new year`() {
        val list = calc.upcoming(everyWeeks(2), at(2026, 12, 7, 6, 0), count = 6)
        assertEquals(
            listOf(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23), LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 6)),
            dates(list),
        )
        assertTrue(list.all { it.hour == 7 && it.minute == 0 })
    }

    @Test fun `every 3 and 4 weeks`() {
        assertEquals(
            listOf(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 18)),
            dates(calc.upcoming(everyWeeks(3, days = listOf(DayOfWeek.MONDAY)), at(2026, 12, 7, 6, 0), count = 3)),
        )
        assertEquals(
            listOf(LocalDate.of(2026, 12, 7), LocalDate.of(2027, 1, 4), LocalDate.of(2027, 2, 1)),
            dates(calc.upcoming(everyWeeks(4, days = listOf(DayOfWeek.MONDAY)), at(2026, 12, 7, 6, 0), count = 3)),
        )
    }

    @Test fun `a start date in the future means no ring before it`() {
        val start = LocalDate.of(2026, 12, 21)
        assertEquals(at(2026, 12, 21, 7, 0), calc.next(everyWeeks(2, anchor = start), at(2026, 12, 7, 6, 0)))
        assertEquals(at(2026, 12, 21, 7, 0), calc.next(cycle(4, 4, anchor = start), at(2026, 12, 7, 6, 0)))
    }

    @Test fun `a start date in the past keeps the rhythm`() {
        // Anchored a year earlier, Dec 8 2025 (a Monday): 52 weeks on, Dec 7 2026 is an even block, so it rings.
        val a = everyWeeks(2, anchor = LocalDate.of(2025, 12, 8))
        assertEquals(LocalDate.of(2026, 12, 7), calc.next(a, at(2026, 12, 7, 6, 0))!!.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 21), calc.next(a, at(2026, 12, 10, 6, 0))!!.toLocalDate())
    }

    @Test fun `days on, days off rings on its on days only`() {
        val list = calc.upcoming(cycle(4, 4), at(2026, 12, 8, 8, 0), count = 7)
        assertEquals(listOf(9, 10, 15, 16, 17, 18, 23), list.map { it.dayOfMonth })
        assertEquals(
            listOf(LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 29), LocalDate.of(2027, 1, 2), LocalDate.of(2027, 1, 3), LocalDate.of(2027, 1, 7)),
            dates(calc.upcoming(cycle(2, 3, anchor = LocalDate.of(2026, 12, 28)), at(2026, 12, 1, 0, 0), count = 5)),
        )
    }

    @Test fun `the longest patterns are found inside the horizon`() {
        val ctx = SchedulingContext(exceptionDays = (0L..20L).map { monday.plusDays(it).toEpochDay() }.toSet())
        assertEquals(LocalDate.of(2027, 1, 4), calc.next(everyWeeks(4, days = listOf(DayOfWeek.MONDAY)), at(2026, 12, 7, 8, 0), ctx)!!.toLocalDate())
        assertEquals(monday.plusDays(28), calc.next(cycle(14, 14), at(2026, 12, 7, 8, 0), ctx)!!.toLocalDate())
    }

    @Test fun `patterns keep the wall-clock time across daylight-saving changes`() {
        // New York 2026-03-08 (a Sunday) jumps from 02:00 to 03:00.
        val sundays = everyWeeks(2, anchor = LocalDate.of(2026, 3, 8), days = listOf(DayOfWeek.SUNDAY), hour = 2, minute = 30)
        val list = calc.upcoming(sundays, at(2026, 3, 7, 12, 0, newYork), count = 2)
        assertEquals(LocalDate.of(2026, 3, 8), list[0].toLocalDate())
        assertEquals(3, list[0].hour) // the gap moves it forward, it is not dropped
        assertEquals(LocalDate.of(2026, 3, 22), list[1].toLocalDate())
        assertEquals(2, list[1].hour)

        // 2026-11-01: 01:30 happens twice. A 1 on, 1 off cycle rings once that day, at the first one, then on Nov 3.
        val shifts = cycle(1, 1, anchor = LocalDate.of(2026, 11, 1), hour = 1, minute = 30)
        val first = calc.next(shifts, at(2026, 11, 1, 0, 0, newYork))!!
        assertEquals(java.time.ZoneOffset.ofHours(-4), first.offset)
        assertEquals(LocalDate.of(2026, 11, 3), calc.next(shifts, first.plusMinutes(1))!!.toLocalDate())
    }

    @Test fun `skip next on a pattern suppresses only that ring`() {
        val a = everyWeeks(2).copy(skipEpochDay = LocalDate.of(2026, 12, 9).toEpochDay())
        assertEquals(listOf(7, 21, 23), calc.upcoming(a, at(2026, 12, 7, 6, 0), count = 3).map { it.dayOfMonth })
        val c = cycle(2, 2).copy(skipEpochDay = monday.toEpochDay())
        assertEquals(listOf(8, 11, 12), calc.upcoming(c, at(2026, 12, 7, 6, 0), count = 3).map { it.dayOfMonth })
        assertEquals(Suppression.SkippedOnce(monday), calc.suppressionOfNaturalNext(c, at(2026, 12, 7, 6, 0), SchedulingContext()))
    }

    @Test fun `exception days and vacation apply on top of a pattern`() {
        val ctx = SchedulingContext(exceptionDays = setOf(LocalDate.of(2026, 12, 9).toEpochDay()))
        assertEquals(LocalDate.of(2026, 12, 21), calc.next(everyWeeks(2), at(2026, 12, 7, 8, 0), ctx)!!.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 9), calc.next(everyWeeks(2).copy(respectExceptions = false), at(2026, 12, 7, 8, 0), ctx)!!.toLocalDate())
        assertEquals(Suppression.Exception(LocalDate.of(2026, 12, 9)), calc.suppressionOfNaturalNext(everyWeeks(2), at(2026, 12, 7, 8, 0), ctx))

        // Back from vacation on an off day: the next on day rings, not the day of return.
        val vacation = SchedulingContext(vacation = VacationMode(enabled = true, resumeEpochDay = LocalDate.of(2026, 12, 12).toEpochDay()))
        assertEquals(LocalDate.of(2026, 12, 15), calc.next(cycle(4, 4), at(2026, 12, 7, 6, 0), vacation)!!.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 7), calc.next(cycle(4, 4).copy(ignoreVacation = true), at(2026, 12, 7, 6, 0), vacation)!!.toLocalDate())
    }

    @Test fun `a one-time alarm ignores stray pattern fields`() {
        val once = alarm { copy(repeatEveryWeeks = 2, cycleOnDays = 3, cycleOffDays = 3, repeatAnchorEpochDay = LocalDate.of(2027, 6, 1).toEpochDay()) }
        assertEquals(at(2026, 12, 7, 7, 0), calc.next(once, at(2026, 12, 7, 6, 0)))
    }

    private fun monthly(day: Int) = Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatMonthDay = day)
    private fun nth(nth: Int, day: DayOfWeek) = Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatNthWeekday = nth, repeatNthDay = day.value)

    @Test fun `monthly on day 31 rings on the last day of February and April`() {
        val a = monthly(31)
        assertEquals(at(2027, 2, 28, 7, 0), calc.next(a, at(2027, 2, 1, 6, 0)))
        assertEquals(at(2027, 3, 31, 7, 0), calc.next(a, at(2027, 3, 1, 6, 0)))
        assertEquals(at(2027, 4, 30, 7, 0), calc.next(a, at(2027, 4, 1, 6, 0)))
        // Ring time already passed today: next month.
        assertEquals(at(2027, 3, 31, 7, 0), calc.next(a, at(2027, 2, 28, 7, 30)))
    }

    @Test fun `monthly on the last Sunday and the second Saturday`() {
        val lastSunday = nth(RepeatRule.LAST_NTH, DayOfWeek.SUNDAY)
        assertEquals(at(2027, 1, 31, 7, 0), calc.next(lastSunday, at(2027, 1, 1, 6, 0)))
        assertEquals(at(2027, 2, 28, 7, 0), calc.next(lastSunday, at(2027, 1, 31, 8, 0)))
        val secondSaturday = nth(2, DayOfWeek.SATURDAY)
        assertEquals(at(2027, 1, 9, 7, 0), calc.next(secondSaturday, at(2027, 1, 1, 6, 0)))
        assertEquals(listOf(9, 13, 13), calc.upcoming(secondSaturday, at(2027, 1, 1, 6, 0), count = 3).map { it.dayOfMonth })
    }

    @Test fun `monthly patterns ignore the weekday mask`() {
        // 2027-05-15 is a Saturday; a stray Monday-only mask must not hide it.
        val onlyMondays = alarm { copy(repeatDaysMask = Alarm.maskOf(listOf(DayOfWeek.MONDAY)), repeatMonthDay = 15) }
        assertEquals(at(2027, 5, 15, 7, 0), calc.next(onlyMondays, at(2027, 5, 1, 6, 0)))
    }
}
