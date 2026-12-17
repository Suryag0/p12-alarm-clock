package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.domain.model.SoundMode
import com.riyadm.wakenudge.domain.model.SoundSettings
import com.riyadm.wakenudge.domain.model.SoundSource
import com.riyadm.wakenudge.domain.model.VibrationPattern
import com.riyadm.wakenudge.domain.model.VibrationSettings
import com.riyadm.wakenudge.domain.model.VolumeSettings
import com.riyadm.wakenudge.engine.audio.BundledTones
import com.riyadm.wakenudge.engine.audio.SoundResolver
import com.riyadm.wakenudge.engine.audio.VibrationPatterns
import com.riyadm.wakenudge.engine.audio.VolumePlanner
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumePlannerTest {
    private fun plan(
        v: VolumeSettings = VolumeSettings(),
        max: Int = 7,
        current: Int = 3,
        headset: Boolean = false,
        cap: Boolean = true,
        capPercent: Int = 60,
        escalated: Boolean = false,
        lufs: Double? = -16.0,
    ) = VolumePlanner.plan(v, max, current, headset, cap, capPercent, escalated, lufs)

    @Test fun `level maps to a stream index rounded up and never to zero`() {
        assertEquals(6, plan(VolumeSettings(level = 80)).streamIndex)
        assertEquals(1, plan(VolumeSettings(level = 1)).streamIndex)
        assertEquals(7, plan(VolumeSettings(level = 100)).streamIndex)
    }

    @Test fun `system volume mode leaves the stream alone unless it is muted`() {
        assertNull(plan(VolumeSettings(level = 0), current = 4).streamIndex)
        // Muted alarm stream: never ring silently.
        assertEquals(VolumePlanner.percentToIndex(VolumePlanner.MIN_AUDIBLE_PERCENT, 7), plan(VolumeSettings(level = 0), current = 0).streamIndex)
    }

    @Test fun `max system volume option raises to the top`() {
        assertEquals(7, plan(VolumeSettings(level = 30, useMaxSystemVolume = true)).streamIndex)
    }

    @Test fun `escalation raises to max only when the alarm allows it`() {
        assertEquals(7, plan(VolumeSettings(level = 50, escalateWhenIgnored = true), escalated = true).streamIndex)
        assertEquals(4, plan(VolumeSettings(level = 50, escalateWhenIgnored = false), escalated = true).streamIndex)
    }

    @Test fun `headphones are capped even for max volume and extra loud`() {
        val p = plan(VolumeSettings(level = 100, useMaxSystemVolume = true, extraLoud = true), headset = true, escalated = true)
        assertEquals(VolumePlanner.percentToIndex(60, 7), p.streamIndex)
        assertEquals(0, p.enhancerMillibels)
        assertTrue(p.cappedForHearing)
    }

    @Test fun `hearing cap can be switched off by the user`() {
        val p = plan(VolumeSettings(level = 100), headset = true, cap = false)
        assertEquals(7, p.streamIndex)
        assertFalse(p.cappedForHearing)
    }

    @Test fun `phone speaker is never capped`() {
        assertFalse(plan(VolumeSettings(level = 100), headset = false).cappedForHearing)
    }

    @Test fun `extra loud boosts quiet bundled tones towards the target but never past the ceiling`() {
        // -16 LUFS tone -> +6 dB to reach -10 LUFS.
        assertEquals(600, plan(VolumeSettings(extraLoud = true), lufs = -16.0).enhancerMillibels)
        // An already loud tone still gets a modest, audible boost at 100 %.
        assertEquals(300, plan(VolumeSettings(extraLoud = true), lufs = -9.0).enhancerMillibels)
        // Unknown custom audio uses the conservative fixed boost.
        assertEquals(600, plan(VolumeSettings(extraLoud = true), lufs = null).enhancerMillibels)
        assertTrue(plan(VolumeSettings(extraLoud = true), lufs = -30.0, escalated = true).enhancerMillibels <= VolumePlanner.MAX_ENHANCER_MB)
    }

    @Test fun `extra loud strength scales the boost proportionally`() {
        fun boost(percent: Int, lufs: Double? = -16.0) = plan(VolumeSettings(extraLoud = true, extraLoudPercent = percent), lufs = lufs).enhancerMillibels
        assertEquals(600, boost(100))
        assertEquals(300, boost(50))
        assertEquals(60, boost(10))
        assertEquals(0, plan(VolumeSettings(extraLoud = false, extraLoudPercent = 100)).enhancerMillibels)
        // Unknown custom audio scales its fixed boost too.
        assertEquals(300, boost(50, lufs = null))
        // Never decreasing as the slider moves up, never above the ceiling.
        var last = -1
        for (p in 1..100) {
            val b = boost(p, lufs = -30.0)
            assertTrue("boost must not shrink as strength grows (at $p)", b >= last)
            assertTrue(b <= VolumePlanner.MAX_ENHANCER_MB)
            last = b
        }
    }

    @Test fun `the strength an alarm gets is zero when off and clamped when on`() {
        assertEquals(0, VolumeSettings(extraLoud = false, extraLoudPercent = 80).extraLoudStrength)
        assertEquals(100, VolumeSettings(extraLoud = true, extraLoudPercent = 100).extraLoudStrength)
        assertEquals(100, VolumeSettings(extraLoud = true, extraLoudPercent = 500).extraLoudStrength)
        assertEquals(1, VolumeSettings(extraLoud = true, extraLoudPercent = -9).extraLoudStrength)
    }

    @Test fun `extra loud stays off on headphones whatever the strength`() {
        val p = plan(VolumeSettings(level = 100, extraLoud = true, extraLoudPercent = 100), headset = true, cap = true)
        assertEquals(0, p.enhancerMillibels)
    }

    @Test fun `no boost without extra loud or escalation`() {
        assertEquals(0, plan(VolumeSettings(extraLoud = false)).enhancerMillibels)
    }

    @Test fun `ramp starts quiet, ends at full and rises monotonically`() {
        assertEquals(1f, VolumePlanner.rampGain(0, 0, 10), 0f)
        assertEquals(0.1f, VolumePlanner.rampGain(0, 60, 10), 0.001f)
        assertEquals(1f, VolumePlanner.rampGain(60_000, 60, 10), 0.001f)
        assertEquals(1f, VolumePlanner.rampGain(10 * 60_000, 60, 10), 0f)
        val samples = (0..60).map { VolumePlanner.rampGain(it * 1000L, 60, 10) }
        assertEquals(samples.sorted(), samples)
        // Geometric growth: halfway in time is the geometric mean of start and end (linear in dB).
        assertEquals(Math.sqrt(0.1).toFloat(), VolumePlanner.rampGain(30_000, 60, 10), 0.001f)
    }
}

