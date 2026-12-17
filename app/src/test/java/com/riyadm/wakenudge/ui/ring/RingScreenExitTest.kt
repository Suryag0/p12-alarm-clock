package com.riyadm.wakenudge.ui.ring

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RingSessionStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the ring screen closes, and when it must stay: another ring may start the moment the one on screen ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class RingScreenExitTest {
    private fun ring(id: Long, kind: RingKind = RingKind.PRIMARY) = RingSession(
        alarm = Alarm(id = id), kind = kind, phase = RingPhase.RINGING, eventId = id * 10, scheduledAt = 0, startedAt = 0,
        timerId = if (kind == RingKind.TIMER) 3 else 0,
    )

    private class Rig(scope: TestScope) {
        val store = RingSessionStore()
        val onScreen = mutableListOf<Long>()
        val youreUp = mutableListOf<Boolean?>()
        val opened = mutableListOf<Pair<Long, String>>()
        var closes = 0
        val exit = RingScreenExit(
            store.session,
            onRing = { onScreen += it.alarm.id },
            showYoureUp = { youreUp += it },
            openApp = { id, app -> opened += id to app },
            close = { closes++ },
        )

        init {
            scope.backgroundScope.launch { exit.run() }
        }

        /** Whether "You're up" is on screen now. */
        val youreUpShown: Boolean get() = youreUp.lastOrNull() != null
    }

    @Test fun `a dismissal from the screen shows You're up, then opens the alarm's app and closes`() = runTest {
        val rig = Rig(this)
        val a = ring(1)
        rig.store.set(a)
        runCurrent()
        rig.exit.expect(a, youreUp = true, app = 1L to "org.example.news")
        rig.store.set(null)
        runCurrent()
        assertEquals(listOf<Boolean?>(true), rig.youreUp)
        assertEquals("not before the moment is over", 0, rig.closes)
        advanceTimeBy(RingScreenExit.YOURE_UP_MS + 1)
        assertEquals(listOf(1L to "org.example.news"), rig.opened)
        assertEquals(1, rig.closes)
    }

    @Test fun `a ring that ends any other way closes the screen at once and opens nothing`() = runTest {
        val rig = Rig(this)
        rig.store.set(ring(1))
        runCurrent()
        rig.store.set(null)
        runCurrent()
        assertEquals(1, rig.closes)
        assertEquals(emptyList<Boolean?>(), rig.youreUp)
        assertEquals(emptyList<Pair<Long, String>>(), rig.opened)
    }

    @Test fun `a screen that has shown no ring yet is not closed from here`() = runTest {
        val rig = Rig(this)
        runCurrent()
        advanceTimeBy(10_000)
        assertEquals(0, rig.closes)
    }

    @Test fun `a queued ring that starts during You're up keeps the screen`() = runTest {
        // It used to close 1.8 s after the dismissal whatever had started since: the second alarm rang on with its screen
        // gone, and on a locked phone nothing brought it back.
        val rig = Rig(this)
        val a = ring(1)
        rig.store.set(a)
        runCurrent()
        rig.exit.expect(a, youreUp = true, app = 1L to "org.example.news")
        rig.store.set(null)
        advanceTimeBy(500)
        rig.store.set(ring(2))
        advanceTimeBy(60_000)
        assertEquals("the screen of the second ring was closed", 0, rig.closes)
        assertEquals("You're up is gone", false, rig.youreUpShown)
        assertEquals("the first alarm's app is not opened over the second", emptyList<Pair<Long, String>>(), rig.opened)
        assertEquals(2L, rig.onScreen.last())

        // And when the second ring ends on its own, nothing of the first is left: no message, no app, the screen goes.
        rig.store.set(null)
        runCurrent()
        assertEquals(1, rig.closes)
        assertEquals(false, rig.youreUpShown)
        assertEquals(emptyList<Pair<Long, String>>(), rig.opened)
    }

    @Test fun `a ring that begins in the very instant the moment ends still keeps the screen`() = runTest {
        val rig = Rig(this)
        val a = ring(1)
        rig.store.set(a)
        runCurrent()
        rig.exit.expect(a, youreUp = false, app = null)
        rig.store.set(null)
        runCurrent()
        advanceTimeBy(RingScreenExit.YOURE_UP_MS)
        rig.store.set(ring(2, RingKind.TIMER))
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(0, rig.closes)
        assertEquals(false, rig.youreUpShown)
    }

    @Test fun `what was noted for one ring is not used for the next, even when the gap between them was never seen`() = runTest {
        val rig = Rig(this)
        val a = ring(1)
        rig.store.set(a)
        runCurrent()
        rig.exit.expect(a, youreUp = true, app = 1L to "org.example.news")
        // The first ring ends and the queued one begins before this screen gets to look.
        rig.store.set(null)
        rig.store.set(ring(2))
        runCurrent()
        assertEquals(0, rig.closes)
        // The second ring times out.
        rig.store.set(null)
        advanceTimeBy(60_000)
        assertEquals(1, rig.closes)
        assertEquals("no You're up for a ring nobody dismissed", emptyList<Boolean?>(), rig.youreUp.filterNotNull())
        assertEquals(emptyList<Pair<Long, String>>(), rig.opened)
    }

    @Test fun `a refused dismissal leaves nothing behind`() = runTest {
        val rig = Rig(this)
        val a = ring(1)
        rig.store.set(a)
        runCurrent()
        rig.exit.expect(a, youreUp = true, app = 1L to "org.example.news")
        rig.exit.refused()
        rig.store.set(null)
        runCurrent()
        assertEquals(1, rig.closes)
        assertEquals(emptyList<Boolean?>(), rig.youreUp.filterNotNull())
        assertEquals(emptyList<Pair<Long, String>>(), rig.opened)
    }

    @Test fun `a dismissal by a key opens the app without the message`() = runTest {
        val rig = Rig(this)
        val a = ring(1)
        rig.store.set(a)
        runCurrent()
        rig.exit.expect(a, youreUp = null, app = 1L to "org.example.news")
        rig.store.set(null)
        runCurrent()
        assertEquals(listOf(1L to "org.example.news"), rig.opened)
        assertEquals(1, rig.closes)
        assertEquals(emptyList<Boolean?>(), rig.youreUp.filterNotNull())
    }
}
