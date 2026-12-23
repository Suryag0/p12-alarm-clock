package com.riyadm.wakenudge.widget

import com.riyadm.wakenudge.domain.model.TimeFormat
import com.riyadm.wakenudge.domain.model.WorldClockCity
import com.riyadm.wakenudge.widget.WorldClockLayout.Rows
import com.riyadm.wakenudge.widget.WorldClockLayout.Shape
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldClockLogicTest {

    private val dhaka = ZoneId.of("Asia/Dhaka")
    private val berlin = ZoneId.of("Europe/Berlin")
    private val newYork = ZoneId.of("America/New_York")
    private val kathmandu = ZoneId.of("Asia/Kathmandu")

    private fun at(zone: ZoneId, month: Int, day: Int, hour: Int, minute: Int = 0) =
        ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, zone)

    private fun face(zone: ZoneId, now: ZonedDateTime) = WorldClocks.face(zone.id, "x", now)

    private val cities = listOf(
        WorldClockCity("Asia/Kathmandu", "Kathmandu", 0),
        WorldClockCity("America/New_York", "New York", 1),
    )

    // ---- how far ahead, and which day ---------------------------------------------------------------------------------

    @Test fun `the same zone is no difference and the same day`() {
        val face = face(dhaka, at(dhaka, 10, 21, 12))
        assertEquals(0, face.offsetMinutes)
        assertEquals(0, face.dayShift)
    }

    @Test fun `half-hour and quarter-hour zones keep their minutes`() {
        assertEquals(5 * 60 + 45, face(kathmandu, at(ZoneId.of("UTC"), 10, 21, 12)).offsetMinutes)
        assertEquals(-15, face(kathmandu, at(dhaka, 10, 21, 12)).offsetMinutes)
        assertEquals(-(3 * 60 + 30), face(ZoneId.of("America/St_Johns"), at(ZoneId.of("UTC"), 12, 21, 12)).offsetMinutes)
    }

    @Test fun `the difference follows daylight saving in the city and here`() {
        // Europe leaves summer time on 25 October, New York on 1 November: one week with an hour less between them.
        assertEquals(-360, face(newYork, at(berlin, 10, 24, 12)).offsetMinutes)
        assertEquals(-300, face(newYork, at(berlin, 10, 26, 12)).offsetMinutes)
        assertEquals(-360, face(newYork, at(berlin, 11, 2, 12)).offsetMinutes)
    }

    @Test fun `tomorrow and yesterday are by the calendar, not by hours`() {
        assertEquals(1, face(dhaka, at(newYork, 10, 21, 15)).dayShift)
        assertEquals(0, face(dhaka, at(newYork, 10, 21, 13, 59)).dayShift)
        assertEquals(1, face(dhaka, at(newYork, 10, 21, 14)).dayShift)
        assertEquals(-1, face(newYork, at(dhaka, 10, 22, 9)).dayShift)
        assertEquals(0, face(newYork, at(dhaka, 10, 22, 10)).dayShift)
    }

    @Test fun `zones 26 hours apart can be two dates apart`() {
        val face = face(ZoneId.of("Pacific/Kiritimati"), at(ZoneId.of("Etc/GMT+12"), 10, 21, 23))
        assertEquals(2, face.dayShift)
        assertEquals(DayOfWeek.FRIDAY, face.farDay)
        assertNull("a day with a name of its own needs no weekday", face(dhaka, at(newYork, 10, 21, 15)).farDay)
    }

    // ---- which cities a widget shows ----------------------------------------------------------------------------------

    private val now = at(berlin, 10, 21, 12)

    @Test fun `without a choice the widget shows the first clock of the app`() {
        assertEquals("Kathmandu", (WorldClocks.content(null, cities, now) as WorldClockContent.One).face.label)
        assertEquals(WorldClockContent.Empty, WorldClocks.content(null, emptyList(), now))
    }

    @Test fun `all my clocks follows the list, in its order`() {
        fun labels(list: List<WorldClockCity>) =
            (WorldClocks.content(WorldClockChoice.All, list, now) as WorldClockContent.Many).faces.map { it.label }
        assertEquals(listOf("Kathmandu", "New York"), labels(cities))
        assertEquals(listOf("New York"), labels(cities.drop(1)))
        assertEquals(WorldClockContent.Empty, WorldClocks.content(WorldClockChoice.All, emptyList(), now))
    }

    @Test fun `a chosen city stays when its clock is deleted in the app`() {
        val choice = WorldClockChoice.City("America/New_York", "New York")
        val shown = WorldClocks.content(choice, emptyList(), now) as WorldClockContent.One
        assertEquals("New York", shown.face.label)
        assertEquals("America/New_York", shown.face.clockZone)
    }

    @Test fun `a chosen city takes the new name when its clock is renamed in the app`() {
        val choice = WorldClockChoice.City("America/New_York", "New York")
        val renamed = listOf(WorldClockCity("America/New_York", "Mum"))
        assertEquals("Mum", (WorldClocks.content(choice, renamed, now) as WorldClockContent.One).face.label)
        assertEquals(choice.copy(label = "Mum"), WorldClocks.renamed(choice, renamed))
        assertEquals(choice, WorldClocks.renamed(choice, emptyList()))
    }

    @Test fun `a zone this phone does not know is never drawn with a wrong time`() {
        val gone = WorldClockChoice.City("Mars/Olympus", "Olympus")
        assertEquals(WorldClockContent.One(WorldClockFace("Olympus", clockZone = null)), WorldClocks.content(gone, cities, now))
        assertTrue(WorldClocks.zones(gone, cities).isEmpty())

        val withBad = listOf(WorldClockCity("Mars/Olympus", "Olympus"), WorldClockCity("", "Nothing")) + cities
        assertEquals("Kathmandu", (WorldClocks.content(null, withBad, now) as WorldClockContent.One).face.label)
        assertEquals(2, (WorldClocks.content(WorldClockChoice.All, withBad, now) as WorldClockContent.Many).faces.size)
        assertEquals(setOf(kathmandu, newYork), WorldClocks.zones(WorldClockChoice.All, withBad))
        assertEquals(setOf(kathmandu), WorldClocks.zones(null, withBad))
    }

    @Test fun `the zone handed to the launcher means the same there as here`() {
        val summer = Instant.parse("2026-07-01T00:00:00Z")
        val winter = Instant.parse("2026-12-01T00:00:00Z")
        for (id in ZoneId.getAvailableZoneIds() + listOf("+05:45", "UTC+05:45", "GMT-3", "Z", "UTC")) {
            val zone = ZoneId.of(id)
            val clock = TimeZone.getTimeZone(WorldClocks.clockZoneId(zone))
            for (instant in listOf(summer, winter)) {
                assertEquals(id, zone.rules.getOffset(instant).totalSeconds * 1000, clock.getOffset(instant.toEpochMilli()))
            }
        }
    }

    // ---- when the text goes stale -------------------------------------------------------------------------------------

    @Test fun `without a world clock there is nothing extra to wait for`() {
        assertNull(WorldClocks.nextChange(now, emptyList()))
        assertEquals(SurfaceRollover.nextRollover(now), SurfaceRollover.nextRollover(now, emptyList()))
    }

    @Test fun `midnight in the city comes before midnight here`() {
        // Noon in Berlin is 15:45 in Kathmandu, whose midnight is 8 h 15 min away.
        assertEquals(at(berlin, 10, 21, 20, 15).toInstant(), WorldClocks.nextChange(now, listOf(kathmandu)))
        assertEquals(at(berlin, 10, 21, 20, 15).plusSeconds(2), SurfaceRollover.nextRollover(now, listOf(kathmandu)))
    }

    @Test fun `midnight here still counts when the city's is later`() {
        assertEquals(at(berlin, 10, 22, 0).plusSeconds(2), SurfaceRollover.nextRollover(now, listOf(newYork)))
    }

    @Test fun `the earliest of several cities wins`() {
        assertEquals(at(berlin, 10, 21, 20, 15).toInstant(), WorldClocks.nextChange(now, listOf(newYork, kathmandu)))
    }

    @Test fun `exactly at the city's midnight the next one is a day away`() {
        val midnight = at(kathmandu, 10, 22, 0).withZoneSameInstant(berlin)
        assertEquals(midnight.plusDays(1).toInstant(), WorldClocks.nextChange(midnight, listOf(kathmandu)))
    }

    @Test fun `a clock change in the city is a moment of its own`() {
        // New York falls back at 02:00 on 1 November (06:00 UTC). In Dhaka that is noon, with no midnight near.
        val morning = at(dhaka, 11, 1, 11)
        val change = Instant.parse("2026-11-01T06:00:00Z")
        assertEquals(change, WorldClocks.nextChange(morning, listOf(newYork)))
        assertEquals(-600, face(newYork, change.minusSeconds(1).atZone(dhaka)).offsetMinutes)
        assertEquals(-660, face(newYork, change.atZone(dhaka)).offsetMinutes)
    }

    @Test fun `a clock change here counts too`() {
        // Berlin goes back at 03:00 on 25 October, 01:00 UTC.
        assertEquals(Instant.parse("2026-10-25T01:00:00Z"), WorldClocks.nextChange(at(berlin, 10, 25, 1), listOf(dhaka)))
    }

    @Test fun `between two changes the words never change`() {
        val zones = listOf(newYork, kathmandu, ZoneId.of("Australia/Lord_Howe"), ZoneId.of("Pacific/Kiritimati"))
        var moment = at(berlin, 10, 20, 7)
        repeat(60) {
            val next = SurfaceRollover.nextRollover(moment, zones)
            assertTrue(next.isAfter(moment))
            // The rollover lands two seconds after the change.
            val last = next.minusSeconds(3)
            if (last.isAfter(moment)) for (zone in zones) assertEquals("$zone $moment..$last", face(zone, moment), face(zone, last))
            moment = next
        }
        assertTrue("sixty steps cover both clock changes", moment.isAfter(at(berlin, 11, 2, 0)))
    }

    // ---- formats ------------------------------------------------------------------------------------------------------

    @Test fun `the system's clock style is followed, AM and PM only on a 12-hour clock`() {
        val formats = WorldClockFormats.of(TimeFormat.SYSTEM, "EEE, MMM d")
        assertEquals("hh" to "HH", formats.hours12 to formats.hours24)
        assertEquals("h:mm a" to "HH:mm", formats.time12 to formats.time24)
        assertEquals("EEE, MMM d · a" to "EEE, MMM d", formats.dateWithMarker12 to formats.dateWithMarker24)
    }

    @Test fun `the app's own clock style wins over the system's`() {
        val twelve = WorldClockFormats.of(TimeFormat.H12, "d")
        assertEquals("hh" to "hh", twelve.hours12 to twelve.hours24)
        assertEquals("h:mm a" to "h:mm a", twelve.time12 to twelve.time24)
        assertEquals("d · a" to "d · a", twelve.dateWithMarker12 to twelve.dateWithMarker24)
        val full = WorldClockFormats.of(TimeFormat.H24, "d")
        assertEquals("HH" to "HH", full.hours12 to full.hours24)
        assertEquals("HH:mm" to "HH:mm", full.time12 to full.time24)
        assertEquals("d" to "d", full.dateWithMarker12 to full.dateWithMarker24)
    }

    // ---- sizes --------------------------------------------------------------------------------------------------------

    @Test fun `tall cards stack the hours over the minutes, low ones use one line`() {
        assertEquals(Shape.TALL, WorldClockLayout.ofOne(150f, 240f))
        assertEquals(Shape.TALL, WorldClockLayout.ofOne(170f, 190f))
        assertEquals(Shape.WIDE, WorldClockLayout.ofOne(300f, 60f))
        assertEquals(Shape.WIDE, WorldClockLayout.ofOne(350f, 200f))
        assertEquals(Shape.COMPACT, WorldClockLayout.ofOne(130f, 60f))
    }

    @Test fun `all my clocks shows as many as fit and says how many are left`() {
        assertEquals(Rows(3, 0), WorldClockLayout.rows(200f, 3, 1f))
        assertEquals(Rows(3, 4), WorldClockLayout.rows(200f, 7, 1f))
        assertEquals("bigger letters, fewer rows", Rows(1, 6), WorldClockLayout.rows(200f, 7, 2f))
        assertEquals("one row at the very least, without a line there is no room for", Rows(1, 0), WorldClockLayout.rows(40f, 5, 2f))
        assertEquals(Rows(9, 11), WorldClockLayout.rows(2_000f, 20, 1f))
    }

    @Test fun `text never gets higher than its share, whatever the font scale`() {
        for (scale in listOf(0.85f, 1f, 1.3f, 2f)) {
            val drawn = WorldClockLayout.textSp(9, wanted = 16f, maxHeightDp = 20f, widthDp = 120f, fontScale = scale) * scale
            assertTrue("$scale: $drawn", drawn * 1.2f <= 20.01f && drawn >= 9f)
        }
        assertEquals(16f, WorldClockLayout.textSp(5, 16f, 40f, 200f, 1f), 0.01f)
    }

    @Test fun `long names shrink to the width, but stay readable`() {
        assertTrue(WorldClockLayout.textSp(20, 16f, 40f, 120f, 1f) < 16f)
        assertEquals(9f, WorldClockLayout.textSp(60, 16f, 40f, 120f, 1f), 0.01f)
    }

    @Test fun `the longest time fits its width and height`() {
        for (scale in listOf(1f, 2f)) for (is24 in listOf(true, false)) {
            val drawn = WorldClockLayout.timeSp(64f, 40f, 100f, is24, scale) * scale
            assertTrue(drawn * 1.2f <= 40.01f)
            assertTrue(drawn * (if (is24) 2.5f else 3.6f) <= 100f)
        }
    }
}
