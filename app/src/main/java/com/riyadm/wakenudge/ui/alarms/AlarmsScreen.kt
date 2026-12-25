package com.riyadm.wakenudge.ui.alarms

import androidx.compose.ui.semantics.heading
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalResources
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.BeachAccess
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.ui.components.AnimatedClockText
import com.riyadm.wakenudge.ui.components.topLevelInsets
import com.riyadm.wakenudge.ui.theme.Blobs
import com.riyadm.wakenudge.ui.theme.ClockType
import com.riyadm.wakenudge.ui.theme.PolygonShape
import com.riyadm.wakenudge.ui.theme.WakeMotion
import com.riyadm.wakenudge.ui.theme.pressScale
import com.riyadm.wakenudge.ui.theme.rememberInteractionSource
import com.riyadm.wakenudge.ui.util.Formatters
import com.riyadm.wakenudge.ui.util.rememberIs24Hour

/** Slim next-alarm banner: a stock-clock style time with one small detail line under it. */
private val HeroTime = ClockType.Card.copy(fontSize = 30.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp)
private val HeroSuffix = ClockType.CardSuffix.copy(fontSize = 15.sp, lineHeight = 18.sp)
private val HeroButtonPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)

@Composable
fun AlarmsScreen(
    onEditAlarm: (Long) -> Unit,
    onOpenSleep: () -> Unit,
    onOpenHealth: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGroups: () -> Unit,
    modifier: Modifier = Modifier,
    healthBadge: @Composable () -> Unit = {},
    healthBanner: @Composable () -> Unit = {},
    viewModel: AlarmsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val readiness by viewModel.readiness.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    // Looked at again on coming back (a fix is made in Settings) and whenever the next alarm or its time changes.
    androidx.lifecycle.compose.LifecycleResumeEffect(state.next?.alarm, state.next?.nextAt) {
        viewModel.refreshReadiness(state.next)
        onPauseOrDispose { }
    }
    val context = LocalContext.current
    val resources = LocalResources.current
    val is24 = rememberIs24Hour(state.settings.timeFormat)
    val is24Now by androidx.compose.runtime.rememberUpdatedState(is24)
    val locale = com.riyadm.wakenudge.ui.util.currentLocale()
    var napSheet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            snackbar.currentSnackbarData?.dismiss()
            when (event) {
                is AlarmsEvent.Locked -> snackbar.showSnackbar(com.riyadm.wakenudge.ui.util.LockText.message(resources, event.lock))
                is AlarmsEvent.Skipped -> snackbar.showSnackbar(
                    resources.getString(if (event.epochDay == null) R.string.snackbar_switched_off else R.string.snackbar_skipped),
                )
                is AlarmsEvent.TurnedOn -> {
                    // "In 9 h 40 min" reads as part of the sentence: "Alarm on. Rings in 9 h 40 min."
                    val whenText = event.ringsAt?.let { Formatters.untilText(context, System.currentTimeMillis(), it).replaceFirstChar { c -> c.lowercaseChar() } }
                    val text = when {
                        event.groupTurnedOn != null && whenText != null -> resources.getString(R.string.snackbar_on_with_group, whenText, event.groupTurnedOn)
                        whenText != null -> resources.getString(R.string.snackbar_on, whenText)
                        else -> null
                    }
                    if (text != null) snackbar.showSnackbar(text)
                }
                is AlarmsEvent.Paused -> {
                    val result = snackbar.showSnackbar(
                        message = resources.getString(R.string.snackbar_paused),
                        actionLabel = resources.getString(R.string.snackbar_undo),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoPause(event.previous)
                }
                is AlarmsEvent.ProfileOnly -> {
                    val result = snackbar.showSnackbar(
                        message = resources.getString(R.string.snackbar_profile_only, event.name),
                        actionLabel = resources.getString(R.string.snackbar_undo),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoProfileOnly(event.previous)
                }
                is AlarmsEvent.Duplicated -> {
                    val result = snackbar.showSnackbar(
                        message = resources.getString(R.string.snackbar_duplicated),
                        actionLabel = resources.getString(R.string.snackbar_edit),
                    )
                    if (result == SnackbarResult.ActionPerformed) onEditAlarm(event.id)
                }
                is AlarmsEvent.Deleted -> {
                    val result = snackbar.showSnackbar(
                        message = resources.getString(R.string.snackbar_deleted),
                        actionLabel = resources.getString(R.string.snackbar_undo),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete(event.alarm)
                }
                is AlarmsEvent.NapSet -> {
                    val result = snackbar.showSnackbar(
                        message = resources.getString(R.string.nap_snackbar, TimeText.format(event.hour, event.minute, is24Now, locale)),
                        actionLabel = resources.getString(R.string.snackbar_undo),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoNap(event.id)
                }
            }
        }
    }

    if (napSheet) {
        NapSheet(
            is24 = is24,
            ringsAt = viewModel::napRingsAt,
            onStart = { minutes, label ->
                napSheet = false
                viewModel.startNap(minutes, label)
            },
            onDismiss = { napSheet = false },
        )
    }

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = topLevelInsets(),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.alarms_title)) },
                scrollBehavior = scroll,
                actions = {
                    IconButton(onClick = onOpenSleep) { Icon(Icons.Outlined.Bedtime, stringResource(R.string.cd_sleep_planner)) }
                    IconButton(onClick = onOpenHealth) {
                        Box { Icon(Icons.Outlined.MonitorHeart, stringResource(R.string.cd_alarm_health)); healthBadge() }
                    }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, stringResource(R.string.cd_settings)) }
                },
            )
        },
        floatingActionButton = {
            // Nap sits level with Add, in the band the list already keeps clear below its last card.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                NapButton(onClick = { napSheet = true })
                val interaction = rememberInteractionSource()
                FloatingActionButton(
                    onClick = { onEditAlarm(0) },
                    interactionSource = interaction,
                    shape = PolygonShape(Blobs.Cookie),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                    modifier = Modifier.size(84.dp).pressScale(interaction, 0.9f),
                ) { Icon(Icons.Filled.Add, stringResource(R.string.alarms_add), Modifier.size(32.dp)) }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) {
            Box(Modifier.fillMaxSize())
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 2.dp, bottom = 104.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "health-banner") { healthBanner() }
            item(key = "hero") {
                NextAlarmHero(
                    state = state,
                    readiness = readiness,
                    onResume = { viewModel.setVacation(false) },
                    onStartVacation = { viewModel.setVacation(true, null) },
                )
            }
            if (!state.settings.levelsCardSeen && state.items.isNotEmpty()) {
                item(key = "levels-card") { LevelsCard(onDismiss = viewModel::dismissLevelsCard) }
            }
            if (state.groups.isNotEmpty()) {
                item(key = "groups") {
                    GroupStrip(
                        state = state,
                        onSelect = viewModel::setFilter,
                        onToggleGroup = viewModel::setGroupEnabled,
                        onProfileOnly = viewModel::activateProfileOnly,
                        onManage = onOpenGroups,
                    )
                }
            }
            if (state.items.isEmpty()) {
                item(key = "empty") { EmptyAlarms(filtered = state.filterGroupId != null) }
            } else {
                items(state.items, key = { it.alarm.id }) { item ->
                    AlarmCard(
                        item = item,
                        settings = state.settings,
                        now = state.now,
                        onClick = { onEditAlarm(item.alarm.id) },
                        onToggle = { viewModel.toggle(item, it) },
                        onSkipNext = { viewModel.skipNext(item) },
                        onClearSkip = { viewModel.clearSkip(item) },
                        onDuplicate = { viewModel.duplicate(item) },
                        onDelete = { viewModel.delete(item) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            if (state.groups.isEmpty() && state.items.isNotEmpty()) {
                item(key = "groups-hint") {
                    TextButton(onClick = onOpenGroups, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.FolderSpecial, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.groups_create_hint))
                    }
                }
            }
        }
    }
}

