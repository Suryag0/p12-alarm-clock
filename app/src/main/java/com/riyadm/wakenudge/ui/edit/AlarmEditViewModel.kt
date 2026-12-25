package com.riyadm.wakenudge.ui.edit

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.core.WakeJson
import com.riyadm.wakenudge.data.extras.LaunchableApps
import com.riyadm.wakenudge.data.extras.RingPictureStore
import com.riyadm.wakenudge.di.AppScope
import kotlinx.coroutines.CoroutineScope
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmGroup
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.Hardness
import com.riyadm.wakenudge.domain.model.HardnessPresets
import com.riyadm.wakenudge.engine.protection.DeviceAdmin
import com.riyadm.wakenudge.health.HealthChecker
import com.riyadm.wakenudge.ui.protection.ProtectionInputs
import com.riyadm.wakenudge.ui.protection.ProtectionPolicy
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.GroupRepository
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.scheduling.EditLock
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import com.riyadm.wakenudge.domain.usecase.ActionResult
import com.riyadm.wakenudge.domain.usecase.AlarmActions
import android.content.Context
import com.riyadm.wakenudge.engine.PreflightPolicy
import com.riyadm.wakenudge.engine.PreflightProblem
import com.riyadm.wakenudge.engine.SchedulingContextProvider
import com.riyadm.wakenudge.engine.protection.Rehearsals
import com.riyadm.wakenudge.missions.MissionProbe
import com.riyadm.wakenudge.missions.ui.isPermissionGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import com.riyadm.wakenudge.engine.audio.AlarmVibrator
import com.riyadm.wakenudge.engine.audio.SoundPreviewer
import com.riyadm.wakenudge.ui.alarms.DeletedAlarmRelay
import com.riyadm.wakenudge.ui.nav.AlarmEditRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZonedDateTime
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class EditUiState(
    val loaded: Boolean = false,
    val draft: Alarm = Alarm(),
    val isNew: Boolean = true,
    /** Last-minute protection on the stored alarm, or null when editable. */
    val lock: EditLock? = null,
    val lockOverridden: Boolean = false,
    val dirty: Boolean = false,
    /** The next few rings for the draft, shown under the time picker. */
    val upcoming: List<ZonedDateTime> = emptyList(),
) {
    val readOnly: Boolean get() = lock != null && !lockOverridden
}

/** Something the level rules did to the draft, or refused. */
sealed interface EditNotice {
    data class Moved(val to: Hardness) : EditNotice
    data class NeedsMission(val level: Hardness) : EditNotice
    /** A level that expects a mission was picked while the alarm still has none: a warning, not a block. */
    data class NoMissions(val level: Hardness) : EditNotice
    data object MissionsSetAside : EditNotice

    /** The picture chosen for the ring screen could not be read or copied. */
    data object PictureFailed : EditNotice
}

sealed interface SaveOutcome {
    data object Saved : SaveOutcome
    data class Locked(val lock: EditLock) : SaveOutcome

    /** The alarm was deleted while the editor was open: it rang and deleted itself after use, or was removed elsewhere. */
    data object Gone : SaveOutcome

    /** A save already ran or is running (a double tap): nothing more to do, and above all nothing to save twice. */
    data object Busy : SaveOutcome
}

