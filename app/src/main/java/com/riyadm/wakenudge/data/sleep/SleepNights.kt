package com.riyadm.wakenudge.data.sleep

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.sleep.HealthNights
import com.riyadm.wakenudge.domain.sleep.HealthSession
import com.riyadm.wakenudge.domain.sleep.Night
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Use sleep from Health Connect", off until the user switches it on. It describes this phone and its permission, so it
 * is in no backup, like the rest of the sleep settings.
 */
@Singleton
class HealthSleepPrefs(private val prefs: SharedPreferences) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.getSharedPreferences("sleep_health", Context.MODE_PRIVATE))

    private val state = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = state

    fun setEnabled(on: Boolean) {
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        state.value = on
    }

    /** When reading was first seen to be allowed, or 0. Health Connect shares only the 30 days before that. */
    var allowedAt: Long
        get() = prefs.getLong(KEY_ALLOWED_AT, 0)
        set(value) = prefs.edit { putLong(KEY_ALLOWED_AT, value) }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_ALLOWED_AT = "allowed_at"
    }
}

/** How reading Health Connect stands for the nights on screen. */
enum class HealthRead { OFF, READING, READY, FAILED, NOT_ALLOWED, UNAVAILABLE }

data class NightsView(
    val nights: List<Night>,
    val health: HealthRead = HealthRead.OFF,
    /** Some of the days shown are from before the time Health Connect shares with this app. */
    val beforeAccess: Boolean = false,
) {
    /** Nights from other apps can turn up, so an empty week is a week without nights, not an app never used for sleep. */
    val usesHealth: Boolean get() = health == HealthRead.READING || health == HealthRead.READY || health == HealthRead.FAILED
}

/** What the "Use sleep from Health Connect" row has to say. */
enum class HealthLink {
    /** No Health Connect on this phone: no row. */
    HIDDEN,
    UPDATE_NEEDED, OFF,
    /** Switched on, but Health Connect does not let this app read sleep (any more). */
    NOT_ALLOWED,
    ON,
}

/**
 * The nights the screens show: this phone's own from [SleepRepository] and, when the user switched it on, those other apps
 * wrote to Health Connect, put together by [HealthNights].
 *
 * Health Connect is read only while a screen collects one of these flows, when it opens and on [refresh]; there is no
 * background reading. What was read stays in memory: it is never written to `sleep.db`, a backup or the CSV export. The
 * app's own nights are shown at once and do not wait for Health Connect, and no failure there reaches them. With the switch
 * off, the flows are exactly the repository's own.
 */