class SoundResolverTest {
    @Test fun `single bundled tone resolves to itself and unknown ids fall back to the default`() {
        assertEquals("bell", SoundResolver.resolve(SoundSettings(bundledId = "bell")).bundledId)
        assertEquals(SoundSettings.DEFAULT_TONE_ID, SoundResolver.resolve(SoundSettings(bundledId = "nonexistent")).bundledId)
    }

    @Test fun `custom source without a uri falls back to a bundled tone`() {
        val r = SoundResolver.resolve(SoundSettings(source = SoundSource.CUSTOM, uri = null))
        assertTrue(r.isBundled)
    }

    @Test fun `system and custom uris loop`() {
        val r = SoundResolver.resolve(SoundSettings(source = SoundSource.SYSTEM, uri = "content://media/internal/audio/media/1"))
        assertEquals("content://media/internal/audio/media/1", r.uri)
        assertTrue(r.loop)
    }

    @Test fun `random bundled honours the pool and eventually uses every member`() {
        val pool = setOf("bell", "chime", "pulse")
        val s = SoundSettings(mode = SoundMode.RANDOM_BUNDLED, randomPool = pool)
        val rnd = Random(42)
        val seen = (1..200).map { SoundResolver.resolve(s, rnd).bundledId!! }.toSet()
        assertEquals(pool, seen)
    }

    @Test fun `empty random pool means every bundled tone`() {
        val s = SoundSettings(mode = SoundMode.RANDOM_BUNDLED)
        val rnd = Random(1)
        val seen = (1..500).map { SoundResolver.resolve(s, rnd).bundledId!! }.toSet()
        assertEquals(BundledTones.all.map { it.id }.toSet(), seen)
    }

    @Test fun `random custom picks from the playlist and chains without immediate repeats`() {
        val playlist = listOf("content://a", "content://b", "content://c")
        val s = SoundSettings(mode = SoundMode.RANDOM_CUSTOM, playlist = playlist)
        val rnd = Random(7)
        repeat(50) {
            val first = SoundResolver.resolve(s, rnd)
            assertTrue(first.uri in playlist)
            assertFalse(first.loop) // songs play through, then chain
            val next = SoundResolver.nextFromPlaylist(s, first.uri, rnd)!!
            assertNotEquals(first.uri, next.uri)
        }
    }

