package com.riyadm.wakenudge.data.sleep

import android.content.SharedPreferences
import app.cash.turbine.test
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.sleep.HealthSession
import com.riyadm.wakenudge.domain.sleep.HealthStage
import com.riyadm.wakenudge.domain.sleep.HealthStageType
import com.riyadm.wakenudge.domain.sleep.Night
import com.riyadm.wakenudge.domain.sleep.NightSummary
import com.riyadm.wakenudge.domain.sleep.NightVerdict
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading Health Connect without a phone: what the screens get when it is off, slow, broken, or not allowed (any more). */
@OptIn(ExperimentalCoroutinesApi::class)
class SleepNightsTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val now = LocalDate.parse("2026-12-02").atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
    private val weekStart = LocalDate.parse("2026-11-30").atStartOfDay(zone).toInstant().toEpochMilli()
    private val weekEnd = weekStart + 7 * day

    private val time = object : TimeSource {
        override fun nowMillis() = now
        override fun zone(): ZoneId = this@SleepNightsTest.zone
    }

    private class Prefs : SharedPreferences by mockk(relaxed = true) {
        val values = HashMap<String, Any?>()
        override fun getBoolean(key: String, def: Boolean) = values[key] as Boolean? ?: def
        override fun getLong(key: String, def: Long) = values[key] as Long? ?: def
        override fun edit(): SharedPreferences.Editor {
            val editor = mockk<SharedPreferences.Editor>()
            every { editor.putBoolean(any(), any()) } answers { values[firstArg()] = secondArg<Boolean>(); editor }
            every { editor.putLong(any(), any()) } answers { values[firstArg()] = secondArg<Long>(); editor }
            every { editor.apply() } just Runs
            return editor
        }
    }

    private inner class Source : HealthSleepSource {
        override val ownPackage = "own"
        var available = HealthAvailability.AVAILABLE
        var allowed = true
        var sessions = listOf<HealthSession>()
        var pageSize = 100
        var fails: Throwable? = null
        var gate: CompletableDeferred<Unit>? = null
        var reads = 0
        var calls = 0
        var range = 0L to 0L

        override fun availability(): HealthAvailability { calls++; return available }
        override suspend fun canRead(): Boolean { calls++; return allowed }
        override suspend fun read(fromMs: Long, toMs: Long, page: String?): HealthPage {
            reads++
            range = fromMs to toMs
            gate?.await()
            fails?.let { throw it }
            // As Health Connect does: by the start of the session.
            val all = sessions.filter { it.startMs in fromMs until toMs }
            val at = page?.toInt() ?: 0
            return HealthPage(all.drop(at).take(pageSize), (at + pageSize).takeIf { it < all.size }?.toString())
        }
        override fun appLabel(packageName: String) = if (packageName == "com.fitbit") "Fitbit" else null
    }

    private val ownNights = MutableStateFlow(listOf<Night>())
    private val repo = mockk<SleepRepository> {
        every { observeNights(any(), any()) } answers { ownNights.map { list -> list.filter { it.endedAt in firstArg<Long>() until secondArg<Long>() } } }
        every { observeLastNight() } returns ownNights.map { list -> list.maxByOrNull { it.endedAt } }
        coEvery { night(any()) } answers { ownNights.value.firstOrNull { it.sessionId == firstArg<Long>() }?.let { NightDetail(it, emptyList(), emptyList(), null) } }
        coEvery { deleteNight(any()) } answers { ownNights.value = ownNights.value.filter { it.sessionId != firstArg<Long>() } }
    }
    private val source = Source()
    private val store = Prefs()
    private val prefs = HealthSleepPrefs(store)
    private fun TestScope.nights() = SleepNights(repo, source, prefs, time, StandardTestDispatcher(testScheduler))

    /** [back] nights ago, 23:00 to 07:00. */
    private fun evening(back: Int) = now - 10 * hour - back * day
    private fun own(id: Long, back: Int, mic: Boolean = false) = Night(
        id, evening(back), evening(back) + 8 * hour,
        NightSummary(NightVerdict.OK, emptyList(), 8 * hour, 7 * hour, 10 * min, 0, 0, 7 * hour, 0, 0, false), mic,
    )
    private fun session(back: Int, app: String = "com.fitbit", end: ZoneOffset? = null) = HealthSession(
        evening(back) + 10 * min, evening(back) + 7 * hour + 10 * min, app,
        listOf(HealthStage(evening(back) + 10 * min, evening(back) + 7 * hour + 10 * min, HealthStageType.LIGHT)), end, end,
    )

    // ---- off -----------------------------------------------------------------------------------------------------

    @Test fun `off by default, and then Health Connect is not even asked`() = runTest {
        ownNights.value = listOf(own(1, 0))
        source.sessions = listOf(session(0), session(1))
        val nights = nights()
        assertFalse(prefs.enabled.value)
        assertEquals(NightsView(ownNights.value), nights.observe(weekStart, weekEnd).first())
        assertEquals(ownNights.value.single(), nights.observeLast().first())
        assertEquals(ownNights.value.single(), nights.detail(1)!!.night)
        assertEquals(0, source.calls)
        assertEquals(0, source.reads)
    }

    @Test fun `switching off in the middle of a read stops it and drops the nights`() = runTest {
        ownNights.value = listOf(own(1, 0))
        source.sessions = (0..2).map { session(it) }
        source.pageSize = 1
        val nights = nights()
        nights.setEnabled(true)
        nights.observe(weekStart, weekEnd).test {
            assertEquals(HealthRead.READING, awaitItem().health)
            assertEquals(3, awaitItem().nights.size)
            source.gate = CompletableDeferred()
            nights.refresh()
            runCurrent()
            val before = source.reads
            nights.setEnabled(false)
            assertEquals(NightsView(ownNights.value), expectMostRecentAfter { it.health == HealthRead.OFF })
            source.gate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals("the next page was not asked for", before, source.reads)
            cancelAndIgnoreRemainingEvents()
        }
        assertNull("the other app's night is forgotten", nights.detail(-session(1).endMs))
    }

    private suspend fun app.cash.turbine.ReceiveTurbine<NightsView>.expectMostRecentAfter(until: (NightsView) -> Boolean): NightsView {
        while (true) awaitItem().let { if (until(it)) return it }
    }

    // ---- on ------------------------------------------------------------------------------------------------------

    @Test fun `own nights are there at once, the others join when they are read, page by page`() = runTest {
        ownNights.value = listOf(own(1, 0, mic = true))
        source.sessions = listOf(session(0), session(1), session(2, "com.nameless"))
        source.pageSize = 1
        source.gate = CompletableDeferred()
        val nights = nights()
        nights.setEnabled(true)
        nights.observe(weekStart, weekEnd).test {
            assertEquals(NightsView(ownNights.value, HealthRead.READING), awaitItem())
            runCurrent()
            expectNoEvents()
            source.gate!!.complete(Unit)
            val view = awaitItem()
            assertEquals(HealthRead.READY, view.health)
            // The night two days ago ended on Monday morning, which is still this week.
            assertEquals(3, view.nights.size)
            assertEquals(3, source.reads)
            val last = view.nights.last()
            assertEquals(1L, last.sessionId)
            assertTrue(last.usedMicrophone)
            assertEquals("Fitbit", last.health!!.label)
            assertNull(view.nights.first().health!!.label)
            assertEquals("com.nameless", view.nights.first().health!!.packageName)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals("one night in each", last(nights))
    }

    private suspend fun last(nights: SleepNights): String {
        val last = nights.observeLast().first { it?.health != null }!!
        return if (last.sessionId == 1L) "one night in each" else "two"
    }

    @Test fun `only the days asked for come out, though more is read to be sure`() = runTest {
        source.sessions = listOf(session(1), session(5))
        val nights = nights()
        nights.setEnabled(true)
        val view = nights.observe(weekStart, weekEnd).first { it.health == HealthRead.READY }
        assertEquals(listOf(session(1).endMs), view.nights.map { it.endedAt })
        assertTrue("a night starts the evening before", source.range.first <= weekStart - day)
        assertTrue("nothing from the future is asked for", source.range.second <= now + hour)
    }

    @Test fun `a night belongs to the week by the clock where it was slept`() = runTest {
        // Ends on Monday 30 November at 06:10 in Berlin, which was still Sunday evening in Honolulu.
        source.sessions = listOf(session(2, end = ZoneOffset.ofHours(-10)))
        val nights = nights()
        nights.setEnabled(true)
        assertTrue(nights.observe(weekStart, weekEnd).first { it.health == HealthRead.READY }.nights.isEmpty())
        assertEquals(1, nights.observe(weekStart - 7 * day, weekStart).first { it.health == HealthRead.READY }.nights.size)
    }

    @Test fun `coming back to the screen reads again without dropping what is on it`() = runTest {
        source.sessions = listOf(session(1))
        val nights = nights()
        nights.setEnabled(true)
        nights.observe(weekStart, weekEnd).first { it.health == HealthRead.READY }
        source.sessions = listOf(session(1), session(0))
        nights.observe(weekStart, weekEnd).test {
            assertEquals(1, awaitItem().nights.size)
            assertEquals(2, awaitItem().nights.size)
            source.sessions = listOf(session(0))
            nights.refresh()
            assertEquals(1, expectMostRecentAfter { it.nights.size == 1 }.nights.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ---- when it does not work -----------------------------------------------------------------------------------

    @Test fun `whatever a read throws, own nights stay and the report says so`() = runTest {
        ownNights.value = listOf(own(1, 0))
        val nights = nights()
        nights.setEnabled(true)
        for (error in listOf(IOException(), IllegalStateException(), SecurityException(), NoSuchMethodError(), CancellationException("theirs"))) {
            source.fails = error
            val view = nights.observe(weekStart, weekEnd).first { it.health != HealthRead.READING }
            assertEquals(error.toString(), NightsView(ownNights.value, HealthRead.FAILED), view)
        }
        assertTrue("one failure does not switch it off", prefs.enabled.value)
    }

    @Test fun `a failed second read keeps what the first one found`() = runTest {
        source.sessions = listOf(session(1))
        val nights = nights()
        nights.setEnabled(true)
        nights.observe(weekStart, weekEnd).first { it.health == HealthRead.READY }
        source.fails = IOException()
        assertEquals(1, nights.observe(weekStart, weekEnd).first { it.health == HealthRead.FAILED }.nights.size)
    }

    @Test fun `a read that never answers ends as a failed one`() = runTest {
        ownNights.value = listOf(own(1, 0))
        source.gate = CompletableDeferred()
        val nights = nights()
        nights.setEnabled(true)
        nights.observe(weekStart, weekEnd).test {
            assertEquals(HealthRead.READING, awaitItem().health)
            advanceTimeBy(SleepNights.TIMEOUT_MS + 1)
            assertEquals(NightsView(ownNights.value, HealthRead.FAILED), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `pages that never end are given up`() = runTest {
        val endless = object : HealthSleepSource by source {
            var pages = 0
            override suspend fun read(fromMs: Long, toMs: Long, page: String?) = HealthPage(listOf(session(1)), (++pages).toString())
        }
        prefs.setEnabled(true)
        val nights = SleepNights(repo, endless, prefs, time, StandardTestDispatcher(testScheduler))
        assertEquals(1, nights.observe(weekStart, weekEnd).first { it.health == HealthRead.READY }.nights.size)
        assertTrue(endless.pages <= SleepNights.MAX_PAGES)
    }

    // ---- permission ----------------------------------------------------------------------------------------------

    @Test fun `permission taken back later - nothing is read, the nights go, and the row says why`() = runTest {
        ownNights.value = listOf(own(1, 0))
        source.sessions = listOf(session(1))
        val nights = nights()
        nights.setEnabled(true)
        nights.observe(weekStart, weekEnd).test {
            assertEquals(2, expectMostRecentAfter { it.health == HealthRead.READY }.nights.size)
            assertEquals(HealthLink.ON, nights.link.first())
            val reads = source.reads
            source.allowed = false
            nights.refresh()
            assertEquals(ownNights.value, expectMostRecentAfter { it.health == HealthRead.NOT_ALLOWED }.nights)
            assertEquals(reads, source.reads)
            assertEquals(HealthLink.NOT_ALLOWED, nights.link.first())
            assertEquals("a later grant shares other days", 0L, prefs.allowedAt)
            source.allowed = true
            nights.refresh()
            assertEquals(2, expectMostRecentAfter { it.health == HealthRead.READY }.nights.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `the row - no Health Connect, one that is too old, off, on`() = runTest {
        val nights = nights()
        source.available = HealthAvailability.UNAVAILABLE
        assertEquals(HealthLink.HIDDEN, nights.link.first())
        assertFalse(nights.canRead())
        source.available = HealthAvailability.UPDATE_NEEDED
        assertEquals(HealthLink.UPDATE_NEEDED, nights.link.first())
        source.available = HealthAvailability.AVAILABLE
        assertEquals(HealthLink.OFF, nights.link.first())
        nights.setEnabled(true)
        assertEquals(HealthLink.ON, nights.link.first())
        assertTrue(nights.canRead())
    }

    @Test fun `Health Connect gone from the phone leaves the own nights`() = runTest {
        ownNights.value = listOf(own(1, 0))
        source.available = HealthAvailability.UNAVAILABLE
        val nights = nights()
        nights.setEnabled(true)
        val view = nights.observe(weekStart, weekEnd).first { it.health != HealthRead.READING }
        assertEquals(NightsView(ownNights.value, HealthRead.UNAVAILABLE), view)
        assertFalse(view.usesHealth)
        assertEquals(0, source.reads)
    }

    @Test fun `weeks from before the shared 30 days say so, this week does not`() = runTest {
        val nights = nights()
        nights.setEnabled(true)
        assertFalse(nights.observe(weekStart, weekEnd).first { it.health == HealthRead.READY }.beforeAccess)
        assertEquals(now, prefs.allowedAt)
        assertFalse(nights.observe(weekStart - 21 * day, weekEnd - 21 * day).first { it.health == HealthRead.READY }.beforeAccess)
        assertTrue(nights.observe(weekStart - 28 * day, weekEnd - 28 * day).first { it.health == HealthRead.READY }.beforeAccess)
    }

    // ---- a single night ------------------------------------------------------------------------------------------

    @Test fun `the detail of another app's night, also after the app was restarted`() = runTest {
        source.sessions = listOf(session(1), session(2))
        prefs.setEnabled(true)
        val detail = nights().detail(-session(1).endMs)!!
        assertEquals(session(1).endMs, detail.night.endedAt)
        assertEquals("Fitbit", detail.night.health!!.label)
        assertNull(detail.tracked)
        assertNull(nights().detail(-session(1).endMs - 1))
    }

    @Test fun `the detail of a night both have keeps this phone's session, and deleting removes only that`() = runTest {
        ownNights.value = listOf(own(1, 0), own(2, 1))
        source.sessions = listOf(session(0))
        val nights = nights()
        nights.setEnabled(true)
        val detail = nights.detail(1)!!
        assertEquals(session(0).startMs, detail.night.startedAt)
        assertEquals(own(1, 0), detail.tracked)
        assertEquals("a night only this phone has", own(2, 1), nights.detail(2)!!.night)
        nights.delete(detail.night)
        coVerify(exactly = 1) { repo.deleteNight(1) }
        coVerify(exactly = 0) { repo.deleteNight(2) }
        assertNull(nights.detail(1))
        assertEquals("the other app's night is still there", session(0).endMs, nights.observeLast().first { it?.health != null }!!.endedAt)
    }

    @Test fun `the switch survives a restart of the app`() = runTest {
        nights().setEnabled(true)
        assertTrue(HealthSleepPrefs(store).enabled.value)
    }
}
