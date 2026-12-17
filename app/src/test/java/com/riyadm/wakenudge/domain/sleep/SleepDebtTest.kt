package com.riyadm.wakenudge.domain.sleep

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class SleepDebtTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val today: LocalDate = LocalDate.of(2026, 3, 20)
    private var nextId = 1L

    /** A session that ended on [day] at [endAt] and lasted [inBed]; [asleep] of it asleep. */
    private fun night(
        day: LocalDate,
        asleep: Long,
        inBed: Long = asleep + 30 * min,
        endAt: LocalTime = LocalTime.of(7, 0),
        verdict: NightVerdict = NightVerdict.OK,
        short: Boolean = inBed < SleepLimits.SHORT_SESSION_MS,
        zone: ZoneId = this.zone,
    ): Night {
        val end = day.atTime(endAt).atZone(zone).toInstant().toEpochMilli()
        val summary = if (verdict == NightVerdict.OK) {
            NightSummary(verdict, emptyList(), inBed, asleep, 10 * min, 0, 0, 0, 0, 0, short)
        } else {
            NightSummary.none(verdict, inBed, short)
        }
        return Night(nextId++, end - inBed, end, summary, usedMicrophone = false)
    }

    /** One night of [asleep] on each of the [count] days up to today. */
    private fun nights(count: Int, asleep: Long) = (0 until count).map { night(today.minusDays(it.toLong()), asleep) }

    @Test fun `nine nights of 7 hours against a need of 8 is 9 hours of debt`() {
        val result = SleepDebt.of(nights(9, 7 * hour), needMinutes = 8 * 60, today = today, zone = zone)
        assertEquals(SleepDebt.Result.Debt(minutes = 9 * 60, trackedDays = 9), result)
    }

    @Test fun `fewer than 5 tracked days gives no number`() {
        assertEquals(SleepDebt.Result.TooFewNights(trackedDays = 4), SleepDebt.of(nights(4, 6 * hour), 8 * 60, today, zone))
        assertEquals(SleepDebt.Result.TooFewNights(trackedDays = 0), SleepDebt.of(emptyList(), 8 * 60, today, zone))
    }

    @Test fun `5 tracked days are enough`() {
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(nights(5, 7 * hour), 8 * 60, today, zone))
    }

    @Test fun `the window is today and the 13 days before it`() {
        val inside = (0L..13L).map { night(today.minusDays(it), 7 * hour) }
        val outside = listOf(night(today.minusDays(14), 1 * hour + 30 * min, inBed = 2 * hour), night(today.plusDays(1), 2 * hour))
        val result = SleepDebt.of(inside + outside, 8 * 60, today, zone)
        assertEquals(SleepDebt.Result.Debt(14 * 60, 14), result)
        assertEquals(today.minusDays(13), SleepDebt.windowStart(today))
    }

    @Test fun `a night belongs to the day it ended`() {
        val first = today.minusDays(13)
        // Went to bed the evening before the window started, woke up on its first day: it counts.
        val counted = night(first, 6 * hour, endAt = LocalTime.of(6, 0))
        // Ended at 23:30 the day before the window: it does not, even though it is only minutes away.
        val notCounted = night(first.minusDays(1), 2 * hour, endAt = LocalTime.of(23, 30))
        val rest = (0L..3L).map { night(today.minusDays(it), 8 * hour) }
        assertEquals(SleepDebt.Result.Debt(2 * 60, 5), SleepDebt.of(rest + counted + notCounted, 8 * 60, today, zone))
    }

    @Test fun `the day of a night depends on the time zone`() {
        val newYork = ZoneId.of("America/New_York")
        // 00:30 on the 20th in Berlin is 19:30 on the 19th in New York.
        val n = night(today, 7 * hour, endAt = LocalTime.of(0, 30))
        val others = (1L..4L).map { night(today.minusDays(it), 7 * hour) }
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(others + n, 8 * 60, today, zone))
        // In New York both land on the 19th and add up to one long day.
        assertEquals(SleepDebt.Result.TooFewNights(4), SleepDebt.of(others + n, 8 * 60, today, newYork))
    }

    @Test fun `naps on a tracked day add to it`() {
        val nap = night(today, asleep = 40 * min, inBed = 50 * min, endAt = LocalTime.of(15, 0))
        val list = nights(5, 7 * hour) + nap
        // 5 days of 1 h short, minus the 40 min nap today.
        assertEquals(SleepDebt.Result.Debt(5 * 60 - 40, 5), SleepDebt.of(list, 8 * 60, today, zone))
    }

    @Test fun `a day with only a nap is left out, not counted as a short night`() {
        val napDay = today.minusDays(6)
        val nap = night(napDay, asleep = 40 * min, inBed = 50 * min, endAt = LocalTime.of(15, 0))
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(nights(5, 7 * hour) + nap, 8 * 60, today, zone))
    }

    @Test fun `untracked days and nights without an estimate are left out, never counted as no sleep`() {
        val noData = night(today.minusDays(7), 0, inBed = 8 * hour, verdict = NightVerdict.TOO_LITTLE_DATA)
        val notOnBed = night(today.minusDays(8), 0, inBed = 8 * hour, verdict = NightVerdict.NO_MOVEMENT)
        // Days 5, 6 and 9 to 13 have nothing at all.
        val result = SleepDebt.of(nights(5, 7 * hour) + noData + notOnBed, 8 * 60, today, zone)
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), result)
    }

    /** A session with an estimate in which the ten calm minutes that start sleep were never found. */
    private fun noSleepFound(day: LocalDate, inBed: Long, endAt: LocalTime = LocalTime.of(7, 0)): Night {
        val end = day.atTime(endAt).atZone(zone).toInstant().toEpochMilli()
        val summary = NightSummary(NightVerdict.OK, emptyList(), inBed, 0, null, 0, 0, 0, 0, inBed, short = inBed < SleepLimits.SHORT_SESSION_MS)
        return Night(nextId++, end - inBed, end, summary, usedMicrophone = false)
    }

    @Test fun `a tracked session in which no sleep was found is left out, not counted as a night of no sleep`() {
        // Lay awake and restless for 70 minutes, tapped I'm up, slept later without tracking.
        val awake = noSleepFound(today.minusDays(6), inBed = 70 * min)
        val allNight = noSleepFound(today.minusDays(7), inBed = 8 * hour)
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(nights(5, 7 * hour) + awake + allNight, 8 * 60, today, zone))
        // It does not make a day tracked for a nap either.
        val nap = night(today.minusDays(6), asleep = 40 * min, inBed = 50 * min, endAt = LocalTime.of(15, 0))
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(nights(5, 7 * hour) + awake + nap, 8 * 60, today, zone))
        assertEquals(SleepDebt.Result.TooFewNights(4), SleepDebt.of(nights(4, 7 * hour) + awake, 8 * 60, today, zone))
    }

    @Test fun `a false start before a real night does not change that day`() {
        val falseStart = noSleepFound(today, inBed = 70 * min, endAt = LocalTime.of(0, 30))
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(nights(5, 7 * hour) + falseStart, 8 * 60, today, zone))
    }

    @Test fun `a nap on a day whose night has no estimate is left out too`() {
        val day = today.minusDays(7)
        val noData = night(day, 0, inBed = 8 * hour, verdict = NightVerdict.TOO_LITTLE_DATA)
        val nap = night(day, 40 * min, inBed = 50 * min, endAt = LocalTime.of(15, 0))
        assertEquals(SleepDebt.Result.Debt(5 * 60, 5), SleepDebt.of(nights(5, 7 * hour) + noData + nap, 8 * 60, today, zone))
    }

    @Test fun `sleep above the need pays debt back, and the total never goes below zero`() {
        val mixed = nights(3, 6 * hour) + (3L..4L).map { night(today.minusDays(it), 10 * hour) }
        // 3 days 2 h short, 2 days 2 h over.
        assertEquals(SleepDebt.Result.Debt(2 * 60, 5), SleepDebt.of(mixed, 8 * 60, today, zone))
        assertEquals(SleepDebt.Result.Debt(0, 6), SleepDebt.of(nights(6, 9 * hour), 8 * 60, today, zone))
    }

    @Test fun `the need comes from the setting`() {
        assertEquals(SleepDebt.Result.Debt(0, 5), SleepDebt.of(nights(5, 7 * hour), 7 * 60, today, zone))
        assertEquals(SleepDebt.Result.Debt(5 * 90, 5), SleepDebt.of(nights(5, 7 * hour), 8 * 60 + 30, today, zone))
    }

    @Test fun `the need stepper moves in 15 minute steps between 5 and 11 hours`() {
        assertEquals(8 * 60 + 15, SleepDebt.stepNeed(8 * 60, up = true))
        assertEquals(7 * 60 + 45, SleepDebt.stepNeed(8 * 60, up = false))
        assertEquals(SleepDebt.MAX_NEED_MINUTES, SleepDebt.stepNeed(11 * 60, up = true))
        assertEquals(SleepDebt.MIN_NEED_MINUTES, SleepDebt.stepNeed(5 * 60, up = false))
        // A value from an older backup that is off the grid or out of range comes back onto it.
        assertEquals(8 * 60 + 15, SleepDebt.stepNeed(8 * 60 + 7, up = true))
        assertEquals(8 * 60, SleepDebt.stepNeed(8 * 60 + 7, up = false))
        assertEquals(SleepDebt.MIN_NEED_MINUTES, SleepDebt.stepNeed(2 * 60, up = true))
        assertEquals(SleepDebt.MAX_NEED_MINUTES, SleepDebt.stepNeed(18 * 60, up = false))
        assertEquals(true, SleepDebt.canStep(8 * 60, up = true))
        assertEquals(false, SleepDebt.canStep(11 * 60, up = true))
        assertEquals(false, SleepDebt.canStep(5 * 60, up = false))
        assertEquals(true, SleepDebt.canStep(18 * 60, up = false))
    }
}