    @Test fun `a single-track playlist loops`() {
        val s = SoundSettings(mode = SoundMode.RANDOM_CUSTOM, playlist = listOf("content://only"))
        assertTrue(SoundResolver.resolve(s).loop)
        assertEquals("content://only", SoundResolver.nextFromPlaylist(s, "content://only")?.uri)
    }

    @Test fun `empty custom playlist falls back instead of staying silent`() {
        assertTrue(SoundResolver.resolve(SoundSettings(mode = SoundMode.RANDOM_CUSTOM)).isBundled)
        assertNull(SoundResolver.nextFromPlaylist(SoundSettings(mode = SoundMode.RANDOM_CUSTOM), null))
    }

    @Test fun `every selectable bundled tone has loudness metadata in a sane range`() {
        BundledTones.all.forEach { assertTrue("${it.id} ${it.lufs}", it.lufs in -20.0..-9.0) }
        assertNotNull(BundledTones.byId("siren"))
        assertEquals(20, BundledTones.all.map { it.id }.toSet().size)
    }
}

class VibrationPatternsTest {
    @Test fun `every preset yields aligned arrays with at least one vibrating step`() {
        VibrationPattern.entries.forEach { p ->
            val w = VibrationPatterns.waveform(VibrationSettings(pattern = p, customTimings = listOf(0, 300, 200, 300)), false)
            assertEquals(p.name, w.timings.size, w.amplitudes.size)
            assertTrue(p.name, w.amplitudes.any { it > 0 })
            assertTrue(p.name, w.timings.all { it >= 0 })
            assertTrue(p.name, w.amplitudes.all { it in 0..255 })
        }
    }

    @Test fun `strength scales the amplitude`() {
        val full = VibrationPatterns.waveform(VibrationSettings(pattern = VibrationPattern.CLASSIC, strength = 100), false)
        val half = VibrationPatterns.waveform(VibrationSettings(pattern = VibrationPattern.CLASSIC, strength = 50), false)
        assertEquals(255, full.amplitudes.max())
        assertEquals(128, half.amplitudes.max())
    }

    @Test fun `an intensified alarm always vibrates at full strength with shorter pauses`() {
        val s = VibrationSettings(pattern = VibrationPattern.PULSE, strength = 30)
        val normal = VibrationPatterns.waveform(s, false)
        val intense = VibrationPatterns.waveform(s, true)
        assertEquals(255, intense.amplitudes.max())
        assertTrue(intense.timings.sum() < normal.timings.sum())
    }

    @Test fun `custom patterns are sanitised`() {
        val empty = VibrationPatterns.waveform(VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = emptyList()), false)
        assertTrue(empty.amplitudes.any { it > 0 })
        val huge = VibrationPatterns.waveform(VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = listOf(0, 99_999, 0, 5)), false)
        assertTrue(huge.timings.all { it <= VibrationPatterns.MAX_STEP_MS })
        val long = VibrationPatterns.waveform(VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = List(200) { 100L }), false)
        assertTrue(long.timings.size <= VibrationPatterns.MAX_CUSTOM_STEPS + 1)
    }
}

/** The volume lock: the stream is held at the alarm's floor, and on headphones the hearing cap always wins. */
class VolumeFloorTest {
    private fun floor(v: VolumeSettings = VolumeSettings(), percent: Int, headset: Boolean = false, cap: Boolean = true, capPercent: Int = 60, max: Int = 7) =
        VolumePlanner.floorIndex(v, percent, max, headset, cap, capPercent)

    @Test fun `no floor means nothing is held`() {
        assertNull(floor(percent = 0))
        assertNull(floor(percent = -5))
        assertNull(floor(percent = 50, max = 0))
    }

    @Test fun `Normal holds half the stream, Hard all of it`() {
        assertEquals(4, floor(percent = 50))
        assertEquals(7, floor(percent = 100))
        assertEquals("max system volume is a floor of all of it", 7, floor(VolumeSettings(useMaxSystemVolume = true), percent = 0))
        assertEquals(7, floor(percent = 300))
    }

    @Test fun `on headphones the hearing cap wins over the floor`() {
        assertEquals(VolumePlanner.percentToIndex(60, 7), floor(percent = 100, headset = true))
        assertEquals(VolumePlanner.percentToIndex(60, 7), floor(VolumeSettings(useMaxSystemVolume = true), percent = 0, headset = true))
        assertEquals("a floor under the cap is kept", 3, floor(percent = 40, headset = true))
        assertEquals("without hearing protection the floor holds", 7, floor(percent = 100, headset = true, cap = false))
        assertEquals("the speaker is not capped", 7, floor(percent = 100, headset = false))
    }