@Composable
private fun NextAlarmHero(state: AlarmsUiState, readiness: NextReadiness?, onResume: () -> Unit, onStartVacation: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    // A vacation whose resume day has arrived no longer pauses anything, whatever the stored flag still says.
    val vacation = state.settings.vacation.let { it.copy(enabled = it.activeOn(state.now.toLocalDate().toEpochDay())) }
    val is24 = rememberIs24Hour(state.settings.timeFormat)
    val container = if (vacation.enabled) scheme.tertiaryContainer else scheme.primaryContainer
    val content = if (vacation.enabled) scheme.onTertiaryContainer else scheme.onPrimaryContainer
    val next = state.next

    Surface(
        color = container,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().animateContentSize(WakeMotion.defaultSpatial()),
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                vacation.enabled -> {
                    Icon(Icons.Outlined.BeachAccess, null, tint = content, modifier = Modifier.size(22.dp))
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(stringResource(R.string.alarms_vacation_on), style = MaterialTheme.typography.titleSmall, color = content)
                        Text(
                            vacation.resumeEpochDay?.let { stringResource(R.string.alarms_vacation_until, Formatters.dateShort(java.time.LocalDate.ofEpochDay(it))) }
                                ?: stringResource(R.string.alarms_vacation_indefinite),
                            style = MaterialTheme.typography.bodySmall, color = content.copy(alpha = 0.85f),
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    TextButton(
                        onClick = onResume,
                        contentPadding = HeroButtonPadding,
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                    ) { Text(stringResource(R.string.alarms_resume)) }
                }
                next == null -> {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.alarms_next_title), style = MaterialTheme.typography.labelMedium, color = content.copy(alpha = 0.8f))
                        Text(stringResource(R.string.alarms_none), style = MaterialTheme.typography.titleMedium, color = content)
                        Text(
                            stringResource(R.string.alarms_none_hint), style = MaterialTheme.typography.bodySmall,
                            color = content.copy(alpha = 0.8f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    PauseAllButton(onStartVacation, content)
                }
                else -> {
                    val at = next.nextAt!!
                    val (digits, suffix) = TimeText.parts(at.toLocalTime(), is24)
                    // The evening check's answer for this alarm, at any time of day: "Ready", or what to fix.
                    val check = readiness?.takeIf { it.alarmId == next.alarm.id && it.at == at.toInstant().toEpochMilli() }
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            AnimatedClockText(digits, HeroTime, color = content)
                            if (suffix.isNotEmpty()) {
                                Text(suffix, style = HeroSuffix, color = content, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
                            }
                            if (next.alarm.label.isNotBlank()) {
                                Text(
                                    next.alarm.label, style = MaterialTheme.typography.bodyMedium,
                                    color = content.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.alarms_next_title) + " · " +
                                Formatters.untilText(context, state.now.toInstant().toEpochMilli(), at.toInstant().toEpochMilli()) +
                                " · " + Formatters.relativeDay(context, at, state.now),
                            style = MaterialTheme.typography.bodySmall, color = content.copy(alpha = 0.85f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (check != null) {
                            val problem = check.problem
                            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (problem == null) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null,
                                    tint = if (problem == null) content else scheme.error, modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    if (problem == null) stringResource(R.string.alarms_ready)
                                    else stringResource(R.string.alarms_problem, com.riyadm.wakenudge.engine.notify.tonightProblemLine(context, problem)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (problem == null) content.copy(alpha = 0.85f) else scheme.error,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                    }
                    PauseAllButton(onStartVacation, content)
                }
            }
        }
    }
}

@Composable
private fun PauseAllButton(onClick: () -> Unit, contentColor: androidx.compose.ui.graphics.Color) {
    TextButton(
        onClick = onClick,
        contentPadding = HeroButtonPadding,
        colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
    ) { Text(stringResource(R.string.alarms_pause_all), style = MaterialTheme.typography.labelMedium) }
}

/** Shown once to someone who had alarms before levels existed; a new install meets them in onboarding instead. */
@Composable
private fun LevelsCard(onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.secondaryContainer, shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
            Text(
                stringResource(R.string.levels_card_title), style = MaterialTheme.typography.titleMedium, color = scheme.onSecondaryContainer,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.levels_card_body), style = MaterialTheme.typography.bodyMedium, color = scheme.onSecondaryContainer,
                modifier = Modifier.padding(top = 4.dp, end = 8.dp),
            )
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.levels_card_dismiss)) }
        }
    }
}

