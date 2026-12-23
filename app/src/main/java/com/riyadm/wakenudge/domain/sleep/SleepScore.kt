package com.riyadm.wakenudge.domain.sleep

import kotlin.math.roundToInt

/**
 * A night's sleep score, 0 to 100, from four things the tracker estimates. It is a summary to compare nights by, not a
 * medical measure, and the stages (deep, light, REM) are deliberately left out of it: they are the least certain part of
 * the estimate.
 *
 * | Part | Points | Full points | No points |
 * |---|---|---|---|
 * | Time asleep | 40 | 7 to 9 h | 4 h or less; above 9 h it loses 4 points an hour, down to 28 |
 * | Time to fall asleep | 15 | 20 min or less | 60 min or more |
 * | Awake after falling asleep | 20 | 20 min or less | 90 min or more |
 * | Time in bed spent asleep | 25 | nine tenths or more | six tenths or less |
 *
 * Between the ends each part changes in a straight line. A night gets no score when it has no estimate, is short (under
 * an hour) or no sleep was found in it.
 *
 * A night read from Health Connect may have no data for some parts ([NightSummary.notRecorded]). Those are left out, not
 * counted as zero or as full points, and the points of the others are scaled to 100. The app's own nights have every part.
 */
object SleepScore {
    const val MAX = 100

    enum class Part(val max: Int) { ASLEEP(40), LATENCY(15), AWAKE(20), EFFICIENCY(25) }

    enum class Band { GREAT, GOOD, FAIR, POOR }

    /** [parts] holds the parts that have data, each with its own points (not scaled). */
    data class Score(val total: Int, val parts: Map<Part, Int>) {
        val band: Band get() = bandOf(total)
    }

    private const val HOUR = 60 * 60_000L
    private const val MINUTE = 60_000L

    fun of(summary: NightSummary): Score? {
        if (!summary.sleepFound || summary.short || summary.inBedMs <= 0) return null
        val asleepHours = summary.asleepMs.toDouble() / HOUR
        val asleep = when {
            asleepHours > 9.0 -> (Part.ASLEEP.max - 4 * (asleepHours - 9.0)).coerceAtLeast(28.0)
            else -> Part.ASLEEP.max * ramp(asleepHours, 4.0, 7.0)
        }
        val all = mapOf(
            Part.ASLEEP to asleep.roundToInt(),
            Part.LATENCY to (Part.LATENCY.max * (1 - ramp((summary.latencyMs ?: 0L).toDouble() / MINUTE, 20.0, 60.0))).roundToInt(),
            Part.AWAKE to (Part.AWAKE.max * (1 - ramp(summary.awakeAfterOnsetMs.toDouble() / MINUTE, 20.0, 90.0))).roundToInt(),
            Part.EFFICIENCY to (Part.EFFICIENCY.max * ramp(summary.asleepMs.toDouble() / summary.inBedMs, 0.6, 0.9)).roundToInt(),
        )
        val parts = all - summary.notRecorded
        val possible = parts.keys.sumOf { it.max }
        val points = parts.values.sum()
        val total = if (possible == MAX) points else (points * MAX.toDouble() / possible.coerceAtLeast(1)).roundToInt()
        return Score(total.coerceIn(0, MAX), parts)
    }

    fun bandOf(total: Int): Band = when {
        total >= 85 -> Band.GREAT
        total >= 70 -> Band.GOOD
        total >= 50 -> Band.FAIR
        else -> Band.POOR
    }

    /** The rounded mean of the scored nights, or null when none has a score. */
    fun average(nights: Collection<Night>): Int? {
        val scores = nights.mapNotNull { of(it.summary)?.total }
        return if (scores.isEmpty()) null else (scores.sum().toDouble() / scores.size).roundToInt()
    }

    /** 0 at or below [low], 1 at or above [high], a straight line between. */
    private fun ramp(value: Double, low: Double, high: Double): Double = ((value - low) / (high - low)).coerceIn(0.0, 1.0)
}

/** This night's score, or null when it has none. */
val Night.score: SleepScore.Score? get() = SleepScore.of(summary)