@Singleton
class SleepNights(
    private val repo: SleepRepository,
    private val source: HealthSleepSource,
    private val prefs: HealthSleepPrefs,
    private val time: TimeSource,
    private val dispatcher: CoroutineDispatcher,
) {
    @Inject constructor(repo: SleepRepository, source: HealthSleepSource, prefs: HealthSleepPrefs, time: TimeSource) :
        this(repo, source, prefs, time, Dispatchers.Default)

    private val refreshes = MutableStateFlow(0)

    /** What was last read for a range, so that coming back to a screen does not drop the nights while it reads again. */
    private val recent = object : LinkedHashMap<Pair<Long, Long>, List<HealthSession>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Pair<Long, Long>, List<HealthSession>>) = size > 16
    }

    /** The nights last shown, by id, so that a night's detail shows the night that was tapped. */
    private val shown = HashMap<Long, Night>()

    private data class Read(val sessions: List<HealthSession>, val state: HealthRead)

    fun setEnabled(on: Boolean) {
        prefs.setEnabled(on)
        if (!on) forget()
    }

    /** Looks at the permission and reads again, for a screen that came back to the front. */
    fun refresh() = refreshes.update { it + 1 }

    suspend fun canRead(): Boolean = withContext(dispatcher) {
        guarded { source.availability() == HealthAvailability.AVAILABLE && source.canRead() } == true
    }

    val link: Flow<HealthLink> = combine(prefs.enabled, refreshes) { on, _ -> on }.mapLatest { on ->
        when (guarded { source.availability() }) {
            null, HealthAvailability.UNAVAILABLE -> HealthLink.HIDDEN
            HealthAvailability.UPDATE_NEEDED -> HealthLink.UPDATE_NEEDED
            // Not being able to ask is a failed read, which the nights report; it does not mean "not allowed".
            HealthAvailability.AVAILABLE -> if (!on) HealthLink.OFF else if (guarded { source.canRead() } == false) HealthLink.NOT_ALLOWED else HealthLink.ON
        }
    }.distinctUntilChanged().flowOn(dispatcher)

    /** Finished nights that ended in [fromMs, toMs), this phone's own first, those of other apps as soon as they are read. */
    fun observe(fromMs: Long, toMs: Long): Flow<NightsView> = prefs.enabled.flatMapLatest { on ->
        if (!on) return@flatMapLatest repo.observeNights(fromMs, toMs).map { NightsView(it) }
        // Wider than asked: a night may belong to a day by its own time zone, or overlap one that ends outside.
        val from = (fromMs - MARGIN_MS).coerceAtLeast(1)
        val to = if (toMs > Long.MAX_VALUE - MARGIN_MS) Long.MAX_VALUE else toMs + MARGIN_MS
        combine(repo.observeNights(from, to), sessions(from, to)) { own, read ->
            val zone = time.zone()
            val labels = HashMap<String, String?>()
            val nights = HealthNights.merge(own, read.sessions, zone).filter { night ->
                val end = if (night.health?.endOffset == null) night.endedAt
                else Instant.ofEpochMilli(night.endedAt).atZone(night.endZone(zone)).toLocalDateTime().atZone(zone).toInstant().toEpochMilli()
                end in fromMs until toMs
            }.map { night ->
                val health = night.health ?: return@map night
                night.copy(health = health.copy(label = labels.getOrPut(health.packageName) { source.appLabel(health.packageName) }))
            }
            remember(nights)
            val sharedFrom = prefs.allowedAt.takeIf { it > 0 }?.minus(SHARED_BEFORE_MS)
            NightsView(nights, read.state, beforeAccess = read.state == HealthRead.READY && sharedFrom != null && fromMs < sharedFrom)
        }
    }.flowOn(dispatcher)

    /** The latest night of all, or null when there is none. */
    fun observeLast(): Flow<Night?> = prefs.enabled.flatMapLatest { on ->
        if (!on) return@flatMapLatest repo.observeLastNight()
        combine(repo.observeLastNight(), observe(time.nowMillis() - LAST_NIGHT_MS, Long.MAX_VALUE)) { own, view ->
            view.nights.maxByOrNull { it.endedAt } ?: own
        }
    }.flowOn(dispatcher)

    fun observeHasAny(): Flow<Boolean> = repo.observeHasAny()

    /** Everything one night's detail shows, by [Night.sessionId]; null when it is gone. */
    suspend fun detail(sessionId: Long): NightDetail? = withContext(dispatcher) {
        val own = if (sessionId > 0) repo.night(sessionId) ?: return@withContext null else null
        if (!prefs.enabled.value) return@withContext own
        val night = synchronized(shown) { shown[sessionId] } ?: run {
            val start = own?.night?.startedAt ?: -sessionId
            val end = own?.night?.endedAt ?: -sessionId
            observe(start - 1, end + HealthNights.MAX_LENGTH_MS).first { it.health != HealthRead.READING }.nights.firstOrNull { it.sessionId == sessionId }
        }
        val health = night?.health ?: return@withContext own
        val mine = health.ownSessionIds.mapNotNull { id -> if (id == sessionId) own else repo.night(id) }
        val tracked = mine.firstOrNull()
        NightDetail(
            night = night, epochs = tracked?.epochs.orEmpty(), clips = mine.flatMap { it.clips }.sortedBy { it.recordedAt },
            micStoppedAt = tracked?.micStoppedAt, tracked = tracked?.night,
        )
    }

    /** Deletes what this phone holds of [night]. What another app wrote stays in Health Connect: this app cannot write there. */
    suspend fun delete(night: Night) {
        (night.health?.ownSessionIds ?: listOf(night.sessionId)).forEach { repo.deleteNight(it) }
        synchronized(shown) { shown.remove(night.sessionId) }
    }

    private fun remember(nights: List<Night>) = synchronized(shown) {
        // Collecting may still be on its way out when the switch goes off.
        if (prefs.enabled.value) nights.forEach { shown[it.sessionId] = it }
    }

    private fun forget() {
        synchronized(recent) { recent.clear() }
        synchronized(shown) { shown.clear() }
    }

    private fun sessions(fromMs: Long, toMs: Long): Flow<Read> = flow {
        val range = fromMs to toMs
        emitAll(
            refreshes.transformLatest {
                val before = synchronized(recent) { recent[range] }
                emit(Read(before.orEmpty(), if (before == null) HealthRead.READING else HealthRead.READY))
                val read = read(fromMs, toMs)
                when (read.state) {
                    HealthRead.READY -> synchronized(recent) { if (prefs.enabled.value) recent[range] = read.sessions }
                    // Keep what is on screen: one failed read does not undo the last good one.
                    HealthRead.FAILED -> { emit(Read(before.orEmpty(), HealthRead.FAILED)); return@transformLatest }
                    else -> forget()
                }
                emit(read)
            },
        )
    }

    private suspend fun read(fromMs: Long, toMs: Long): Read {
        val now = time.nowMillis()
        fun nothing(state: HealthRead) = Read(emptyList(), state)
        return withTimeoutOrNull(TIMEOUT_MS) {
            guarded {
                if (source.availability() != HealthAvailability.AVAILABLE) return@guarded nothing(HealthRead.UNAVAILABLE)
                if (!source.canRead()) {
                    prefs.allowedAt = 0
                    return@guarded nothing(HealthRead.NOT_ALLOWED)
                }
                if (prefs.allowedAt <= 0) prefs.allowedAt = now
                // Health Connect finds a session by its start, and the one that matters may have started a day before.
                val from = (fromMs - HealthNights.MAX_LENGTH_MS).coerceAtLeast(1)
                val to = minOf(toMs, now + HealthNights.CLOCK_SLACK_MS)
                if (from >= to) return@guarded nothing(HealthRead.READY)
                val sessions = mutableListOf<HealthSession>()
                val pages = mutableSetOf<String>()
                var page: String? = null
                do {
                    // Switching the feature off cancels this, also between two pages.
                    currentCoroutineContext().ensureActive()
                    val next = source.read(from, to, page)
                    sessions += next.sessions
                    page = next.nextPage
                } while (page != null && pages.add(page) && pages.size < MAX_PAGES)
                val usable = HealthNights.usable(sessions, source.ownPackage, now)
                Read(HealthNights.pick(usable), HealthRead.READY)
            }
        } ?: nothing(HealthRead.FAILED)
    }

    /** Health Connect is another process and, before Android 14, another app: whatever it throws, the answer is "not now". */
    private suspend fun <T : Any> guarded(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        // Ours when this coroutine is over; otherwise the other side gave up on the call, which is one more failure.
        currentCoroutineContext().ensureActive()
        null
    } catch (e: Throwable) {
        // The kind of failure only, never what was read.
        Log.w("SleepNights", "Health Connect: " + e.javaClass.simpleName)
        null
    }

    companion object {
        /** Health Connect shares this much from before it was allowed; more would need another permission. */
        const val SHARED_BEFORE_MS = 30L * 24 * 60 * 60_000L
        const val TIMEOUT_MS = 20_000L
        const val MAX_PAGES = 40
        private const val MARGIN_MS = 2 * HealthNights.MAX_LENGTH_MS
        private const val LAST_NIGHT_MS = 7L * 24 * 60 * 60_000L
    }
}
