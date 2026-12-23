package com.riyadm.wakenudge.domain.sleep

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.ceil

/** What another app may say about a stretch of a night. The names are Health Connect's own. */
enum class HealthStageType(val awake: Boolean = false) {
    UNKNOWN, AWAKE(awake = true), SLEEPING, OUT_OF_BED(awake = true), LIGHT, DEEP, REM, AWAKE_IN_BED(awake = true)
}

data class HealthStage(val startMs: Long, val endMs: Long, val type: HealthStageType)

/** One sleep session another app wrote to Health Connect, as read: nothing about it has been checked yet. */
data class HealthSession(
    val startMs: Long,
    val endMs: Long,
    val packageName: String,
    val stages: List<HealthStage> = emptyList(),
    val startOffset: ZoneOffset? = null,
    val endOffset: ZoneOffset? = null,
) {
    val lengthMs: Long get() = endMs - startMs
    val hasStages: Boolean get() = stages.any { it.type != HealthStageType.UNKNOWN && it.endMs > it.startMs }

    fun overlaps(from: Long, to: Long): Boolean = startMs < to && from < endMs
}

/** Where a night's times and stages come from when it is not this phone's own tracking. */
data class HealthOrigin(
    val packageName: String,
    /** The other app's name, or null when Android does not let this app see it. */
    val label: String? = null,
    /** This phone's own sessions of the same night, the closest match first. They keep the sounds and the clips. */
    val ownSessionIds: List<Long> = emptyList(),
    /** Set only when the sleeper was in another time zone than the phone is in now. */
    val startOffset: ZoneOffset? = null,
    val endOffset: ZoneOffset? = null,
)

/**
 * Turns the sleep sessions of other apps into the app's nights and puts them together with its own. Plain Kotlin: every
 * rule is tested on the JVM.
 *
 * 1. [usable]: this app's own records, sessions without a length, in the future or longer than [MAX_LENGTH_MS] are left out.
 * 2. [pick]: several apps often write the same night. One app is chosen per night: among those that saw at least half as
 *    much of it as the one that saw most, the one with stages, then the one with the longest sleep. What the others wrote is
 *    kept only where it overlaps nothing that was chosen (a nap only they saw), so no minute is ever counted twice.
 * 3. [merge]: where a night was also tracked by this phone, the two become one night with the times and stages of the other
 *    app and this phone's sounds. Only when the other app saw less than half of the sleep this phone did (a watch that ran
 *    out of battery, a nap at the edge of the night) does this phone's own night stay, and the other one is left out.
 *
 * Asleep is the length of the session less the time awake, as Health Connect counts it: a session without stages is asleep
 * for its whole length, and a gap between stages is sleep of an unknown stage.
 */
object HealthNights {
    const val MAX_LENGTH_MS = 24 * 60 * 60_000L

    /** Another device's clock may run a little ahead of this one. */
    const val CLOCK_SLACK_MS = 5 * 60_000L

    /** Sessions closer together than this belong to the same night when the app to use for it is chosen. */
    const val SAME_NIGHT_GAP_MS = 60 * 60_000L

    /** A first stage this close to the start of the session counts as starting with it. */
    private const val EDGE_MS = 60_000L

    /** With stages for this much of the session, having no awake stage means there was no waking, not that nobody looked. */
    private const val FULL_COVERAGE = 0.9

    fun usable(sessions: List<HealthSession>, ownPackage: String, nowMs: Long): List<HealthSession> = sessions.filter {
        it.packageName != ownPackage && it.startMs > 0 && it.endMs > it.startMs && it.lengthMs <= MAX_LENGTH_MS &&
            it.endMs <= nowMs + CLOCK_SLACK_MS
    }

    /** One app per night, in order of time; the result never overlaps itself. */
    fun pick(sessions: List<HealthSession>): List<HealthSession> =
        clusters(sessions, SAME_NIGHT_GAP_MS, { it.startMs }, { it.endMs }).flatMap { night ->
            val byApp = night.groupBy { it.packageName }.mapValues { (_, list) -> withoutOverlaps(list) }
            val most = byApp.values.maxOf { it.total() }
            val main = byApp.entries.filter { it.value.total() * 2 >= most }.sortedBy { it.key }
                .maxWith(compareBy({ e -> e.value.any { it.hasStages } }, { e -> e.value.total() }))
            withoutOverlaps((byApp - main.key).values.flatten(), kept = main.value)
        }.sortedBy { it.startMs }

