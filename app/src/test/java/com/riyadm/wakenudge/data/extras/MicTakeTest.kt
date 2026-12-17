package com.riyadm.wakenudge.data.extras

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A take from the microphone listens only between its start and its stop, however the two fall. */
class MicTakeTest {
    /** A microphone that hears a steady tone, and nothing once it is stopped. */
    private class FakeMic(override val sampleRate: Int = 16_000) : Mic {
        val reads = AtomicInteger()
        @Volatile var stopped = false
        @Volatile var released = false
        /** Lets a test act between two reads. */
        @Volatile var onRead: (Int) -> Unit = {}

        override fun read(into: ShortArray, count: Int): Int {
            if (stopped || released) return 0
            onRead(reads.incrementAndGet())
            into.fill(8_000, 0, count)
            return count
        }

        override fun stop() { stopped = true }
        override fun release() { released = true }
    }

    @Test fun `a take records from open until stop, then lets the microphone go`() {
        val mic = FakeMic()
        val take = MicTake(MicSource { mic })
        mic.onRead = { if (it == 10) take.stop() }
        assertTrue(take.open())
        val pcm = take.record { _, _ -> }
        assertEquals("ten frames of a twentieth of a second", 10 * 800, pcm.size)
        assertEquals(16_000, take.sampleRate)
        assertTrue(mic.released)
    }

    @Test fun `a take stopped while the microphone was still opening never listens`() {
        // The sheet closed, the app left the screen or an alarm began in the moment the microphone takes to open: the stop
        // found nothing to stop, the open went through, and the microphone stayed on for the full thirty seconds.
        val mic = FakeMic()
        val opening = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val take = MicTake(MicSource { opening.countDown(); goOn.await(); mic })
        var pcm: ShortArray? = null
        val worker = thread { if (take.open()) pcm = take.record { _, _ -> } }
        assertTrue(opening.await(5, TimeUnit.SECONDS))
        take.stop()
        goOn.countDown()
        worker.join(10_000)
        assertFalse(worker.isAlive)
        assertEquals("it listened after it was stopped", 0, mic.reads.get())
        assertEquals(0, pcm?.size ?: 0)
        assertTrue("the microphone that had opened was let go", mic.released)
    }

    @Test fun `a take stopped before it opens does not open the microphone at all`() {
        val opens = AtomicInteger()
        val mic = FakeMic()
        val take = MicTake(MicSource { opens.incrementAndGet(); mic })
        take.stop()
        // Not a refusal by the phone: the take is simply empty, which the caller judges as too short.
        assertTrue(take.open())
        assertEquals(0, take.record { _, _ -> }.size)
        assertEquals(0, opens.get())
        assertEquals(0, mic.reads.get())
    }

    @Test fun `a refused microphone is reported and stop stays harmless`() {
        val take = MicTake(MicSource { null })
        assertFalse(take.open())
        assertEquals(0, take.record { _, _ -> }.size)
        take.stop()
        take.stop()
    }

    @Test fun `a take ends by itself at the longest length`() {
        val mic = FakeMic(sampleRate = 8_000)
        val take = MicTake(MicSource { mic })
        assertTrue(take.open())
        val pcm = take.record { _, _ -> }
        assertEquals(com.riyadm.wakenudge.domain.extras.RecordedSoundRules.maxSamples(8_000), pcm.size)
        assertTrue(mic.released)
    }
}
