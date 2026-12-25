package com.riyadm.wakenudge.domain

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatRuleTest {
    // 2026-12-07 is a Monday.
    private val monday: LocalDate = LocalDate.of(2026, 12, 7)
    private val monWed = Alarm.maskOf(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY))

    private fun everyWeeks(n: Int, anchor: LocalDate? = monday, mask: Int = monWed) =
        Alarm(repeatDaysMask = mask, repeatEveryWeeks = n, repeatAnchorEpochDay = anchor?.toEpochDay())

    private fun cycle(on: Int, off: Int, anchor: LocalDate? = monday) =
        Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK, cycleOnDays = on, cycleOffDays = off, repeatAnchorEpochDay = anchor?.toEpochDay())

    private fun days(from: LocalDate, count: Int) = (0L until count).map { from.plusDays(it) }

    @Test fun `a new alarm repeats every week and the rule allows every day`() {
        val alarm = Alarm(repeatDaysMask = monWed)
        assertEquals(RepeatRule.Pattern.Weekly, RepeatRule.of(alarm))
        assertTrue(days(monday.minusDays(400), 800).all { RepeatRule.allows(alarm, it) })
        assertTrue(RepeatRule.isWeekly(alarm))
    }

    @Test fun `every 2 weeks rings in the anchor's 7-day block and skips the next`() {
        val alarm = everyWeeks(2)
        val allowed = days(monday, 28).filter { RepeatRule.allows(alarm, it) }.map { it.dayOfMonth }
        // Blocks: Dec 7-13 on, 14-20 off, 21-27 on, 28-Jan 3 off. The rule only says which blocks; weekdays are the mask's job.
        assertEquals((7..13).toList() + (21..27).toList(), allowed)
    }

    @Test fun `weeks are counted from the start date, not from the start of a calendar week`() {
        val thursday = LocalDate.of(2026, 12, 10)
        val alarm = everyWeeks(3, anchor = thursday)
        assertTrue(RepeatRule.allows(alarm, thursday))
        assertTrue("the block runs Thursday to Wednesday", RepeatRule.allows(alarm, thursday.plusDays(6)))
        assertFalse(RepeatRule.allows(alarm, thursday.plusDays(7)))
        assertFalse(RepeatRule.allows(alarm, thursday.plusDays(20)))
        assertTrue(RepeatRule.allows(alarm, thursday.plusDays(21)))
    }

    @Test fun `days on, days off repeats the cycle from the first day on`() {
        val alarm = cycle(on = 4, off = 4)
        val pattern = days(monday, 24).map { if (RepeatRule.allows(alarm, it)) 1 else 0 }
        assertEquals(listOf(1, 1, 1, 1, 0, 0, 0, 0).let { it + it + it }, pattern)
        val twoOnOneOff = cycle(on = 2, off = 1)
        assertEquals(listOf(1, 1, 0, 1, 1, 0), days(monday, 6).map { if (RepeatRule.allows(twoOnOneOff, it)) 1 else 0 })
    }

    @Test fun `nothing rings before the start date`() {
        assertFalse(RepeatRule.allows(everyWeeks(2), monday.minusDays(1)))
        assertFalse(RepeatRule.allows(everyWeeks(2), monday.minusDays(14)))
        assertFalse(RepeatRule.allows(cycle(3, 3), monday.minusDays(1)))
        assertFalse(RepeatRule.allows(cycle(3, 3), monday.minusDays(6)))
        assertTrue(RepeatRule.allows(cycle(3, 3), monday))
    }

    @Test fun `corrupt or missing pattern data falls back to every week, never to no ring`() {
        val corrupt = listOf(
            everyWeeks(2, anchor = null),
            everyWeeks(0),
            everyWeeks(-3),
            everyWeeks(5),
            everyWeeks(Int.MAX_VALUE),
            cycle(4, 4, anchor = null),
            cycle(0, 4),
            cycle(4, 0),
            cycle(15, 4),
            cycle(4, 15),
            cycle(-1, -1),
            cycle(Int.MIN_VALUE, 3),
            Alarm(repeatDaysMask = monWed, repeatEveryWeeks = 2, repeatAnchorEpochDay = Long.MAX_VALUE),
            Alarm(repeatDaysMask = monWed, repeatEveryWeeks = 2, repeatAnchorEpochDay = -1),
            Alarm(repeatDaysMask = monWed, repeatEveryWeeks = 2, repeatAnchorEpochDay = Long.MIN_VALUE),
        )
        for (alarm in corrupt) {
            assertEquals("$alarm", RepeatRule.Pattern.Weekly, RepeatRule.of(alarm))
            assertTrue("$alarm", days(monday.minusDays(30), 120).all { RepeatRule.allows(alarm, it) })
        }
    }

    @Test fun `a cycle wins over a stray week count, and a half-set cycle is plain weekly`() {
        val both = cycle(2, 2).copy(repeatEveryWeeks = 3)
        assertEquals(RepeatRule.Pattern.Cycle(2, 2, monday), RepeatRule.of(both))
        val half = everyWeeks(2).copy(cycleOnDays = 3)
        assertEquals(RepeatRule.Pattern.Weekly, RepeatRule.of(half))
    }

    @Test fun `the limits are 4 weeks and 14 days on or off`() {
        assertEquals(RepeatRule.Pattern.EveryWeeks(4, monday), RepeatRule.of(everyWeeks(4)))
        assertEquals(RepeatRule.Pattern.Cycle(14, 14, monday), RepeatRule.of(cycle(14, 14)))
        assertEquals(RepeatRule.Pattern.Cycle(1, 1, monday), RepeatRule.of(cycle(1, 1)))
    }

    @Test fun `normalized clears what does not count, so a stored pattern is always a valid one or the defaults`() {
        assertEquals(Alarm(repeatDaysMask = monWed), RepeatRule.normalized(everyWeeks(7)))
        assertEquals(Alarm(repeatDaysMask = monWed), RepeatRule.normalized(everyWeeks(2, anchor = null)))
        assertEquals(everyWeeks(2), RepeatRule.normalized(everyWeeks(2)))
        // A cycle needs every day: the weekday mask must never narrow it.
        assertEquals(cycle(4, 4), RepeatRule.normalized(cycle(4, 4).copy(repeatDaysMask = monWed, repeatEveryWeeks = 2)))
        assertEquals(Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK), RepeatRule.normalized(cycle(0, 3)))
        // A one-time alarm has no pattern.
        assertEquals(Alarm(), RepeatRule.normalized(everyWeeks(2, mask = 0)))
        assertEquals(Alarm(), RepeatRule.normalized(cycle(4, 4).copy(repeatDaysMask = 0)))
    }

    @Test fun `ring index counts the pattern's own rings from the start date`() {
        assertNull(RepeatRule.ringIndex(Alarm(repeatDaysMask = monWed), monday))
        val alarm = everyWeeks(2)
        val rings = days(monday, 56).filter { alarm.repeatsOn(it.dayOfWeek) && RepeatRule.allows(alarm, it) }
        assertEquals(8, rings.size)
        assertEquals((0L until 8).toList(), rings.map { RepeatRule.ringIndex(alarm, it) })

        val shifts = cycle(3, 2)
        val on = days(monday, 50).filter { RepeatRule.allows(shifts, it) }
        assertEquals((0L until on.size).toList(), on.map { RepeatRule.ringIndex(shifts, it) })
    }

    @Test fun `ring index with an anchor in the middle of the mask's week`() {
        val friday = LocalDate.of(2026, 12, 11)
        val alarm = everyWeeks(2, anchor = friday, mask = Alarm.maskOf(listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY)))
        val rings = days(friday, 70).filter { alarm.repeatsOn(it.dayOfWeek) && RepeatRule.allows(alarm, it) }
        assertEquals((0L until rings.size).toList(), rings.map { RepeatRule.ringIndex(alarm, it) })
        assertEquals(listOf(friday, friday.plusDays(1), friday.plusDays(3)), rings.take(3))
    }

    @Test fun `same pattern compares only what the schedule uses`() {
        val a = everyWeeks(2)
        assertTrue(RepeatRule.samePattern(a, a.copy(label = "x")))
        assertFalse(RepeatRule.samePattern(a, a.copy(repeatEveryWeeks = 3)))
        assertFalse(RepeatRule.samePattern(a, a.copy(repeatAnchorEpochDay = monday.plusDays(1).toEpochDay())))
        assertFalse(RepeatRule.samePattern(cycle(2, 2), cycle(2, 3)))
        assertFalse(RepeatRule.samePattern(cycle(2, 2), cycle(3, 2)))
        assertTrue(RepeatRule.samePattern(Alarm(), Alarm()))
    }

    @Test fun `the editor's choices keep a start date already set and otherwise take the given one`() {
        val tuesday = monday.plusDays(1)
        val weekly = Alarm(repeatDaysMask = monWed)
        val two = RepeatRule.everyWeeks(weekly, 2, defaultAnchor = tuesday)
        assertEquals(RepeatRule.Pattern.EveryWeeks(2, tuesday), RepeatRule.of(two))
        assertEquals(monWed, two.repeatDaysMask)
        assertEquals("switching 2 to 3 weeks keeps the start", RepeatRule.Pattern.EveryWeeks(3, tuesday), RepeatRule.of(RepeatRule.everyWeeks(two, 3, monday)))
        assertEquals("every week clears the pattern", weekly, RepeatRule.everyWeeks(two, 1, monday))

        val shifts = RepeatRule.cycle(two, on = 4, off = 3, defaultAnchor = monday)
        assertEquals(RepeatRule.Pattern.Cycle(4, 3, tuesday), RepeatRule.of(shifts))
        assertEquals("a cycle uses every day", Alarm.EVERY_DAY_MASK, shifts.repeatDaysMask)
        assertEquals(1, shifts.repeatEveryWeeks)
        assertEquals("steppers stay within 1 to 14", RepeatRule.Pattern.Cycle(14, 1, tuesday), RepeatRule.of(RepeatRule.cycle(shifts, 40, 0, monday)))
        assertEquals(RepeatRule.Pattern.Cycle(4, 4, monday), RepeatRule.of(RepeatRule.cycle(weekly, 4, 4, monday)))
    }

    private fun monthlyDay(day: Int) = RepeatRule.monthlyDay(Alarm(repeatDaysMask = monWed), day)
    private fun nthWeekday(nth: Int, day: DayOfWeek) = RepeatRule.nthWeekday(Alarm(repeatDaysMask = monWed), nth, day)

    @Test fun `monthly on a day rings once a month and clamps to the last day of short months`() {
        val alarm = monthlyDay(31)
        assertEquals(RepeatRule.Pattern.MonthlyDay(31), RepeatRule.of(alarm))
        assertEquals("a monthly alarm uses every day", Alarm.EVERY_DAY_MASK, alarm.repeatDaysMask)
        assertEquals(
            listOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31),
            days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(alarm, it) }.map { it.dayOfMonth },
        )
        val fifteenth = monthlyDay(15)
        assertEquals(
            (1..12).map { LocalDate.of(2027, it, 15) },
            days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(fifteenth, it) },
        )
    }

    @Test fun `monthly on the Nth weekday, with 5 meaning the last one`() {
        val lastSunday = nthWeekday(RepeatRule.LAST_NTH, DayOfWeek.SUNDAY)
        assertEquals(RepeatRule.Pattern.NthWeekday(5, DayOfWeek.SUNDAY), RepeatRule.of(lastSunday))
        assertEquals(
            listOf("2027-01-31", "2027-02-28", "2027-03-28", "2027-04-25", "2027-05-30", "2027-06-27", "2027-07-25", "2027-08-29", "2027-09-26", "2027-10-31", "2027-11-28", "2027-12-26"),
            days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(lastSunday, it) }.map { it.toString() },
        )
        val secondSaturday = nthWeekday(2, DayOfWeek.SATURDAY)
        assertEquals(
            listOf("2027-01-09", "2027-02-13", "2027-03-13", "2027-04-10", "2027-05-08", "2027-06-12", "2027-07-10", "2027-08-14", "2027-09-11", "2027-10-09", "2027-11-13", "2027-12-11"),
            days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(secondSaturday, it) }.map { it.toString() },
        )
        val lastMonday = nthWeekday(RepeatRule.LAST_NTH, DayOfWeek.MONDAY)
        assertEquals(
            listOf("2027-01-25", "2027-02-22", "2027-03-29", "2027-04-26", "2027-05-31", "2027-06-28", "2027-07-26", "2027-08-30", "2027-09-27", "2027-10-25", "2027-11-29", "2027-12-27"),
            days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(lastMonday, it) }.map { it.toString() },
        )
    }

    @Test fun `corrupt or conflicting monthly patterns fall back to every week`() {
        val corrupt = listOf(
            Alarm(repeatDaysMask = monWed, repeatMonthDay = 32),
            Alarm(repeatDaysMask = monWed, repeatMonthDay = -1),
            Alarm(repeatDaysMask = monWed, repeatNthWeekday = 6, repeatNthDay = 1),
            Alarm(repeatDaysMask = monWed, repeatNthWeekday = 0, repeatNthDay = 2),
            Alarm(repeatDaysMask = monWed, repeatNthWeekday = 2, repeatNthDay = 8),
            monthlyDay(15).copy(repeatNthWeekday = 2, repeatNthDay = 2),
            monthlyDay(15).copy(cycleOnDays = 2, cycleOffDays = 2),
            nthWeekday(2, DayOfWeek.SATURDAY).copy(cycleOnDays = 2, cycleOffDays = 2),
        )
        for (alarm in corrupt) {
            assertEquals("$alarm", RepeatRule.Pattern.Weekly, RepeatRule.of(alarm))
            assertTrue("$alarm", days(monday.minusDays(30), 120).all { RepeatRule.allows(alarm, it) })
        }
        // A complete monthly or Nth-weekday pattern wins over stray fields of other patterns.
        assertEquals(RepeatRule.Pattern.MonthlyDay(15), RepeatRule.of(monthlyDay(15).copy(repeatEveryWeeks = 3, repeatAnchorEpochDay = monday.toEpochDay())))
        assertEquals(RepeatRule.Pattern.NthWeekday(2, DayOfWeek.SATURDAY), RepeatRule.of(nthWeekday(2, DayOfWeek.SATURDAY).copy(repeatEveryWeeks = 3, repeatAnchorEpochDay = monday.toEpochDay())))
    }

    @Test fun `normalized keeps monthly patterns and clears stray fields`() {
        val day15 = monthlyDay(15).copy(repeatDaysMask = monWed, repeatEveryWeeks = 3, repeatAnchorEpochDay = monday.toEpochDay())
        assertEquals(Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatMonthDay = 15), RepeatRule.normalized(day15))
        val sunday = nthWeekday(RepeatRule.LAST_NTH, DayOfWeek.SUNDAY).copy(
            repeatDaysMask = monWed, repeatEveryWeeks = 3, repeatAnchorEpochDay = monday.toEpochDay(),
        )
        assertEquals(Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatNthWeekday = 5, repeatNthDay = 7), RepeatRule.normalized(sunday))
        // A cycle and an Nth-weekday pattern together are corrupt: plain weekly.
        assertEquals(Alarm(repeatDaysMask = monWed), RepeatRule.normalized(sunday.copy(cycleOnDays = 2, cycleOffDays = 2)))
        assertEquals(Alarm(repeatDaysMask = monWed), RepeatRule.normalized(Alarm(repeatDaysMask = monWed, repeatMonthDay = 32)))
        // A one-time alarm has no monthly pattern.
        assertEquals(Alarm(), RepeatRule.normalized(monthlyDay(15).copy(repeatDaysMask = 0)))
    }

    @Test fun `ring index for monthly patterns moves on once a month`() {
        val alarm = monthlyDay(15)
        val rings = days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(alarm, it) }
        assertEquals(12, rings.size)
        assertEquals((1 until rings.size).map { 1L }, rings.map { RepeatRule.ringIndex(alarm, it)!! }.zipWithNext { a, b -> b - a })
        val nth = nthWeekday(RepeatRule.LAST_NTH, DayOfWeek.SUNDAY)
        val nthRings = days(LocalDate.of(2027, 1, 1), 365).filter { RepeatRule.allows(nth, it) }
        assertEquals(12, nthRings.size)
        assertEquals((1 until nthRings.size).map { 1L }, nthRings.map { RepeatRule.ringIndex(nth, it)!! }.zipWithNext { a, b -> b - a })
    }

    @Test fun `monthly patterns compare in same pattern`() {
        assertFalse(RepeatRule.samePattern(monthlyDay(15), monthlyDay(16)))
        assertFalse(RepeatRule.samePattern(nthWeekday(1, DayOfWeek.SUNDAY), nthWeekday(RepeatRule.LAST_NTH, DayOfWeek.SUNDAY)))
        assertFalse(RepeatRule.samePattern(nthWeekday(1, DayOfWeek.SUNDAY), nthWeekday(1, DayOfWeek.MONDAY)))
        assertTrue(RepeatRule.samePattern(monthlyDay(15), monthlyDay(15).copy(label = "x")))
    }

    @Test fun `editor helpers switch between monthly and other patterns cleanly`() {
        val weekly = Alarm(repeatDaysMask = monWed)
        val day15 = RepeatRule.monthlyDay(weekly, 15)
        assertEquals(RepeatRule.Pattern.MonthlyDay(15), RepeatRule.of(day15))
        assertEquals(Alarm.EVERY_DAY_MASK, day15.repeatDaysMask)
        assertNull(day15.repeatAnchorEpochDay)
        assertEquals(RepeatRule.Pattern.MonthlyDay(1), RepeatRule.of(RepeatRule.monthlyDay(weekly, 0)))
        assertEquals(RepeatRule.Pattern.MonthlyDay(31), RepeatRule.of(RepeatRule.monthlyDay(weekly, 40)))

        val sunday = RepeatRule.nthWeekday(day15, RepeatRule.LAST_NTH, DayOfWeek.SUNDAY)
        assertEquals(RepeatRule.Pattern.NthWeekday(5, DayOfWeek.SUNDAY), RepeatRule.of(sunday))
        assertEquals(0, sunday.repeatMonthDay)
        assertEquals(RepeatRule.Pattern.NthWeekday(2, DayOfWeek.SATURDAY), RepeatRule.of(RepeatRule.nthWeekday(sunday, 2, DayOfWeek.SATURDAY)))
        assertEquals("switching back to every week clears the monthly fields", Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK), RepeatRule.everyWeeks(sunday, 1, monday))
        val shifts = RepeatRule.cycle(sunday, 2, 2, monday)
        assertEquals(RepeatRule.Pattern.Cycle(2, 2, monday), RepeatRule.of(shifts))
        assertEquals(0, shifts.repeatNthWeekday)
        // Switching from a monthly alarm to weeks starts on the default anchor.
        val two = RepeatRule.everyWeeks(sunday, 2, monday)
        assertEquals(RepeatRule.Pattern.EveryWeeks(2, monday), RepeatRule.of(two))
        assertEquals(Alarm.EVERY_DAY_MASK, two.repeatDaysMask)
    }
}