    /** [picked] is the outcome of [pick]; [own] this phone's nights. In order of the time they ended. */
    fun merge(own: List<Night>, picked: List<HealthSession>, zone: ZoneId): List<Night> {
        val all: List<Any> = own + picked
        return clusters(all, 0, ::startOf, ::endOf).flatMap { group ->
            val mine = group.filterIsInstance<Night>()
            val theirs = group.filterIsInstance<HealthSession>()
            val mineAsleep = mine.sumOf { if (it.summary.hasEstimate) it.summary.asleepMs else 0L }
            when {
                theirs.isEmpty() -> mine
                theirs.sumOf { summary(it).asleepMs } * 2 < mineAsleep -> mine
                else -> {
                    val matched = mine.groupBy { night -> theirs.maxBy { overlap(night, it) } }
                    theirs.map { session -> night(session, matched[session].orEmpty().sortedByDescending { overlap(it, session) }, zone) }
                }
            }
        }.sortedBy { it.endedAt }
    }

    private fun startOf(item: Any): Long = if (item is Night) item.startedAt else (item as HealthSession).startMs
    private fun endOf(item: Any): Long = if (item is Night) item.endedAt else (item as HealthSession).endMs

    private fun overlap(night: Night, session: HealthSession): Long =
        (minOf(night.endedAt, session.endMs) - maxOf(night.startedAt, session.startMs)).coerceAtLeast(0)

    /** Groups what overlaps, directly or through others, or lies less than [gapMs] apart. */
    private fun <T> clusters(items: List<T>, gapMs: Long, start: (T) -> Long, end: (T) -> Long): List<List<T>> {
        val groups = mutableListOf<MutableList<T>>()
        var until = 0L
        for (item in items.sortedBy(start)) {
            if (groups.isEmpty() || start(item) >= until + gapMs) {
                groups += mutableListOf(item)
                until = end(item)
            } else {
                groups.last() += item
                until = maxOf(until, end(item))
            }
        }
        return groups
    }

    /** [kept] plus those of [sessions] that overlap nothing kept, the ones with stages first, then the longest. */
    private fun withoutOverlaps(sessions: List<HealthSession>, kept: List<HealthSession> = emptyList()): List<HealthSession> {
        val result = kept.toMutableList()
        sessions.sortedWith(compareBy<HealthSession>({ !it.hasStages }, { -it.lengthMs }, { it.startMs }, { it.packageName }))
            .forEach { s -> if (result.none { it.overlaps(s.startMs, s.endMs) }) result += s }
        return result
    }

    private fun List<HealthSession>.total(): Long = sumOf { it.lengthMs }

    /**
     * The id of a night only Health Connect has: its end, negated. Own ids are positive, two nights that do not overlap
     * cannot end together, and the end alone is enough to find the night again.
     */
    fun idOf(endedAt: Long): Long = -endedAt

    private fun night(s: HealthSession, own: List<Night>, zone: ZoneId) = Night(
        sessionId = own.firstOrNull()?.sessionId ?: idOf(s.endMs),
        startedAt = s.startMs,
        endedAt = s.endMs,
        summary = summary(s),
        usedMicrophone = own.any { it.usedMicrophone },
        health = HealthOrigin(
            packageName = s.packageName, ownSessionIds = own.map { it.sessionId },
            startOffset = elsewhere(s.startOffset, s.startMs, zone), endOffset = elsewhere(s.endOffset, s.endMs, zone),
        ),
    )

    private fun elsewhere(offset: ZoneOffset?, atMs: Long, zone: ZoneId): ZoneOffset? =
        offset?.takeIf { it != zone.rules.getOffset(Instant.ofEpochMilli(atMs)) }