@HiltViewModel
class AlarmEditViewModel @Inject constructor(
    private val handle: SavedStateHandle,
    private val alarms: AlarmRepository,
    private val actions: AlarmActions,
    private val settingsRepo: SettingsRepository,
    private val calculator: NextTriggerCalculator,
    private val contextProvider: SchedulingContextProvider,
    private val time: TimeSource,
    val soundPreviewer: SoundPreviewer,
    val vibrator: AlarmVibrator,
    groupRepo: GroupRepository,
    private val deletedRelay: DeletedAlarmRelay,
    private val rehearsals: Rehearsals,
    private val probe: MissionProbe,
    @ApplicationContext private val context: Context,
    private val health: HealthChecker,
    private val admin: DeviceAdmin,
    /** The alarms' pictures, also read by the editor for the preview. */
    val pictures: RingPictureStore,
    /** The apps that can be opened after a dismissal, also read by the editor for names and icons. */
    val apps: LaunchableApps,
    @AppScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val route = handle.toRoute<AlarmEditRoute>()
    private val _state = MutableStateFlow(EditUiState())
    val state: StateFlow<EditUiState> = _state.asStateFlow()
    val settings: StateFlow<AppSettings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val groups: StateFlow<List<AlarmGroup>> = groupRepo.observeGroups().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var stored: Alarm? = null

    /** The alarm as the last save stored it, for the checks that follow a save. */
    private var saved: Alarm? = null

    /** Whether [alarm], with the missions it has now, had a finished rehearsal: removing its way out needs one. */
    fun isRehearsed(alarm: Alarm): Boolean = alarm.id != 0L && rehearsals.isRehearsed(alarm)

    /** What to say once the alarm is saved: problems to fix before it rings, and whether to offer a rehearsal. */
    data class AfterSave(val alarm: Alarm, val problems: List<PreflightProblem>, val offerRehearsal: Boolean) {
        val worthShowing: Boolean get() = problems.isNotEmpty() || offerRehearsal
    }

    /**
     * The check on saving. It warns and never refuses: the alarm is already saved. A Hard or No mercy alarm (or a Custom
     * one that kept their slow way out) with a mission that was never rehearsed is offered "Try it now".
     */
    fun afterSave(screenReaderOn: Boolean): AfterSave? {
        val alarm = saved ?: return null
        val activity = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q ||
            isPermissionGranted(context, android.Manifest.permission.ACTIVITY_RECOGNITION)
        val problems = runCatching { PreflightPolicy.problems(alarm, probe::readiness, activity, screenReaderOn) }.getOrDefault(emptyList())
        val strict = alarm.missions.isNotEmpty() && HardnessPresets.isStrict(alarm)
        return AfterSave(alarm, problems, offerRehearsal = strict && !rehearsals.isRehearsed(alarm))
    }

    /** Rings a rehearsal of the alarm just saved; returns whether Android armed it. */
    fun rehearseSaved(): Boolean = saved?.let { runCatching { rehearsals.start(it) }.getOrNull() } != null

    /** Set while a save or delete runs, and kept once one succeeded, so a second tap can never act again. */
    private var busy = false
    private var finished = false

    init {
        viewModelScope.launch {
            val restored = handle.get<String>(KEY_DRAFT)?.let {
                runCatching { WakeJson.instance.decodeFromString(Alarm.serializer(), it) }.getOrNull()
            }
            val existing = if (route.alarmId != 0L) alarms.getAlarm(route.alarmId) else null
            stored = existing
            val base = restored ?: existing ?: newAlarm(settingsRepo.current())
            val locked = existing?.let { actions.lockOf(it) }
            // A new alarm that arrives filled in (from the sleep planner, an assistant or another app) is the user's
            // request already: leaving without saving should ask, like any other unsaved change.
            val prefilled = existing == null && route.hour in 0..23
            _state.value = EditUiState(
                loaded = true, draft = base, isNew = existing == null, lock = locked,
                dirty = restored != null || prefilled,
            )
            refreshUpcoming(base)
        }
    }

    private fun newAlarm(settings: AppSettings): Alarm {
        return settings.defaults.newAlarm(
            Alarm(
                hour = route.hour.takeIf { it in 0..23 } ?: 7,
                minute = route.minute.takeIf { it in 0..59 } ?: 0,
                label = route.label,
                repeatDaysMask = route.daysMask.takeIf { it >= 0 } ?: 0,
                upcomingNoticeMinutes = 0,
            ),
        )
    }

    fun update(transform: (Alarm) -> Alarm) {
        val s = _state.value
        if (s.readOnly) return
        val next = when (val rule = HardnessPresets.afterMissionChange(s.draft, transform(s.draft))) {
            is HardnessPresets.MissionRule.Kept -> rule.alarm
            is HardnessPresets.MissionRule.Moved -> rule.alarm.also { notices.trySend(EditNotice.Moved(rule.to)) }
            is HardnessPresets.MissionRule.Refused -> {
                notices.trySend(EditNotice.NeedsMission(rule.level))
                return
            }
        }
        commit(s, next)
    }

    private fun commit(s: EditUiState, next: Alarm) {
        handle[KEY_DRAFT] = WakeJson.instance.encodeToString(Alarm.serializer(), next)
        _state.value = s.copy(draft = next, dirty = true)
        refreshUpcoming(next)
    }

    /** Missions put aside by picking Easy, for a harder level picked afterwards; kept across process death with the draft. */
    private var setAside: HardnessPresets.SetAside?
        get() = handle.get<String>(KEY_SET_ASIDE)?.let { json ->
            runCatching { WakeJson.instance.decodeFromString(Alarm.serializer(), json) }.getOrNull()
                ?.let { HardnessPresets.SetAside(it.missions, it.antiOversleep.rotateMissions) }
        }
        set(value) {
            if (value == null) handle.remove<String>(KEY_SET_ASIDE)
            else handle[KEY_SET_ASIDE] = WakeJson.instance.encodeToString(
                Alarm.serializer(), Alarm(missions = value.missions, antiOversleep = com.riyadm.wakenudge.domain.model.AntiOversleepSettings(rotateMissions = value.rotate)),
            )
        }

    /** "How hard?": sets every setting the level owns, and only those. */
    fun pickLevel(level: Hardness) {
        val s = _state.value
        if (s.readOnly || level == Hardness.CUSTOM) return
        val hadMissions = s.draft.missions.isNotEmpty()
        val picked = HardnessPresets.pick(level, s.draft, setAside)
        setAside = picked.setAside
        if (level == Hardness.EASY && hadMissions) notices.trySend(EditNotice.MissionsSetAside)
        if (HardnessPresets.needsMission(level) && picked.alarm.missions.isEmpty()) notices.trySend(EditNotice.NoMissions(level))
        commit(s, picked.alarm)
    }

    /** "Pattern": every week (1) or every 2 to 4 weeks, starting by default on the day it would ring next. */
    fun setRepeatEveryWeeks(weeks: Int) = update { RepeatRule.everyWeeks(it, weeks, nextRingDay(it)) }

    /** "Days on, days off", starting by default on the day it would ring next on every day. */
    fun setCycle(on: Int, off: Int) = update { RepeatRule.cycle(it, on, off, nextRingDay(it.copy(repeatDaysMask = Alarm.EVERY_DAY_MASK))) }

    /** "Every month on day N" (1 to 31; a short month rings on its last day). */
    fun setMonthlyDay(day: Int) = update { RepeatRule.monthlyDay(it, day) }

    /** "Every month on the Nth weekday" (5 = last). */
    fun setNthWeekday(nth: Int, day: java.time.DayOfWeek) = update { RepeatRule.nthWeekday(it, nth, day) }

    fun setRepeatStart(date: java.time.LocalDate) = update { it.copy(repeatAnchorEpochDay = date.toEpochDay()) }

    /** The day [alarm] would ring next if it repeated every week, the default start of a pattern; today if never. */
    private fun nextRingDay(alarm: Alarm): java.time.LocalDate {
        val now = time.now()
        val weekly = RepeatRule.normalized(
            alarm.copy(
                enabled = true, repeatEveryWeeks = 1, cycleOnDays = 0, cycleOffDays = 0, repeatAnchorEpochDay = null,
                repeatMonthDay = 0, repeatNthWeekday = 0, repeatNthDay = 0,
            ),
        )
        return calculator.next(weekly, now)?.toLocalDate() ?: now.toLocalDate()
    }

    /** No mercy was picked after its warning: the warning is shown only the first time, ever. */
    fun confirmNoMercy() {
        viewModelScope.launch { runCatching { settingsRepo.update { it.copy(noMercyConfirmed = true) } } }
        pickLevel(Hardness.NO_MERCY)
    }

    private val notices = Channel<EditNotice>(Channel.BUFFERED)

    private val _pictureBusy = MutableStateFlow(false)

    /** A chosen picture is being copied in. */
    val pictureBusy: StateFlow<Boolean> = _pictureBusy.asStateFlow()

    /** Copies made in this editor and not saved yet: removed again when replaced, or when the editor closes without saving. */
    private val unsavedPictures = mutableSetOf<String>()

    /** "Picture behind the alarm": copies the picture from the system photo picker and puts it on the draft. */
    fun choosePicture(uri: android.net.Uri) {
        if (_state.value.readOnly || _pictureBusy.value) return
        _pictureBusy.value = true
        viewModelScope.launch {
            val name = try { pictures.import(uri) } finally { _pictureBusy.value = false }
            if (name == null) {
                notices.trySend(EditNotice.PictureFailed)
                return@launch
            }
            val previous = _state.value.draft.ringBackground
            unsavedPictures += name
            update { it.copy(ringBackground = name) }
            if (_state.value.draft.ringBackground != name) forgetUnsaved(name) else if (previous != null) forgetUnsaved(previous)
        }
    }

    fun removePicture() {
        val previous = _state.value.draft.ringBackground ?: return
        update { it.copy(ringBackground = null) }
        if (_state.value.draft.ringBackground == null) forgetUnsaved(previous)
    }

    /** "Open an app when I dismiss it": [packageName], or null for none. */
    fun setAfterDismissApp(packageName: String?) {
        update { it.copy(afterDismissApp = packageName?.takeIf { p -> com.riyadm.wakenudge.domain.model.AppPackages.isValid(p) }) }
    }

    /** Deletes [name] if this editor made it and it was never saved; a saved picture is left to [RingPictureStore.deleteIfUnused]. */
    private fun forgetUnsaved(name: String) {
        if (unsavedPictures.remove(name)) appScope.launch { pictures.discard(name) }
    }

    /** What the level rules did or refused, to be said on screen. */
    val editNotices: Flow<EditNotice> = notices.receiveAsFlow()

    private val _stepsLeft = MutableStateFlow<Int?>(null)

    /** Protection steps still to do, for the line under Hard and No mercy; null until known. */
    val protectionStepsLeft: StateFlow<Int?> = _stepsLeft.asStateFlow()

    /** Read again each time the editor comes back, since every step is done in a Settings screen. */
    fun refreshProtection() = viewModelScope.launch {
        _stepsLeft.value = runCatching {
            val snapshot = health.snapshot()
            ProtectionPolicy.stepsLeft(
                ProtectionInputs(
                    sdkInt = android.os.Build.VERSION.SDK_INT,
                    overlayGranted = snapshot.canDrawOverlays,
                    notificationsOk = snapshot.postNotificationsGranted && snapshot.notificationsEnabled,
                    fullScreenOk = snapshot.fullScreenIntentAllowed,
                    batteryExempt = snapshot.ignoringBatteryOptimizations,
                    anyRehearsalFinished = rehearsals.anyFinished,
                    adminActive = admin.isActive(),
                    ringingOrSnoozed = false,
                ),
            )
        }.getOrNull()
    }

    private var upcomingJob: Job? = null

    private fun refreshUpcoming(alarm: Alarm) {
        // Each wheel step asks again; an older answer (a slow calendar lookup) must not land after a newer one.
        upcomingJob?.cancel()
        upcomingJob = viewModelScope.launch {
            val ctx = contextProvider.load().forAlarm(alarm.copy(enabled = true))
            // Five, for the pattern's "Next rings"; the time card shows the first three.
            val list = calculator.upcoming(alarm.copy(enabled = true), time.now(), ctx, count = 5)
            _state.value = _state.value.copy(upcoming = list)
        }
    }

    /** The user proved they are awake (sums, or the alarm's own mission); never lifts a lock while it rings or is snoozed. */
    fun overrideLock() {
        val s = _state.value
        if (s.lock?.canOverride == false) return
        _state.value = s.copy(lockOverridden = true)
    }

    /**
     * Saves the draft. [asNew] saves an alarm that was deleted meanwhile (see [SaveOutcome.Gone]) as a new one.
     *
     * The draft is compared with the alarm as it is stored now, not as it was when the editor opened: while the editor
     * was open the alarm may have rung and switched itself off, been switched off or skipped from a widget or a
     * notification, or deleted itself after use. Saving a label fix must not undo any of that.
     */
    suspend fun save(asNew: Boolean = false): SaveOutcome {
        if (busy || finished) return SaveOutcome.Busy
        busy = true
        try {
            val s = _state.value
            val d = s.draft
            val current = stored?.let { alarms.getAlarm(it.id) }
            if (stored != null && current == null && !asNew) return SaveOutcome.Gone
            // Setting a time or schedule means "ring for me" (enable) and replaces a pending "skip next"; fixing a typo
            // in the label of an alarm the user switched off must not quietly turn it back on.
            val scheduleChanged = current == null || current.hour != d.hour || current.minute != d.minute ||
                current.repeatDaysMask != d.repeatDaysMask || current.oneTimeEpochDay != d.oneTimeEpochDay ||
                !RepeatRule.samePattern(current, RepeatRule.normalized(d))
            val toSave = if (current == null) {
                d.copy(id = 0, enabled = true, skipEpochDay = null)
            } else {
                d.copy(
                    enabled = if (scheduleChanged) true else current.enabled,
                    skipEpochDay = if (scheduleChanged) null else current.skipEpochDay,
                )
            }
            // No way out needs a finished rehearsal of these very missions; changed missions bring the way out back.
            val checked = if (toSave.antiOversleep.wayOutRemoved && !isRehearsed(toSave)) {
                toSave.copy(antiOversleep = toSave.antiOversleep.copy(wayOutRemoved = false))
            } else toSave
            // The edit lock is checked against the alarm now: an editor opened at 06:25 is still locked at 06:50.
            return when (val result = actions.save(checked, overrideLock = s.lockOverridden)) {
                is ActionResult.Locked -> {
                    _state.value = _state.value.copy(lock = result.lock, lockOverridden = false)
                    SaveOutcome.Locked(result.lock)
                }
                is ActionResult.Done -> {
                    finished = true
                    saved = checked.copy(id = result.value)
                    handle.remove<String>(KEY_DRAFT)
                    settlePictures(kept = checked.ringBackground, replaced = current?.ringBackground)
                    SaveOutcome.Saved
                }
                ActionResult.NotFound -> SaveOutcome.Gone
            }
        } finally {
            busy = false
        }
    }

    suspend fun delete(): SaveOutcome {
        if (busy || finished) return SaveOutcome.Busy
        busy = true
        try {
            val s = _state.value
            // The stored alarm, not the draft: Undo on the list brings back what was saved, not unsaved edits.
            val stored = alarms.getAlarm(s.draft.id)
            return when (val r = actions.delete(s.draft.id, overrideLock = s.lockOverridden)) {
                is ActionResult.Locked -> {
                    _state.value = _state.value.copy(lock = r.lock, lockOverridden = false)
                    SaveOutcome.Locked(r.lock)
                }
                else -> {
                    if (r is ActionResult.Done) stored?.let(deletedRelay::post)
                    // The deleted alarm's own picture stays for Undo; RingPictureJanitor removes it once that is over.
                    settlePictures(kept = null, replaced = null)
                    finished = true
                    handle.remove<String>(KEY_DRAFT)
                    SaveOutcome.Saved
                }
            }
        } finally {
            busy = false
        }
    }

    /** After a save or a delete: copies made here and not kept go, and so does a picture the save replaced, unless shared. */
    private fun settlePictures(kept: String?, replaced: String?) {
        val unused = unsavedPictures - setOfNotNull(kept)
        unsavedPictures.clear()
        appScope.launch {
            unused.forEach { pictures.discard(it) }
            if (replaced != null && replaced != kept) pictures.deleteIfUnused(replaced)
        }
    }

    override fun onCleared() {
        soundPreviewer.stop()
        vibrator.stop()
        // Left without saving: the copies made here were never used.
        if (!finished) settlePictures(kept = null, replaced = null)
    }

    private companion object {
        const val KEY_DRAFT = "draft"
        const val KEY_SET_ASIDE = "set_aside"
    }
}