@Composable
private fun GroupStrip(
    state: AlarmsUiState,
    onSelect: (Long?) -> Unit,
    onToggleGroup: (Long, Boolean) -> Unit,
    onProfileOnly: (Long) -> Unit,
    onManage: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = state.filterGroupId == null, onClick = { onSelect(null) },
                    label = { Text(stringResource(R.string.filter_all)) },
                )
            }
            items(state.groups, key = { it.id }) { g ->
                FilterChip(
                    selected = state.filterGroupId == g.id, onClick = { onSelect(g.id) },
                    label = { Text(g.name) },
                )
            }
            item {
                androidx.compose.material3.AssistChip(
                    onClick = onManage,
                    label = { Text(stringResource(R.string.groups_manage)) },
                    leadingIcon = { Icon(Icons.Outlined.FolderSpecial, null, Modifier.size(18.dp)) },
                )
            }
        }
        val selected = state.groups.firstOrNull { it.id == state.filterGroupId }
        if (selected != null) {
            val count = state.items.size
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(selected.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        pluralStringResource(R.plurals.group_alarm_count, count, count),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onProfileOnly(selected.id) }) { Text(stringResource(R.string.group_only_this)) }
                Switch(
                    checked = selected.enabled, onCheckedChange = { onToggleGroup(selected.id, it) },
                    modifier = Modifier.semantics { contentDescription = selected.name },
                )
            }
        }
    }
}

@Composable
private fun EmptyAlarms(filtered: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(120.dp).clip(PolygonShape(Blobs.Sunny)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Bedtime, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(if (filtered) R.string.empty_group_title else R.string.empty_alarms_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            stringResource(if (filtered) R.string.empty_group_body else R.string.empty_alarms_body),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, start = 24.dp, end = 24.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