    fun summary(session: HealthSession): NightSummary {
        val stages = tidy(session)
        val length = session.lengthMs
        val short = length < SleepLimits.SHORT_SESSION_MS
        fun ms(type: HealthStageType) = stages.filter { it.type == type }.sumOf { it.endMs - it.startMs }
        val awake = stages.filter { it.type.awake }
        val awakeMs = awake.sumOf { it.endMs - it.startMs }
        val asleepMs = length - awakeMs

        // Waking stages right at the start are the time it took to fall asleep; right at the end, lying awake.
        var onset = session.startMs
        for (stage in stages) if (stage.type.awake && stage.startMs - onset <= EDGE_MS) onset = stage.endMs else break
        var wake = session.endMs
        for (stage in stages.asReversed()) if (stage.type.awake && wake - stage.endMs <= EDGE_MS) wake = stage.startMs else break

        val known = stages.filter { it.type != HealthStageType.UNKNOWN }
        val staged = known.any { it.type == HealthStageType.LIGHT || it.type == HealthStageType.DEEP || it.type == HealthStageType.REM }
        // Many watches start a session at the first minute of sleep. Without a waking stretch in bed at the start nobody
        // knows how long falling asleep took, and "0 minutes" would be a compliment for nothing.
        val latencyKnown = onset > session.startMs && stages.first().type != HealthStageType.OUT_OF_BED
        val awakeKnown = awakeMs > 0 || (staged && known.sumOf { it.endMs - it.startMs } >= length * FULL_COVERAGE)
        val missing = if (asleepMs <= 0) emptySet() else buildSet {
            if (!latencyKnown) add(SleepScore.Part.LATENCY)
            if (!awakeKnown) add(SleepScore.Part.AWAKE)
            // How much of the time in bed was sleep needs both ends of it.
            if (!latencyKnown || !awakeKnown) add(SleepScore.Part.EFFICIENCY)
        }
        return NightSummary(
            verdict = NightVerdict.OK,
            stages = if (known.isEmpty()) emptyList() else timeline(session, stages),
            inBedMs = length,
            asleepMs = asleepMs,
            latencyMs = if (latencyKnown && asleepMs > 0) onset - session.startMs else null,
            awakeAfterOnsetMs = if (asleepMs <= 0) 0 else awake.sumOf { (minOf(it.endMs, wake) - maxOf(it.startMs, onset)).coerceAtLeast(0) },
            deepMs = ms(HealthStageType.DEEP),
            lightMs = ms(HealthStageType.LIGHT),
            remMs = ms(HealthStageType.REM),
            awakeMs = awakeMs,
            short = short,
            notRecorded = missing,
        )
    }

    /** The stages in order, cut to the session, none overlapping the one before it. */
    private fun tidy(session: HealthSession): List<HealthStage> {
        var from = session.startMs
        return session.stages.sortedBy { it.startMs }.mapNotNull { stage ->
            val start = maxOf(stage.startMs, from)
            val end = minOf(stage.endMs, session.endMs)
            if (end <= start) null else stage.copy(startMs = start, endMs = end).also { from = end }
        }
    }

    /** The stage in the middle of every epoch, for the same drawing as this app's own nights. */
    private fun timeline(session: HealthSession, stages: List<HealthStage>): List<SleepStage?> {
        val count = ceil(session.lengthMs / SleepLimits.EPOCH_MS.toDouble()).toInt()
        var next = 0
        return List(count) { i ->
            val at = minOf(session.startMs + i * SleepLimits.EPOCH_MS + SleepLimits.EPOCH_MS / 2, session.endMs - 1)
            while (next < stages.size && stages[next].endMs <= at) next++
            val type = stages.getOrNull(next)?.takeIf { it.startMs <= at }?.type ?: HealthStageType.UNKNOWN
            when {
                type.awake -> SleepStage.AWAKE
                type == HealthStageType.DEEP -> SleepStage.DEEP
                type == HealthStageType.LIGHT -> SleepStage.LIGHT
                type == HealthStageType.REM -> SleepStage.REM
                else -> SleepStage.ASLEEP
            }
        }
    }
}
