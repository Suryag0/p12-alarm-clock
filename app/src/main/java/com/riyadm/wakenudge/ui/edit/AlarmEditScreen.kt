package com.riyadm.wakenudge.ui.edit

import com.riyadm.wakenudge.ui.components.SelectableFrom
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import androidx.compose.ui.platform.LocalResources
import com.riyadm.wakenudge.ui.util.currentLocale
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.riyadm.wakenudge.domain.model.Hardness
import com.riyadm.wakenudge.domain.model.HardnessPresets
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.ui.util.LockText
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.ui.components.AlarmTimePicker
import com.riyadm.wakenudge.ui.components.ClockDialPicker
import com.riyadm.wakenudge.ui.components.ConfirmDialog
import com.riyadm.wakenudge.ui.components.DayChip
import com.riyadm.wakenudge.ui.components.SectionTitle
import com.riyadm.wakenudge.ui.components.SettingsGroup
import com.riyadm.wakenudge.ui.components.TimeEntryDialog
import com.riyadm.wakenudge.ui.components.ValueRow
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import com.riyadm.wakenudge.ui.util.Formatters
import com.riyadm.wakenudge.ui.util.rememberIs24Hour
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.launch

/** Slots for the mission editors, supplied by the navigation layer so this screen stays free of mission internals. */
class MissionSlots(
    val missions: @Composable (alarm: Alarm, enabled: Boolean, onChange: ((Alarm) -> Alarm) -> Unit) -> Unit,
    val snoozeMissions: @Composable (alarm: Alarm, enabled: Boolean, onChange: ((Alarm) -> Alarm) -> Unit) -> Unit,
)

