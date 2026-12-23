package com.riyadm.wakenudge.ui.sleeptrack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.data.sleep.HealthRead
import com.riyadm.wakenudge.data.sleep.NightDetail
import com.riyadm.wakenudge.data.sleep.SleepNights
import com.riyadm.wakenudge.data.sleep.SleepPrefs
import com.riyadm.wakenudge.data.sleep.SleepRepository
import com.riyadm.wakenudge.data.sleep.SnoreClip
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.sleep.Night
import com.riyadm.wakenudge.domain.sleep.SleepCsv
import com.riyadm.wakenudge.domain.sleep.SleepWeeks
import com.riyadm.wakenudge.engine.sleeptrack.ClipPlayer
import com.riyadm.wakenudge.engine.sleeptrack.MovementSensor
import com.riyadm.wakenudge.engine.sleeptrack.SleepCleanup
import com.riyadm.wakenudge.engine.sleeptrack.SleepTrackService
import com.riyadm.wakenudge.engine.sleeptrack.SleepTracker
import com.riyadm.wakenudge.engine.sleeptrack.TrackNotice
import com.riyadm.wakenudge.engine.sleeptrack.TrackStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Listen, share and delete for snore clips; shared by every screen that shows one. */
class ClipActions(
    private val context: Context,
    private val repo: SleepRepository,
    private val player: ClipPlayer,
    private val launch: (suspend () -> Unit) -> Unit,
) {
    val playing: StateFlow<Long?> = player.playing

    /** Returns false when the clip could not be played. */
    fun toggle(clip: SnoreClip): Boolean {
        if (player.playing.value == clip.id) {
            player.stop()
            return true
        }
        return player.play(clip.id, repo.clipFile(clip))
    }

    /** The share sheet for one clip, or null when its file is gone. Only ever opened by the Share button. */
    fun shareIntent(clip: SnoreClip, title: String): Intent? {
        val copy = repo.shareCopy(clip) ?: return null
        val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".sleepclips", copy) }.getOrNull() ?: return null
        val send = Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, title)
    }

    fun delete(clip: SnoreClip, after: () -> Unit = {}) {
        if (player.playing.value == clip.id) player.stop()
        launch {
            repo.deleteClip(clip.id)
            after()
        }
    }

    fun stop() = player.stop()
}

data class TrackUiState(
    val status: TrackStatus = TrackStatus.Idle,
    val lastNight: Night? = null,
    val recordSnoring: Boolean = false,
    val smartWakeMinutes: Int = 0,
    val clipCount: Int = 0,
    val notice: TrackNotice? = null,
)

@HiltViewModel
class SleepTrackViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tracker: SleepTracker,
    private val repo: SleepRepository,
    private val prefs: SleepPrefs,
    private val cleanup: SleepCleanup,
    private val time: TimeSource,
    nights: SleepNights,
    settings: SettingsRepository,
) : ViewModel() {
    val hasSensor: Boolean = MovementSensor.available(context)

    val settings: StateFlow<AppSettings?> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val state: StateFlow<TrackUiState> = combine(
        combine(tracker.status, nights.observeLast(), prefs.recordSnoring, prefs.smartWakeMinutes) { status, last, snoring, smart -> TrackUiState(status, last, snoring, smart) },
        repo.observeClips { time.nowMillis() }, tracker.notice,
    ) { base, clips, notice -> base.copy(clipCount = clips.size, notice = notice) }
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            TrackUiState(status = tracker.status.value, recordSnoring = prefs.recordSnoring.value, smartWakeMinutes = prefs.smartWakeMinutes.value),
        )

    init {
        viewModelScope.launch {
            runCatching {
                if (!tracker.isActive) repo.closeStale(runningId = null)
                cleanup.run(runningId = if (tracker.isActive) -1 else null)
            }
        }
    }

    fun setRecordSnoring(on: Boolean) = prefs.setRecordSnoring(on)

    fun setSmartWakeMinutes(minutes: Int) = prefs.setSmartWakeMinutes(minutes)

    /** Returns false when Android refused to start the service at all. */
    fun start(withMic: Boolean): Boolean {
        val ok = SleepTrackService.start(context, withMic)
        if (!ok) tracker.report(TrackNotice.REFUSED)
        return ok
    }

    fun stop() = SleepTrackService.stop(context)

    fun consumeNotice() = tracker.consumeNotice()

    fun deleteAllClips() {
        viewModelScope.launch { runCatching { repo.deleteAllClips() } }
    }

    /** Whether there is any night to export. */
    val hasNights: StateFlow<Boolean> = repo.observeHasAny().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** The name the file picker suggests. */
    fun exportFileName(): String = SleepCsv.fileName(time.now().toLocalDate())

    /**
     * Writes every finished night as CSV into the document the user picked (Storage Access Framework: no permission).
     * [done] gets the number of nights written, or null when nothing could be written.
     */
    fun export(uri: Uri, done: (Int?) -> Unit) {
        viewModelScope.launch {
            val written = runCatching {
                val rows = repo.exportRows()
                val bytes = SleepCsv.build(rows, time.zone()).toByteArray(Charsets.UTF_8)
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    // "wt" truncates a file picked again; not every provider knows it, so plain "w" is the fallback.
                    val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull() ?: resolver.openOutputStream(uri, "w")
                    checkNotNull(out) { "no output stream" }.use { it.write(bytes) }
                }
                rows.size
            }.onFailure { Log.w("SleepExport", "export failed", it) }.getOrNull()
            done(written)
        }
    }
}

