package com.riyadm.wakenudge.engine.audio

import com.riyadm.wakenudge.domain.model.VolumeSettings
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/** Result of [VolumePlanner.plan]. All values are advisory inputs to the audio engine. */
data class VolumePlan(
    /** Alarm-stream index to set, or null to leave the system volume alone. */
    val streamIndex: Int?,
    /** LoudnessEnhancer gain in millibels (0 = effect not needed). */
    val enhancerMillibels: Int,
    /** True when hearing-safety limits reduced what the user asked for. */
    val cappedForHearing: Boolean,
)

/**
 * Pure policy for how loud an alarm may be. Keeping it free of Android types makes the safety rules unit-testable:
 * hearing protection on headphones always wins over Extra Loud and escalation.
 */
object VolumePlanner {
    const val MAX_ENHANCER_MB = 900
    private const val EXTRA_LOUD_TARGET_LUFS = -10.0
    private const val ESCALATION_BOOST_MB = 300
    private const val CUSTOM_AUDIO_FALLBACK_BOOST_MB = 600

    /**
     * What the Extra Loud slider's 100 % means even for a tone that is already loud, so the control always does
     * something audible. Quieter tones get more, up to [MAX_ENHANCER_MB].
     */
    private const val MIN_FULL_BOOST_MB = 300

    /** Never let an alarm stay silent just because the alarm stream was muted. */
    const val MIN_AUDIBLE_PERCENT = 60

    fun plan(
        volume: VolumeSettings,
        streamMax: Int,
        currentStreamIndex: Int,
        headsetRoute: Boolean,
        hearingCapEnabled: Boolean,
        capPercent: Int,
        escalated: Boolean,
        /** Loudness of the sound being played if known (bundled tones), null for unknown custom audio. */
        sourceLufs: Double?,
    ): VolumePlan {
        val wantsMax = volume.useMaxSystemVolume || (escalated && volume.escalateWhenIgnored)
        var percent = when {
            wantsMax -> 100
            volume.level > 0 -> volume.level.coerceIn(1, 100)
            // "Use system volume": respect it, but never ring into a muted stream.
            currentStreamIndex <= 0 -> MIN_AUDIBLE_PERCENT
            else -> 0
        }

        var capped = false
        val limit = capPercent.coerceIn(10, 100)
        if (headsetRoute && hearingCapEnabled && percent > limit) {
            percent = limit
            capped = true
        }
        if (headsetRoute && hearingCapEnabled && percent == 0 && currentStreamIndex > percentToIndex(limit, streamMax)) {
            percent = limit
            capped = true
        }

        var boost = 0
        if (!(headsetRoute && hearingCapEnabled)) {
            val strength = volume.extraLoudStrength
            if (strength > 0) {
                // The full boost brings the tone up to the target loudness; the slider takes a proportion of it.
                val full = sourceLufs?.let { dbToMillibels((EXTRA_LOUD_TARGET_LUFS - it).coerceAtLeast(0.0)).coerceIn(MIN_FULL_BOOST_MB, MAX_ENHANCER_MB) }
                    ?: CUSTOM_AUDIO_FALLBACK_BOOST_MB
                boost += (full * strength / 100.0).roundToInt()
            }
            if (escalated && volume.escalateWhenIgnored) boost += ESCALATION_BOOST_MB
        }
        return VolumePlan(
            streamIndex = if (percent == 0) null else percentToIndex(percent, streamMax),
            enhancerMillibels = boost.coerceIn(0, MAX_ENHANCER_MB),
            cappedForHearing = capped,
        )
    }

    /**
     * The lowest alarm-stream index the alarm allows while it rings, or null when it has no floor: [floorPercent] of the
     * stream, or all of it with [VolumeSettings.useMaxSystemVolume]. On a headset with hearing protection the cap wins, so
     * the floor never pushes sound into someone's ears past it.
     */
    fun floorIndex(
        volume: VolumeSettings,
        floorPercent: Int,
        streamMax: Int,
        headsetRoute: Boolean,
        hearingCapEnabled: Boolean,
        capPercent: Int,
    ): Int? {
        var percent = if (volume.useMaxSystemVolume) 100 else floorPercent.coerceIn(0, 100)
        if (percent <= 0 || streamMax <= 0) return null
        if (headsetRoute && hearingCapEnabled) percent = minOf(percent, capPercent.coerceIn(10, 100))
        return percentToIndex(percent, streamMax)
    }

    /**
     * Where the alarm stream goes when an escalated ring is calmed and [plan] has no level to give ("use system volume"
     * leaves the stream alone, but escalation did not: it raised it to the top). It goes back to what a ring that was
     * never escalated would have on this route: [originalIndex], the level the route had before the ring touched it, or
     * what [plan] makes of that level (an audible one for a muted phone, the hearing cap on a headset), and never under
     * [floorIndex], which the ring holds anyway. Never silence. Null when there is nothing to undo: nothing was saved for
     * the route, or the alarm does not get louder when ignored.
     */
    fun calmedIndex(
        volume: VolumeSettings,
        streamMax: Int,
        originalIndex: Int?,
        floorIndex: Int?,
        headsetRoute: Boolean,
        hearingCapEnabled: Boolean,
        capPercent: Int,
    ): Int? {
        if (originalIndex == null || !volume.escalateWhenIgnored || streamMax <= 0) return null
        val planned = plan(volume, streamMax, originalIndex, headsetRoute, hearingCapEnabled, capPercent, escalated = false, sourceLufs = null).streamIndex
        return maxOf(planned ?: originalIndex, floorIndex ?: 0).coerceIn(1, streamMax)
    }

    /**
     * The level to put back at the end for a route first used in the middle of a ring (headphones plugged in, or pulled).
     * [liveIndex] is what the alarm stream reports on the new route. If that is exactly what the ring itself last set
     * ([lastSetIndex]), the level did not change with the route: it is the ring's own level, not the user's, and what was
     * saved for the route before ([otherRouteOriginal]) is the level to go back to. A route that brings a level of its
     * own keeps that. Taking the ring's level for the user's left the alarm volume at the ring's level for good.
     */
    fun originalForNewRoute(liveIndex: Int, lastSetIndex: Int?, otherRouteOriginal: Int?): Int =
        if (otherRouteOriginal != null && lastSetIndex != null && liveIndex == lastSetIndex) otherRouteOriginal else liveIndex

    fun percentToIndex(percent: Int, streamMax: Int): Int =
        ceil(streamMax * percent.coerceIn(0, 100) / 100.0).roundToInt().coerceIn(1, streamMax.coerceAtLeast(1))

    private fun dbToMillibels(db: Double) = (db * 100).roundToInt()

    /**
     * Software gain (0..1) of the volume ramp after [elapsedMs]. Growth is geometric, i.e. linear in decibels, which
     * is how loudness is perceived: the first seconds are gentle and the last ones do not jump.
     */
    fun rampGain(elapsedMs: Long, rampSeconds: Int, startPercent: Int): Float {
        if (rampSeconds <= 0) return 1f
        val start = (startPercent.coerceIn(1, 100) / 100f).coerceAtLeast(0.02f)
        val fraction = (elapsedMs / (rampSeconds * 1000f)).coerceIn(0f, 1f)
        return start.toDouble().pow((1f - fraction).toDouble()).toFloat()
    }
}