@Composable
fun AlarmEditScreen(
    onClose: () -> Unit,
    missionSlots: MissionSlots,
    modifier: Modifier = Modifier,
    onOpenProtection: () -> Unit = {},
    viewModel: AlarmEditViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haptics = LocalWakeHaptics.current

    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showOverride by remember { mutableStateOf(false) }
    var afterSave by remember { mutableStateOf<AlarmEditViewModel.AfterSave?>(null) }
    val screenReader = com.riyadm.wakenudge.missions.ui.rememberScreenReaderOn()
    val expanded = rememberExpandedCategories()
    var missionOpen by rememberSaveable { mutableStateOf(false) }
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    var confirmNoMercy by remember { mutableStateOf(false) }
    val stepsLeft by viewModel.protectionStepsLeft.collectAsStateWithLifecycle()
    val pictureBusy by viewModel.pictureBusy.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refreshProtection()
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) {
        viewModel.editNotices.collect { notice ->
            snackbar.showSnackbar(
                when (notice) {
                    is EditNotice.Moved -> resources.getString(if (notice.to == Hardness.EASY) R.string.level_moved_easy else R.string.level_moved_normal)
                    is EditNotice.NeedsMission -> resources.getString(R.string.level_needs_mission, resources.getString(levelName(notice.level)))
                    EditNotice.MissionsSetAside -> resources.getString(R.string.level_easy_removes)
                    EditNotice.PictureFailed -> resources.getString(R.string.extras_picture_failed)
                },
                withDismissAction = true,
            )
        }
    }

    BackHandler(enabled = state.dirty) { confirmDiscard = true }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (state.isNew) R.string.edit_title_new else R.string.edit_title)) },
                navigationIcon = {
                    IconButton(onClick = { if (state.dirty) confirmDiscard = true else onClose() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cd_back))
                    }
                },
                actions = {
                    if (!state.isNew) {
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.action_delete)) }
                    }
                    Button(
                        enabled = state.loaded && !state.readOnly,
                        onClick = {
                            scope.launch {
                                when (val r = viewModel.save()) {
                                    SaveOutcome.Saved -> {
                                        haptics.confirm()
                                        // Warned about, never refused: the alarm is saved either way.
                                        val after = viewModel.afterSave(screenReader)
                                        if (after?.worthShowing == true) afterSave = after else onClose()
                                    }
                                    is SaveOutcome.Locked -> snackbar.showSnackbar(LockText.message(resources, r.lock))
                                    SaveOutcome.Gone -> {
                                        val choice = snackbar.showSnackbar(
                                            resources.getString(R.string.edit_alarm_gone),
                                            actionLabel = resources.getString(R.string.edit_save_as_new),
                                            withDismissAction = true,
                                        )
                                        if (choice == SnackbarResult.ActionPerformed && viewModel.save(asNew = true) == SaveOutcome.Saved) {
                                            haptics.confirm()
                                            onClose()
                                        }
                                    }
                                    SaveOutcome.Busy -> Unit
                                }
                            }
                        },
                        modifier = Modifier.padding(end = 12.dp),
                    ) { Text(stringResource(R.string.action_save)) }
                },
            )
        },
    ) { padding ->
        if (!state.loaded) {
            Box(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }
        val alarm = state.draft
        val enabled = !state.readOnly
        val update = viewModel::update
        val is24 = rememberIs24Hour(settings.timeFormat)
        val firstDay = settings.firstDayOfWeek(WeekFields.of(currentLocale()).firstDayOfWeek)
        val level = HardnessPresets.levelOf(alarm)

        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 48.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val lock = state.lock
            if (lock != null && !state.lockOverridden) {
                item { LockBanner(lock, byMission = alarm.overridesLockByMission, onUnlock = { showOverride = true }) }
            }
            // The main editor, in order: label, time, repeat, how hard, mission, sound. Everything else is in More options.
            item {
                OutlinedTextField(
                    value = alarm.label,
                    onValueChange = { v -> if (v.length <= 60) update { it.copy(label = v) } },
                    label = { Text(stringResource(R.string.edit_label)) },
                    singleLine = true,
                    enabled = enabled,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
            }
            item { TimeCard(alarm, state.upcoming, is24, enabled, update) }
            item {
                ScheduleCard(
                    alarm, firstDay, enabled, update, state.upcoming,
                    onEveryWeeks = viewModel::setRepeatEveryWeeks, onCycle = viewModel::setCycle, onStart = viewModel::setRepeatStart,
                )
            }
            item(key = "how-hard") {
                HowHardCard(
                    selected = level,
                    enabled = enabled,
                    onPick = { picked ->
                        if (picked == Hardness.NO_MERCY && !settings.noMercyConfirmed) confirmNoMercy = true else viewModel.pickLevel(picked)
                    },
                    stepsLeft = stepsLeft,
                    onOpenProtection = onOpenProtection,
                )
            }
            item(key = "mission") {
                CategoryCard(
                    icon = Icons.Outlined.TaskAlt,
                    title = stringResource(R.string.edit_mission_row),
                    summary = missionSummary(alarm),
                    expanded = missionOpen,
                    onToggle = { missionOpen = !missionOpen },
                ) { missionSlots.missions(alarm, enabled, update) }
            }
            item(key = "sound") { SoundRow(alarm, enabled, viewModel.soundPreviewer, update) }
            item(key = "more") {
                CategoryCard(
                    icon = Icons.Outlined.Tune,
                    title = stringResource(R.string.edit_more_options),
                    summary = stringResource(R.string.edit_more_options_hint),
                    expanded = moreOpen,
                    onToggle = { moreOpen = !moreOpen },
                ) {}
            }
            if (moreOpen) {
                alarmCategories(
                    alarm = alarm, enabled = enabled, expanded = expanded,
                    options = CategoryOptions(missionSlots = missionSlots, protection = ProtectionLink(viewModel::isRehearsed, onOpenProtection), groups = groups),
                    vibrator = viewModel.vibrator, onChange = update,
                )
                item(key = "extras") {
                    AlarmExtrasCard(
                        alarm = alarm, enabled = enabled, pictures = viewModel.pictures, apps = viewModel.apps,
                        pictureBusy = pictureBusy,
                        onPicture = viewModel::choosePicture,
                        onRemovePicture = viewModel::removePicture,
                        onApp = viewModel::setAfterDismissApp,
                    )
                }
            }
        }
    }

    if (confirmNoMercy) {
        ConfirmDialog(
            title = stringResource(R.string.level_no_mercy_title),
            text = stringResource(R.string.level_no_mercy_body),
            confirmLabel = stringResource(R.string.level_no_mercy_confirm),
            onConfirm = { confirmNoMercy = false; viewModel.confirmNoMercy() },
            onDismiss = { confirmNoMercy = false },
        )
    }
    if (confirmDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.edit_discard_title),
            text = stringResource(R.string.edit_discard_body),
            confirmLabel = stringResource(R.string.edit_discard),
            onConfirm = onClose,
            onDismiss = { confirmDiscard = false },
            destructive = true,
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.edit_delete_title),
            text = stringResource(R.string.edit_delete_body),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                scope.launch {
                    when (val r = viewModel.delete()) {
                        SaveOutcome.Saved, SaveOutcome.Gone -> onClose()
                        is SaveOutcome.Locked -> {
                            confirmDelete = false
                            snackbar.showSnackbar(LockText.message(resources, r.lock))
                        }
                        SaveOutcome.Busy -> Unit
                    }
                }
            },
            onDismiss = { confirmDelete = false },
            destructive = true,
        )
    }
    afterSave?.let { after ->
        PreflightDialog(
            after,
            onRehearse = {
                val armed = viewModel.rehearseSaved()
                android.widget.Toast.makeText(
                    context, resources.getString(if (armed) R.string.protection_rehearsal_armed else R.string.protection_rehearsal_failed), android.widget.Toast.LENGTH_LONG,
                ).show()
                afterSave = null
                onClose()
            },
            onDone = { afterSave = null; onClose() },
        )
    }
    if (showOverride && state.lock?.canOverride == true) {
        val alarm = state.draft
        if (alarm.overridesLockByMission) {
            EditLockMissionOverride(alarm, onSolved = viewModel::overrideLock, onDismiss = { showOverride = false })
        } else {
            EditLockOverrideDialog(onSolved = viewModel::overrideLock, onDismiss = { showOverride = false })
        }
    }
}

