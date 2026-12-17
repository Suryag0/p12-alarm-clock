package com.riyadm.wakenudge.engine.sleeptrack

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.data.sleep.SleepRepository
import com.riyadm.wakenudge.domain.sleep.SessionEnd
import com.riyadm.wakenudge.engine.RingSessionStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A night needs its row in `sleep.db` before anything can be stored. When the row cannot be created (storage full, the
 * database will not open), tracking must not go on with the screen saying it is on: nothing would be saved, the microphone
 * would stay open and the 16-hour limit was never reached.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SleepTrackerSessionRowTest {
    private val sensor = mockk<Sensor> { every { isWakeUpSensor } returns true }
    private val sensors = mockk<SensorManager>(relaxed = true) {
        every { getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true) } returns sensor
        every { registerListener(any<SensorEventListener>(), any<Sensor>(), any<Int>(), any<Int>(), any<Handler>()) } returns true
    }
    private val context = mockk<Context>(relaxed = true) {
        every { getSystemService(SensorManager::class.java) } returns sensors
    }
    private val repo = mockk<SleepRepository>(relaxed = true)
    private val time = object : TimeSource {
        override fun nowMillis() = 1_764_565_200_000L
        override fun zone(): ZoneId = ZoneId.of("UTC")
    }

    private class Host : TrackHost {
        @Volatile var stopped = false
        override fun dropMicrophone() = Unit
        override fun showStatus(status: TrackStatus.Running) = Unit
        override fun stopHost() { stopped = true }
    }

    private val host = Host()
    private val tracker = SleepTracker(context, repo, mockk(relaxed = true), RingSessionStore(), mockk(relaxed = true), time, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() {
        tracker.stop(SessionEnd.USER)
        Dispatchers.resetMain()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < deadline)
            Thread.sleep(20)
        }
    }

    @Test fun `a night that cannot be stored stops itself and says so`() {
        coEvery { repo.startSession(any(), any()) } throws IllegalStateException("database or disk is full")

        assertTrue(tracker.start(host, withMic = false))
        await("tracking to stop") { host.stopped }

        assertEquals(TrackNotice.NOT_SAVED, tracker.notice.value)
        assertEquals(TrackStatus.Idle, tracker.status.value)
        assertFalse(tracker.isActive)
        verify { sensors.unregisterListener(any<SensorEventListener>()) }
        coVerify(exactly = 0) { repo.appendEpochs(any(), any()) }
        coVerify(exactly = 0) { repo.endSession(any(), any(), any()) }
    }

    @Test fun `a night whose row was created keeps running until it is ended`() {
        coEvery { repo.startSession(any(), any()) } returns 5L

        assertTrue(tracker.start(host, withMic = false))
        // Longer than the failed start above takes to stop.
        Thread.sleep(1_200)
        assertTrue(tracker.isActive)
        assertFalse(host.stopped)
        assertNull(tracker.notice.value)

        tracker.stop(SessionEnd.USER)
        await("the night to end") { host.stopped }
        coVerify(exactly = 1) { repo.endSession(5L, any(), SessionEnd.USER) }
        assertEquals(TrackStatus.Idle, tracker.status.value)
    }
}