data class SleepWeekState(
    val loaded: Boolean = false,
    val hasAny: Boolean = false,
    val weekStart: LocalDate = LocalDate.MIN,
    val today: LocalDate = LocalDate.MIN,
    val canGoForward: Boolean = false,
    val days: List<LocalDate> = emptyList(),
    val nights: List<Night> = emptyList(),
    val main: Map<LocalDate, Night> = emptyMap(),
    val averages: SleepWeeks.Averages = SleepWeeks.Averages(0, null, null, null),
    val loudest: SnoreClip? = null,
    val zone: ZoneId = ZoneId.systemDefault(),
    val health: HealthRead = HealthRead.OFF,
    /** Part of the week is from before Health Connect started sharing with this app. */
    val beforeHealthAccess: Boolean = false,
)

@HiltViewModel
class SleepReportViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repo: SleepRepository,
    private val sleepNights: SleepNights,
    private val time: TimeSource,
    player: ClipPlayer,
    settings: SettingsRepository,
) : ViewModel() {
    val clips = ClipActions(context, repo, player) { block -> viewModelScope.launch { runCatching { block() } } }

    /** Weeks back from this one: 0 is this week. */
    private val weeksBack = MutableStateFlow(0)
    private val firstDay = MutableStateFlow<DayOfWeek?>(null)

    val settings: StateFlow<AppSettings?> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Set by the screen from the locale and the app's "week starts on" setting. */
    fun setFirstDay(day: DayOfWeek) {
        firstDay.value = day
    }

    fun previousWeek() = weeksBack.update { it + 1 }
    fun nextWeek() = weeksBack.update { (it - 1).coerceAtLeast(0) }

    private fun MutableStateFlow<Int>.update(f: (Int) -> Int) {
        value = f(value)
    }

    val state: StateFlow<SleepWeekState> = combine(weeksBack, firstDay) { back, first -> back to first }
        .flatMapLatest { (back, first) ->
            val zone = time.zone()
            val today = time.now().toLocalDate()
            val day = first ?: DayOfWeek.MONDAY
            val start = SleepWeeks.weekStart(today, day).minusWeeks(back.toLong())
            val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = start.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
            combine(sleepNights.observe(from, to), repo.observeHasAny(), repo.observeClips { time.nowMillis() }) { view, any, clips ->
                val nights = view.nights
                val main = SleepWeeks.mainNights(nights, start, zone)
                SleepWeekState(
                    loaded = first != null, hasAny = any || view.usesHealth, weekStart = start, today = today,
                    canGoForward = SleepWeeks.canGoForward(start, today, day), days = SleepWeeks.days(start),
                    nights = nights.sortedBy { it.endedAt }, main = main, averages = SleepWeeks.averages(main.values),
                    loudest = clips.filter { it.recordedAt in from until to }.maxByOrNull { it.aboveFloorDb }, zone = zone,
                    health = view.health, beforeHealthAccess = view.beforeAccess,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SleepWeekState())

    override fun onCleared() {
        clips.stop()
    }
}

@HiltViewModel
class NightDetailViewModel @Inject constructor(
    @ApplicationContext context: Context,
    repo: SleepRepository,
    private val nights: SleepNights,
    player: ClipPlayer,
    settings: SettingsRepository,
) : ViewModel() {
    val clips = ClipActions(context, repo, player) { block -> viewModelScope.launch { runCatching { block() } } }
    private val opened = MutableStateFlow<Long?>(null)
    private val detail = MutableStateFlow<NightDetail?>(null)
    val night: StateFlow<NightDetail?> = detail.asStateFlow()

    /** The night that was asked for is not there any more: deleted in Health Connect, or reading it was switched off. */
    private val missing = MutableStateFlow(false)
    val gone: StateFlow<Boolean> = missing.asStateFlow()

    val settings: StateFlow<AppSettings?> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun open(sessionId: Long) {
        // The same night again (a rotation, or opened once more): keep it on screen while it is looked up again.
        if (opened.value != sessionId) detail.value = null
        opened.value = sessionId
        missing.value = false
        reload()
    }

    private fun reload() {
        val id = opened.value ?: return
        viewModelScope.launch {
            val found = runCatching { nights.detail(id) }.getOrNull()
            if (opened.value != id) return@launch
            detail.value = found
            missing.value = found == null
        }
    }

    fun deleteClip(clip: SnoreClip) = clips.delete(clip) { reload() }

    fun deleteNight(done: () -> Unit) {
        val night = detail.value?.night ?: return
        clips.stop()
        viewModelScope.launch {
            runCatching { nights.delete(night) }
            done()
        }
    }

    override fun onCleared() {
        clips.stop()
    }
}