    @Test fun `a floor and the plan never disagree about the cap`() {
        for (capPercent in 10..100 step 10) for (percent in 0..100 step 10) {
            val held = VolumePlanner.floorIndex(VolumeSettings(), percent, 15, true, true, capPercent) ?: continue
            assertTrue(held <= VolumePlanner.percentToIndex(capPercent, 15))
        }
    }
}

/** Putting the alarm volume back: when an escalated ring is calmed, and for a route that joined in the middle of a ring. */
class VolumeRestoreTest {
    private val system = VolumeSettings(level = 0, escalateWhenIgnored = true)

    private fun calmed(
        v: VolumeSettings = system,
        original: Int? = 3,
        floor: Int? = null,
        headset: Boolean = false,
        cap: Boolean = true,
        capPercent: Int = 60,
        max: Int = 7,
    ) = VolumePlanner.calmedIndex(v, max, original, floor, headset, cap, capPercent)

    @Test fun `on system volume a calmed alarm goes back to the level the phone had`() {
        // Escalation raised the stream to the top; the plan for a calm ring on system volume is "leave it alone", so it
        // used to stay at the top for the rest of the ring, a five-minute mission included.
        assertEquals(3, calmed(original = 3))
        assertEquals(1, calmed(original = 1))
        assertEquals("already at the top before the ring", 7, calmed(original = 7))
    }

    @Test fun `a calmed alarm never goes under its floor and never to silence`() {
        assertEquals("the floor the ring holds", 4, calmed(original = 2, floor = 4))
        assertEquals("above the floor stays the user's own", 6, calmed(original = 6, floor = 4))
        // A muted stream was raised to be audible when the ring began: that, not silence, is what it goes back to.
        assertEquals(VolumePlanner.percentToIndex(VolumePlanner.MIN_AUDIBLE_PERCENT, 7), calmed(original = 0))
        assertEquals(VolumePlanner.percentToIndex(VolumePlanner.MIN_AUDIBLE_PERCENT, 7), calmed(original = 0, floor = 2))
        for (original in 0..7) for (floor in listOf(null, 1, 4, 7)) {
            val index = calmed(original = original, floor = floor)!!
            assertTrue("$original with floor $floor gave $index", index >= 1 && index >= (floor ?: 0) && index <= 7)
        }
    }

    @Test fun `on headphones a calmed alarm goes back no higher than the hearing cap`() {
        val capIndex = VolumePlanner.percentToIndex(60, 7)
        assertEquals(3, calmed(original = 3, headset = true))
        assertEquals("the phone was louder than the cap allows", capIndex, calmed(original = 7, headset = true))
        assertEquals("without the cap it is the user's own level", 7, calmed(original = 7, headset = true, cap = false))
    }

    @Test fun `nothing is undone when escalation never touched the volume`() {
        assertNull("nothing was saved for this route", calmed(original = null))
        assertNull("the alarm does not get louder when ignored", calmed(v = VolumeSettings(level = 0, escalateWhenIgnored = false)))
    }

    @Test fun `a route that joins a ring whose level did not change with it inherits the level to put back`() {
        // Earbuds connect while the speaker rings at the top (the phone had 3): the alarm stream keeps reporting the
        // ring's own level, which used to be saved as the earbuds' "original" and put back at the end, for good.
        assertEquals(3, VolumePlanner.originalForNewRoute(liveIndex = 7, lastSetIndex = 7, otherRouteOriginal = 3))
        // The reverse: the ring began capped on earbuds, they are pulled, and the level is still the capped one.
        assertEquals(6, VolumePlanner.originalForNewRoute(liveIndex = 3, lastSetIndex = 3, otherRouteOriginal = 6))
    }

    @Test fun `a route that brings its own level keeps it`() {
        assertEquals("the level changed with the route", 2, VolumePlanner.originalForNewRoute(liveIndex = 2, lastSetIndex = 7, otherRouteOriginal = 3))
        assertEquals("the first route of a ring", 4, VolumePlanner.originalForNewRoute(liveIndex = 4, lastSetIndex = null, otherRouteOriginal = null))
        assertEquals("nothing was set yet", 4, VolumePlanner.originalForNewRoute(liveIndex = 4, lastSetIndex = null, otherRouteOriginal = 3))
        assertEquals("nothing saved for the other route", 7, VolumePlanner.originalForNewRoute(liveIndex = 7, lastSetIndex = 7, otherRouteOriginal = null))
    }
}