@Composable
private fun LockBanner(lock: com.riyadm.wakenudge.domain.scheduling.EditLock, byMission: Boolean, onUnlock: () -> Unit) {
    val resources = LocalResources.current
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.lock_banner_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(
                    if (lock.whileRinging) stringResource(R.string.lock_banner_body_ringing)
                    else stringResource(R.string.lock_banner_body, LockText.duration(resources, lock.minutes)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            // While it rings or is snoozed nothing lifts the lock: the ring itself is how it ends.
            if (lock.canOverride) {
                TextButton(onClick = onUnlock) { Text(stringResource(if (byMission) R.string.lock_banner_unlock_mission else R.string.lock_banner_unlock)) }
            }
        }
    }
}

@Composable
private fun TimeCard(alarm: Alarm, upcoming: List<java.time.ZonedDateTime>, is24: Boolean, enabled: Boolean, update: ((Alarm) -> Alarm) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // P12: three ways to set the time, switchable right here in the editor: scroll wheels, a round clock dial
    // (drag the hour / minute hand) and a typed time. Not remembered across screens on purpose: a fresh editor
    // opens on the wheels, as before, and the switcher is always visible.
    var mode by remember { mutableStateOf(TimeMode.SCROLL) }
    var typing by remember { mutableStateOf(false) }
    val setTime: (Int, Int) -> Unit = { h, m -> if (enabled) update { it.copy(hour = h, minute = m) } }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(36.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 16.dp, horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TimeModeChip(stringResource(R.string.time_mode_scroll), TimeMode.SCROLL, mode, enabled) { mode = it }
                TimeModeChip(stringResource(R.string.time_mode_dial), TimeMode.DIAL, mode, enabled) { mode = it }
                TimeModeChip(stringResource(R.string.time_mode_type), TimeMode.TYPE, mode, enabled) { mode = it }
            }
            when (mode) {
                TimeMode.SCROLL -> AlarmTimePicker(alarm.hour, alarm.minute, is24, onChange = setTime, enabled = enabled, modifier = Modifier.padding(top = 4.dp))
                TimeMode.DIAL -> ClockDialPicker(alarm.hour, alarm.minute, is24, onChange = setTime, enabled = enabled)
                TimeMode.TYPE -> {
                    // The typed time keeps the big wheels visible (read-only) so the time being set is always shown;
                    // the same Material dialog used before opens straight away and reports back here.
                    AlarmTimePicker(alarm.hour, alarm.minute, is24, onChange = setTime, enabled = false, modifier = Modifier.padding(top = 4.dp))
                    TextButton(onClick = { typing = true }, enabled = enabled) {
                        Icon(Icons.Outlined.Edit, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.picker_type_time))
                    }
                }
            }
            val first = upcoming.firstOrNull()
            val now = java.time.ZonedDateTime.now()
            Text(
                text = if (first != null) {
                    Formatters.untilText(context, now.toInstant().toEpochMilli(), first.toInstant().toEpochMilli()) + "  ·  " + Formatters.relativeDay(context, first, now)
                } else stringResource(R.string.edit_never_rings),
                style = MaterialTheme.typography.titleMedium,
                // "Will not ring" is a problem to fix before saving, not information.
                color = if (first != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (upcoming.size > 1) {
                Text(
                    upcoming.take(3).drop(1).joinToString("  ·  ") { Formatters.dayAndDate(it) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    // In TYPE mode the dialog opens by itself each time the mode is picked (or the editor opens on a draft that
    // had it); dismissing it sets typing = false and the "Type time" button reopens it.
    LaunchedEffect(mode) { if (mode == TimeMode.TYPE) typing = true }
    if (typing) {
        TimeEntryDialog(alarm.hour, alarm.minute, is24, onConfirm = { h, m -> setTime(h, m); typing = false }, onDismiss = { typing = false })
    }
}

/** How the editor's time is set: the scrolling wheels, the round dial, or a typed time. */
private enum class TimeMode { SCROLL, DIAL, TYPE }

@Composable
private fun TimeModeChip(label: String, value: TimeMode, current: TimeMode, enabled: Boolean, onPick: (TimeMode) -> Unit) {
    FilterChip(
        selected = current == value,
        onClick = { onPick(value) },
        enabled = enabled,
        label = { Text(label) },
    )
}

@Composable
private fun ScheduleCard(
    alarm: Alarm,
    firstDay: DayOfWeek,
    enabled: Boolean,
    update: ((Alarm) -> Alarm) -> Unit,
    upcoming: List<java.time.ZonedDateTime>,
    onEveryWeeks: (Int) -> Unit,
    onCycle: (Int, Int) -> Unit,
    onStart: (LocalDate) -> Unit,
) {
    val haptics = LocalWakeHaptics.current
    var picking by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.edit_repeat), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            // Days on, days off uses every day, so the weekday chips and presets would only mislead; the Pattern row leads back.
            val cycle = RepeatRule.of(alarm) is RepeatRule.Pattern.Cycle
            if (!cycle) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Formatters.orderedDays(firstDay).forEach { day ->
                    DayChip(
                        label = day.getDisplayName(TextStyle.NARROW, currentLocale()),
                        fullName = day.getDisplayName(TextStyle.FULL, currentLocale()),
                        selected = alarm.repeatsOn(day),
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        onToggle = { on ->
                            update {
                                val mask = if (on) it.repeatDaysMask or (1 shl (day.value - 1)) else it.repeatDaysMask and (1 shl (day.value - 1)).inv()
                                RepeatRule.normalized(it.copy(repeatDaysMask = mask, oneTimeEpochDay = if (mask != 0) null else it.oneTimeEpochDay))
                            }
                        },
                    )
                }
            }
            if (!cycle) androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PresetChip(R.string.repeat_once, alarm.repeatDaysMask == 0, enabled) { update { RepeatRule.normalized(it.copy(repeatDaysMask = 0)) } }
                PresetChip(R.string.repeat_weekdays, alarm.repeatDaysMask == Alarm.WEEKDAYS_MASK, enabled) { update { it.copy(repeatDaysMask = Alarm.WEEKDAYS_MASK, oneTimeEpochDay = null) } }
                PresetChip(R.string.repeat_weekends, alarm.repeatDaysMask == Alarm.WEEKEND_MASK, enabled) { update { it.copy(repeatDaysMask = Alarm.WEEKEND_MASK, oneTimeEpochDay = null) } }
                PresetChip(R.string.repeat_every_day, alarm.repeatDaysMask == Alarm.EVERY_DAY_MASK, enabled) { update { it.copy(repeatDaysMask = Alarm.EVERY_DAY_MASK, oneTimeEpochDay = null) } }
            }
            if (alarm.isRepeating) {
                RepeatPatternRows(alarm, upcoming, enabled, onEveryWeeks, onCycle, onStart)
            }
            if (!alarm.isRepeating) {
                SettingsGroup {
                    item { shape ->
                        ValueRow(
                            title = stringResource(R.string.edit_date),
                            value = alarm.oneTimeDate?.let { Formatters.dateShort(it) } ?: stringResource(R.string.edit_date_next),
                            icon = Icons.Outlined.CalendarMonth, shape = shape, enabled = enabled, onClick = { haptics.tick(); picking = true },
                        )
                    }
                }
            }
        }
    }
    if (picking) {
        val today = LocalDate.now()
        val initial = maxOf(alarm.oneTimeDate ?: today, today).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        val state = rememberDatePickerState(initialSelectedDateMillis = initial, selectableDates = remember(today) { SelectableFrom(today.toEpochDay()) })
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        val date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        update { it.copy(oneTimeEpochDay = date.toEpochDay()) }
                    }
                    picking = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { update { it.copy(oneTimeEpochDay = null) }; picking = false }) { Text(stringResource(R.string.edit_date_clear)) }
                    TextButton(onClick = { picking = false }) { Text(stringResource(R.string.action_cancel)) }
                }
            },
        ) { DatePicker(state) }
    }
}

@Composable
private fun PresetChip(label: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val haptics = LocalWakeHaptics.current
    FilterChip(selected = selected, enabled = enabled, onClick = { haptics.tick(); onClick() }, label = { Text(stringResource(label)) })
}
