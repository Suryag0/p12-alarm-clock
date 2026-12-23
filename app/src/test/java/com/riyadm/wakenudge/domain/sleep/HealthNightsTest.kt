package com.riyadm.wakenudge.domain.sleep

import com.riyadm.wakenudge.domain.sleep.HealthStageType.AWAKE
import com.riyadm.wakenudge.domain.sleep.HealthStageType.AWAKE_IN_BED
import com.riyadm.wakenudge.domain.sleep.HealthStageType.DEEP
import com.riyadm.wakenudge.domain.sleep.HealthStageType.LIGHT
import com.riyadm.wakenudge.domain.sleep.HealthStageType.OUT_OF_BED
import com.riyadm.wakenudge.domain.sleep.HealthStageType.REM
import com.riyadm.wakenudge.domain.sleep.HealthStageType.SLEEPING
import com.riyadm.wakenudge.domain.sleep.HealthStageType.UNKNOWN
import com.riyadm.wakenudge.domain.sleep.SleepScore.Part
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthNightsTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val watch = "com.example.watch"
    private val phone = "com.example.phone"

    private fun at(text: String, zone: ZoneId = this.zone): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val evening = at("2026-12-01T23:00")

    private fun session(from: Long, to: Long, app: String = watch, stages: List<HealthStage> = emptyList(), start: ZoneOffset? = null, end: ZoneOffset? = null) =
        HealthSession(from, to, app, stages, start, end)

    /** Stages one after another from [from]: minutes and type. */
    private fun stages(from: Long, vararg parts: Pair<Int, HealthStageType>): List<HealthStage> {
        var t = from
        return parts.map { (minutes, type) -> HealthStage(t, t + minutes * min, type).also { t = it.endMs } }
    }

    private fun staged(from: Long, vararg parts: Pair<Int, HealthStageType>, app: String = watch) =
        session(from, from + parts.sumOf { it.first } * min, app, stages(from, *parts))

    private fun own(id: Long, from: Long, to: Long, asleep: Long = to - from - 30 * min, mic: Boolean = false, verdict: NightVerdict = NightVerdict.OK): Night {
        val summary = if (verdict == NightVerdict.OK) {
            NightSummary(verdict, emptyList(), to - from, asleep, 10 * min, 0, 0, asleep, 0, 0, to - from < hour)
        } else NightSummary.none(verdict, to - from, to - from < hour)
        return Night(id, from, to, summary, mic)
    }

    // ---- what is usable ------------------------------------------------------------------------------------------

    @Test fun `own records, empty, backward, endless and future sessions are left out`() {
        val now = evening + 12 * hour
        val good = session(evening, evening + 8 * hour)
        val list = listOf(
            good,
            good.copy(packageName = "own"),
            session(evening, evening), session(evening, evening - hour),
            session(evening - 40 * hour, evening),
            session(now + hour, now + 2 * hour), session(now - hour, now + hour),
            session(-5, hour),
        )
        assertEquals(listOf(good), HealthNights.usable(list, "own", now))
    }

    @Test fun `another clock a little ahead of this one is not the future`() {
        val now = evening + 8 * hour
        assertEquals(1, HealthNights.usable(listOf(session(evening, now + 2 * min)), "own", now).size)
    }

    // ---- one app per night ---------------------------------------------------------------------------------------

    @Test fun `of two apps with the same night the one with stages wins, though it is shorter`() {
        val plain = session(evening, evening + 8 * hour, phone)
        val rich = staged(evening + 10 * min, 200 to LIGHT, 100 to DEEP, 100 to REM)
        assertEquals(listOf(rich), HealthNights.pick(listOf(plain, rich)))
    }

    @Test fun `without stages the longer one wins, whatever the order`() {
        val short = session(evening + hour, evening + 6 * hour, phone)
        val long = session(evening, evening + 8 * hour)
        assertEquals(listOf(long), HealthNights.pick(listOf(short, long)))
        assertEquals(listOf(long), HealthNights.pick(listOf(long, short)))
    }

    @Test fun `a nap with stages does not push out the whole night`() {
        val night = session(evening, evening + 8 * hour, phone)
        val nap = staged(evening + 8 * hour - 10 * min, 40 to LIGHT)
        assertEquals(listOf(night), HealthNights.pick(listOf(night, nap)))
    }

    @Test fun `stages that say nothing are not stages`() {
        val vague = staged(evening, 300 to UNKNOWN)
        val long = session(evening, evening + 8 * hour, phone)
        assertEquals(listOf(long), HealthNights.pick(listOf(vague, long)))
    }

    @Test fun `one night in two pieces stays with one app`() {
        val a1 = staged(evening, 180 to LIGHT)
        val a2 = staged(evening + 200 * min, 240 to LIGHT)
        val b1 = staged(evening, 190 to LIGHT, app = phone)
        val b2 = staged(evening + 205 * min, 200 to LIGHT, app = phone)
        assertEquals(listOf(a1, a2), HealthNights.pick(listOf(b1, a2, b2, a1)))
    }

    @Test fun `a nap only the other app saw is kept`() {
        val night = staged(evening, 480 to LIGHT)
        val sameNight = session(evening, evening + 8 * hour, phone)
        val nap = session(evening + 15 * hour, evening + 16 * hour, phone)
        assertEquals(listOf(night, nap), HealthNights.pick(listOf(night, sameNight, nap)))
    }

    @Test fun `the same app writing a night twice counts once`() {
        val a = session(evening, evening + 8 * hour)
        val b = session(evening + 5 * min, evening + 8 * hour + 5 * min)
        assertEquals(1, HealthNights.pick(listOf(a, b)).size)
        assertEquals(listOf(a), HealthNights.pick(listOf(a, a)))
    }

    @Test fun `nothing picked ever overlaps`() {
        val random = Random(16)
        repeat(300) {
            val list = List(random.nextInt(1, 14)) {
                val from = evening + random.nextLong(0, 72 * hour)
                val to = from + random.nextLong(min, 10 * hour)
                session(from, to, "app" + random.nextInt(3), if (random.nextBoolean()) listOf(HealthStage(from, to, LIGHT)) else emptyList())
            }
            val picked = HealthNights.pick(list)
            assertTrue(picked.isNotEmpty())
            picked.zipWithNext().forEach { (a, b) -> assertTrue(a.endMs <= b.startMs) }
            assertTrue(list.containsAll(picked))
        }
    }

    // ---- one session as a night ----------------------------------------------------------------------------------

    @Test fun `a session without stages is asleep for its length and claims nothing else`() {
        val s = HealthNights.summary(session(evening, evening + 8 * hour))
        assertEquals(NightVerdict.OK, s.verdict)
        assertEquals(8 * hour, s.asleepMs)
        assertEquals(8 * hour, s.unstagedMs)
        assertNull(s.latencyMs)
        assertTrue(s.sleepFound)
        assertTrue(s.stages.isEmpty())
        assertEquals(setOf(Part.LATENCY, Part.AWAKE, Part.EFFICIENCY), s.notRecorded)
        val score = SleepScore.of(s)!!
        assertEquals(100, score.total)
        assertEquals(mapOf(Part.ASLEEP to 40), score.parts)
    }

    @Test fun `stages become the app's own`() {
        val s = HealthNights.summary(staged(evening, 15 to AWAKE_IN_BED, 60 to LIGHT, 90 to DEEP, 10 to AWAKE, 5 to OUT_OF_BED, 200 to SLEEPING, 60 to REM, 20 to AWAKE))
        assertEquals(460 * min, s.inBedMs)
        assertEquals(410 * min, s.asleepMs)
        assertEquals(15 * min, s.latencyMs)
        assertEquals("only between falling asleep and waking up", 15 * min, s.awakeAfterOnsetMs)
        assertEquals(50 * min, s.awakeMs)
        assertEquals(listOf(90 * min, 60 * min, 60 * min, 200 * min), listOf(s.deepMs, s.lightMs, s.remMs, s.unstagedMs))
        assertTrue(s.notRecorded.isEmpty())
        assertEquals(920, s.stages.size)
        assertEquals(SleepStage.AWAKE, s.stages[0])
        assertEquals(SleepStage.LIGHT, s.stages[30])
        assertEquals(SleepStage.DEEP, s.stages[150])
        assertEquals(SleepStage.ASLEEP, s.stages[400])
        assertEquals(SleepStage.AWAKE, s.stages.last())
        assertEquals(Part.entries.toSet(), SleepScore.of(s)!!.parts.keys)
    }

    @Test fun `a session that starts asleep does not say how long falling asleep took`() {
        val s = HealthNights.summary(staged(evening, 200 to LIGHT, 20 to AWAKE, 200 to DEEP))
        assertNull(s.latencyMs)
        assertTrue(s.sleepFound)
        assertEquals(20 * min, s.awakeAfterOnsetMs)
        assertEquals(setOf(Part.LATENCY, Part.EFFICIENCY), s.notRecorded)
    }

    @Test fun `complete stages without waking mean no waking, patchy ones mean nobody knows`() {
        assertFalse(Part.AWAKE in HealthNights.summary(staged(evening, 200 to LIGHT, 200 to DEEP)).notRecorded)
        val patchy = session(evening, evening + 8 * hour, stages = stages(evening + hour, 60 to LIGHT, 60 to DEEP))
        val s = HealthNights.summary(patchy)
        assertTrue(Part.AWAKE in s.notRecorded)
        assertEquals("gaps are sleep of an unknown stage", 8 * hour, s.asleepMs)
        assertEquals(6 * hour, s.unstagedMs)
    }

    @Test fun `a session awake from end to end has no sleep and no score`() {
        val s = HealthNights.summary(staged(evening, 90 to AWAKE))
        assertFalse(s.sleepFound)
        assertEquals(0L, s.asleepMs)
        assertNull(SleepScore.of(s))
    }

    @Test fun `stages outside the session, backward or on top of each other never make more time than there is`() {
        val random = Random(4)
        repeat(300) {
            val length = random.nextLong(min, 12 * hour)
            val stages = List(random.nextInt(0, 12)) {
                val from = evening + random.nextLong(-hour, 13 * hour)
                HealthStage(from, from + random.nextLong(-hour, 4 * hour), HealthStageType.entries.random(random))
            }
            val s = HealthNights.summary(session(evening, evening + length, stages = stages))
            assertEquals(length, s.asleepMs + s.awakeMs)
            assertEquals(s.asleepMs, s.deepMs + s.lightMs + s.remMs + s.unstagedMs)
            assertTrue(s.awakeAfterOnsetMs in 0..s.awakeMs)
            assertTrue((s.latencyMs ?: 0) in 0..length)
            SleepScore.of(s)?.let { assertTrue(it.total in 0..100) }
        }
    }

    @Test fun `naps are short and get no score`() {
        val s = HealthNights.summary(session(evening, evening + 40 * min))
        assertTrue(s.short)
        assertNull(SleepScore.of(s))
    }

    // ---- together with this phone's own nights --------------------------------------------------------------------

    @Test fun `a night both have is one night, with the other app's times and this phone's sounds`() {
        val mine = own(7, evening - 20 * min, evening + 8 * hour, mic = true)
        val theirs = staged(evening, 15 to AWAKE, 400 to LIGHT, 20 to AWAKE)
        val night = HealthNights.merge(listOf(mine), listOf(theirs), zone).single()
        assertEquals(7L, night.sessionId)
        assertEquals(theirs.startMs to theirs.endMs, night.startedAt to night.endedAt)
        assertEquals(400 * min, night.summary.asleepMs)
        assertTrue(night.usedMicrophone)
        assertEquals(listOf(7L), night.health!!.ownSessionIds)
        assertEquals(watch, night.health!!.packageName)
    }

    @Test fun `nights only one of them has all stay, and own ones are untouched`() {
        val mine = own(1, evening, evening + 7 * hour)
        val theirs = session(evening + 24 * hour, evening + 31 * hour)
        val nights = HealthNights.merge(listOf(mine), listOf(theirs), zone)
        assertEquals(mine, nights[0])
        assertEquals(-theirs.endMs, nights[1].sessionId)
        assertTrue(nights[1].health!!.ownSessionIds.isEmpty())
    }

    @Test fun `a scrap from the other app does not replace a whole tracked night, and is not added to it`() {
        val mine = own(1, evening, evening + 8 * hour)
        val scrap = session(evening + 7 * hour + 50 * min, evening + 8 * hour + 40 * min)
        assertEquals(listOf(mine), HealthNights.merge(listOf(mine), listOf(scrap), zone))
    }

    @Test fun `a night this phone could not estimate takes the other app's sleep`() {
        val mine = own(1, evening, evening + 8 * hour, verdict = NightVerdict.NO_MOVEMENT)
        val night = HealthNights.merge(listOf(mine), listOf(session(evening, evening + 3 * hour)), zone).single()
        assertEquals(3 * hour, night.summary.asleepMs)
    }

    @Test fun `tracking started twice in one night belongs to the one night`() {
        val a = own(1, evening, evening + 2 * hour)
        val b = own(2, evening + 3 * hour, evening + 8 * hour, mic = true)
        val night = HealthNights.merge(listOf(a, b), listOf(session(evening, evening + 8 * hour)), zone).single()
        assertEquals("the closest match first", listOf(2L, 1L), night.health!!.ownSessionIds)
        assertEquals(2L, night.sessionId)
        assertTrue(night.usedMicrophone)
    }

    @Test fun `a night split by the other app keeps each own session on one piece only`() {
        val mine = own(1, evening, evening + 8 * hour)
        val nights = HealthNights.merge(
            listOf(mine), listOf(session(evening, evening + 3 * hour), session(evening + 3 * hour + 30 * min, evening + 8 * hour)), zone,
        )
        assertEquals(2, nights.size)
        assertEquals(2, nights.map { it.sessionId }.toSet().size)
        assertEquals(listOf(1L), nights.flatMap { it.health!!.ownSessionIds })
    }

    @Test fun `ids are unique and no minute is in two nights`() {
        val random = Random(99)
        repeat(300) {
            var t = evening
            val mine = List(random.nextInt(0, 5)) { i ->
                val from = t + random.nextLong(0, 10 * hour)
                val to = from + random.nextLong(2 * min, 9 * hour)
                t = to
                own(i + 1L, from, to, asleep = (to - from) / 2)
            }
            val theirs = List(random.nextInt(0, 8)) {
                val from = evening + random.nextLong(0, 60 * hour)
                session(from, from + random.nextLong(min, 9 * hour), "app" + random.nextInt(2))
            }
            val nights = HealthNights.merge(mine, HealthNights.pick(theirs), zone)
            assertEquals(nights.size, nights.map { it.sessionId }.toSet().size)
            nights.sortedBy { it.startedAt }.zipWithNext().forEach { (a, b) -> assertTrue(a.endedAt <= b.startedAt) }
        }
    }

    // ---- days and time zones --------------------------------------------------------------------------------------

    @Test fun `a night over midnight belongs to the morning, by the clock where it was slept`() {
        val here = HealthNights.merge(emptyList(), listOf(session(evening, evening + 8 * hour, start = ZoneOffset.ofHours(1), end = ZoneOffset.ofHours(1))), zone).single()
        assertNull("the phone's own zone needs no note", here.health!!.endOffset)
        assertEquals(LocalDate.parse("2026-12-02"), SleepWeeks.nightDate(here, zone))

        // Woke up at 07:00 in Tokyo on the 2nd, which is still the 1st in Berlin.
        val tokyo = ZoneOffset.ofHours(9)
        val end = at("2026-12-02T07:00", ZoneId.of("Asia/Tokyo"))
        val away = HealthNights.merge(emptyList(), listOf(session(end - 8 * hour, end, start = tokyo, end = tokyo)), zone).single()
        assertEquals(tokyo, away.health!!.endOffset)
        assertEquals(LocalDate.parse("2026-12-02"), SleepWeeks.nightDate(away, zone))
        assertEquals(LocalDate.parse("2026-12-01"), SleepWeeks.nightDate(away.copy(health = null), zone))
    }

    @Test fun `the night the clocks change is not in another zone`() {
        val from = at("2026-10-24T23:00")
        val to = at("2026-10-25T07:00")
        val night = HealthNights.merge(emptyList(), listOf(session(from, to, start = ZoneOffset.ofHours(2), end = ZoneOffset.ofHours(1))), zone).single()
        assertEquals(9 * hour, night.summary.asleepMs)
        assertNull(night.health!!.startOffset)
        assertNull(night.health!!.endOffset)
    }

    // ---- the week and the debt use the merged nights --------------------------------------------------------------

    @Test fun `sleep debt counts a night both have once`() {
        val today = LocalDate.parse("2026-12-10")
        val nights = (0L until 6L).flatMap { back ->
            val end = today.minusDays(back).atTime(7, 0).atZone(zone).toInstant().toEpochMilli()
            HealthNights.merge(listOf(own(back + 1, end - 8 * hour, end)), listOf(session(end - 7 * hour, end)), zone)
        }
        assertEquals(SleepDebt.Result.Debt(minutes = 6 * 60, trackedDays = 6), SleepDebt.of(nights, 8 * 60, today, zone))
    }

    @Test fun `the averages leave out what a night has no data for`() {
        val start = SleepWeeks.weekStart(LocalDate.parse("2026-12-02"), DayOfWeek.MONDAY)
        val plain = session(evening, evening + 8 * hour)
        val rich = staged(evening + 24 * hour, 30 to AWAKE, 200 to LIGHT, 40 to AWAKE, 200 to DEEP)
        val main = SleepWeeks.mainNights(HealthNights.merge(emptyList(), listOf(plain, rich), zone), start, zone)
        val averages = SleepWeeks.averages(main.values)
        assertEquals(2, averages.nights)
        assertEquals(30 * min, averages.latencyMs)
        assertEquals(40 * min, averages.awakeAfterOnsetMs)
        assertNull(SleepWeeks.averages(main.values.take(1)).awakeAfterOnsetMs)
    }
}
