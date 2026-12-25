package com.riyadm.wakenudge.domain

import com.riyadm.wakenudge.domain.model.AlarmDefaults
import com.riyadm.wakenudge.domain.model.Hardness
import com.riyadm.wakenudge.domain.model.HardnessPresets
import com.riyadm.wakenudge.domain.model.SoundMode
import com.riyadm.wakenudge.domain.model.SoundSettings
import com.riyadm.wakenudge.domain.model.SoundSource
import com.riyadm.wakenudge.domain.model.VacationMode
import com.riyadm.wakenudge.domain.scheduling.NapAlarm
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.domain.scheduling.SchedulingContext
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NapAlarmTest {

    private val london = ZoneId.of("Europe/London")
    private val newYork = ZoneId.of("America/New_York")
    private val calculator = NextTriggerCalculator()

    private fun at(zone: ZoneId, y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0, nanos: Int = 0) =
        ZonedDateTime.of(LocalDateTime.of(y, mo, d, h, mi, s, nanos), zone)

    /** Where the calculator will actually ring the alarm made at [now], with vacation and an exception day in force. */
    private fun ringsAt(now: ZonedDateTime, minutes: Int, defaults: AlarmDefaults = AlarmDefaults()): ZonedDateTime? {
        val alarm = NapAlarm.create(now, minutes, defaults)
        val hostile = SchedulingContext(
            vacation = VacationMode(enabled = true, resumeEpochDay = null),
            exceptionDays = (-2L..2L).map { now.toLocalDate().toEpochDay() + it }.toSet(),
        )
        return calculator.next(alarm, now, hostile)
    }

    @Test
    fun `an exact minute plus the nap is the ring time`() {
        val now = at(london, 2026, 12, 9, 14, 15)
        assertEquals(at(london, 2026, 12, 9, 14, 35), NapAlarm.ringAt(now, 20))
    }

    @Test
    fun `seconds into a minute round up to the next whole minute`() {
        val now = at(london, 2026, 12, 9, 14, 15, 1)
        assertEquals(at(london, 2026, 12, 9, 14, 36), NapAlarm.ringAt(now, 20))
        val late = at(london, 2026, 12, 9, 14, 15, 59, 999_000_000)
        assertEquals(at(london, 2026, 12, 9, 14, 36), NapAlarm.ringAt(late, 20))
        val nanos = at(london, 2026, 12, 9, 14, 15, 0, 1)
        assertEquals(at(london, 2026, 12, 9, 14, 36), NapAlarm.ringAt(nanos, 20))
    }

    @Test
    fun `every chip rings no earlier than asked and less than a minute later`() {
        val now = at(london, 2026, 12, 9, 14, 15, 42)
        for (m in NapAlarm.CHOICES) {
            val ring = NapAlarm.ringAt(now, m)
            val ms = ChronoUnit.MILLIS.between(now, ring)
            assertTrue("$m min rings at $ring", ms >= m * 60_000L && ms < (m + 1) * 60_000L)
            assertEquals(0, ring.second)
            assertEquals(0, ring.nano)
        }
    }

    @Test
    fun `never rings in the past or within the current minute`() {
        val now = at(london, 2026, 12, 9, 14, 15, 59, 999_000_000)
        for (m in listOf(Int.MIN_VALUE, -5, 0, 1)) {
            val ring = NapAlarm.ringAt(now, m)
            assertTrue("$m gives $ring", ring.isAfter(now))
            assertTrue("$m gives $ring", ring >= now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1))
            assertEquals(ring, ringsAt(now, m))
        }
    }

    @Test
    fun `an absurd length is held to the longest nap`() {
        val now = at(london, 2026, 12, 9, 14, 15)
        assertEquals(now.plusMinutes(NapAlarm.MAX_MINUTES.toLong()), NapAlarm.ringAt(now, Int.MAX_VALUE))
    }

    @Test
    fun `the alarm is a one-time nap pinned to its date`() {
        val now = at(london, 2026, 12, 9, 14, 15, 30)
        val alarm = NapAlarm.create(now, 20, AlarmDefaults(), label = "Nap")
        assertEquals(0L, alarm.id)
        assertEquals("Nap", alarm.label)
        assertEquals(14, alarm.hour)
        assertEquals(36, alarm.minute)
        assertEquals(now.toLocalDate().toEpochDay(), alarm.oneTimeEpochDay)
        assertEquals(0, alarm.repeatDaysMask)
        assertFalse(alarm.isRepeating)
        assertTrue(alarm.enabled)
        assertTrue(alarm.deleteAfterUse)
        assertTrue(alarm.ignoreVacation)
        assertFalse(alarm.respectExceptions)
        assertEquals(null, alarm.groupId)
        assertEquals(null, alarm.skipEpochDay)
        assertEquals(0, alarm.upcomingNoticeMinutes)
    }

    @Test
    fun `crossing midnight pins the next day`() {
        val now = at(london, 2026, 12, 31, 23, 50, 10)
        val alarm = NapAlarm.create(now, 20, AlarmDefaults())
        assertEquals(0, alarm.hour)
        assertEquals(11, alarm.minute)
        assertEquals(now.toLocalDate().plusDays(1).toEpochDay(), alarm.oneTimeEpochDay)
        assertEquals(at(london, 2027, 1, 1, 0, 11), ringsAt(now, 20))
    }

    @Test
    fun `vacation and exception days do not hold a nap back`() {
        val now = at(london, 2026, 12, 9, 14, 15)
        assertEquals(at(london, 2026, 12, 9, 14, 35), ringsAt(now, 20))
    }

    @Test
    fun `a nap across the spring-forward gap rings after the nap's length`() {
        // New York, 8 March 2026: 02:00 EST jumps to 03:00 EDT.
        val now = at(newYork, 2026, 3, 8, 1, 50)
        val ring = NapAlarm.ringAt(now, 20)
        assertEquals(20L, ChronoUnit.MINUTES.between(now, ring))
        assertEquals(3, ring.hour)
        assertEquals(10, ring.minute)
        assertEquals(ring, ringsAt(now, 20))
    }

    @Test
    fun `a nap into the repeated hour of the fall-back still rings, and never late`() {
        // New York, 1 November 2026: 02:00 EDT falls back to 01:00 EST, so 01:00 to 01:59 happens twice. A wall time in
        // that hour rings at its first occurrence, so 01:10 EST (20 minutes after 01:50 EDT) can't be stored as such.
        val now = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 11, 1, 1, 50), newYork, null).withEarlierOffsetAtOverlap()
        val ring = NapAlarm.ringAt(now, 20)
        val rings = ringsAt(now, 20)!!
        assertEquals(ring, rings)
        assertTrue(rings.isAfter(now))
        assertEquals(ZonedDateTime.ofLocal(LocalDateTime.of(2026, 11, 1, 1, 59), newYork, null).withEarlierOffsetAtOverlap(), rings)
    }

    @Test
    fun `the last minute before the fall-back still gets a ring after now`() {
        val now = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 11, 1, 1, 59, 30), newYork, null).withEarlierOffsetAtOverlap()
        for (m in NapAlarm.CHOICES) {
            val rings = ringsAt(now, m)!!
            assertEquals(NapAlarm.ringAt(now, m), rings)
            assertTrue(rings >= now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1))
        }
    }

    /** Whether an alarm can say [t]: its wall time, read back the way the calculator reads it, is [t] itself. */
    private fun storable(t: ZonedDateTime) = ZonedDateTime.of(t.toLocalDateTime(), t.zone).toInstant() == t.toInstant()

    /** The rule for every [now] and length: rings after the current minute, on time when it can, early before late. */
    private fun checkRule(now: ZonedDateTime, m: Int) {
        val rings = ringsAt(now, m)
        assertNotNull("${now.zone} $now +$m", rings)
        assertEquals("${now.zone} $now +$m", NapAlarm.ringAt(now, m), rings)
        val earliest = now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
        assertTrue("$now +$m rings $rings", rings!! >= earliest)
        val raw = now.plusMinutes(m.toLong())
        val target = raw.truncatedTo(ChronoUnit.MINUTES).let { if (it == raw) it else it.plusMinutes(1) }
        if (storable(target)) {
            assertEquals("$now +$m", target, rings)
        } else if (rings.isAfter(target)) {
            // Late only when no minute from the next one up to the target could be stored.
            var t = earliest
            while (t.isBefore(target)) {
                assertFalse("$now +$m rang late at $rings though $t was free", storable(t))
                t = t.plusMinutes(1)
            }
        }
    }

    @Test
    fun `every thirteenth minute of a year follows the rule in every zone tried`() {
        for (zone in listOf(london, newYork, ZoneId.of("Australia/Lord_Howe"), ZoneId.of("Asia/Kolkata"))) {
            var now = at(zone, 2026, 1, 1, 0, 0, 17)
            val end = now.plusYears(1)
            while (now.isBefore(end)) {
                for (m in listOf(15, 90)) checkRule(now, m)
                now = now.plusMinutes(13)
            }
        }
    }

    @Test
    fun `every second of the clock changes follows the rule`() {
        val changes = listOf(
            at(newYork, 2026, 3, 8, 0, 0), at(newYork, 2026, 10, 31, 23, 0),
            at(london, 2026, 3, 29, 0, 0), at(london, 2026, 10, 25, 0, 0),
            // A half-hour change.
            at(ZoneId.of("Australia/Lord_Howe"), 2026, 4, 5, 0, 0), at(ZoneId.of("Australia/Lord_Howe"), 2026, 10, 4, 0, 0),
        )
        for (start in changes) {
            var now = start
            val end = start.plusHours(4)
            while (now.isBefore(end)) {
                for (m in NapAlarm.CHOICES) checkRule(now, m)
                now = now.plusSeconds(37)
            }
        }
    }

    @Test
    fun `the level is the default one, capped at Normal`() {
        val expected = mapOf(
            Hardness.EASY to Hardness.EASY,
            Hardness.NORMAL to Hardness.NORMAL,
            Hardness.HARD to Hardness.NORMAL,
            Hardness.NO_MERCY to Hardness.NORMAL,
            Hardness.CUSTOM to Hardness.NORMAL,
        )
        val now = at(london, 2026, 12, 9, 14, 15)
        for ((level, nap) in expected) {
            assertEquals(nap, NapAlarm.levelFor(level))
            val alarm = NapAlarm.create(now, 20, AlarmDefaults(level = level))
            assertEquals("default $level", nap, HardnessPresets.levelOf(alarm))
            assertFalse("default $level", HardnessPresets.isStrict(alarm))
            assertTrue("default $level", alarm.antiOversleep.emergencyStopEnabled)
            assertTrue("default $level", alarm.antiOversleep.editLockMinutes <= 15)
            assertFalse("default $level", alarm.wakeCheck.enabled)
            assertTrue("default $level", alarm.snooze.enabled)
            assertTrue("default $level", alarm.snoozeMissions.isEmpty())
        }
    }

    @Test
    fun `a Hard default nap is plain Normal and adds no missions on its own`() {
        val alarm = NapAlarm.create(at(london, 2026, 12, 9, 14, 15), 20, AlarmDefaults(level = Hardness.HARD))
        assertTrue("no automatic missions", alarm.missions.isEmpty())
        assertEquals(Hardness.NORMAL, HardnessPresets.levelOf(alarm))
        assertEquals(15, alarm.antiOversleep.editLockMinutes)
        assertFalse(alarm.antiOversleep.lockOverrideMission)
        assertFalse(alarm.volume.useMaxSystemVolume)
        assertFalse(alarm.volume.extraLoud)
    }

    @Test
    fun `an Easy default nap has no mission`() {
        val alarm = NapAlarm.create(at(london, 2026, 12, 9, 14, 15), 20, AlarmDefaults(level = Hardness.EASY))
        assertTrue(alarm.missions.isEmpty())
        assertEquals(0, alarm.antiOversleep.editLockMinutes)
    }

    @Test
    fun `the default sound is kept`() {
        val sound = SoundSettings(mode = SoundMode.SINGLE, source = SoundSource.SYSTEM, uri = "content://media/internal/audio/media/7")
        val alarm = NapAlarm.create(at(london, 2026, 12, 9, 14, 15), 20, AlarmDefaults(sound = sound))
        assertEquals(sound, alarm.sound)
    }
}
