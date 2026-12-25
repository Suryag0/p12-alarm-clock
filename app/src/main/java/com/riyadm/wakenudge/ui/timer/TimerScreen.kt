package com.riyadm.wakenudge.ui.timer

import androidx.compose.ui.platform.LocalResources
import com.riyadm.wakenudge.ui.util.spokenDuration
import com.riyadm.wakenudge.ui.util.rememberIs24Hour
import com.riyadm.wakenudge.ui.components.ConfirmDialog
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.domain.model.CountdownTimer
import com.riyadm.wakenudge.domain.model.TimerState
import com.riyadm.wakenudge.ui.components.AnimatedClockText
import com.riyadm.wakenudge.ui.components.topLevelInsets
import com.riyadm.wakenudge.ui.theme.Blobs
import com.riyadm.wakenudge.ui.theme.ClockType
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import com.riyadm.wakenudge.ui.theme.PolygonShape
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

private val Presets = listOf(1, 3, 5, 10, 15, 30, 45, 60)

/** Compact list-row readout: the stock-clock look, so several timers fit on one screen. */
private val TimerReadout = ClockType.Readout.copy(fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-1).sp)

@Composable
fun TimerScreen(modifier: Modifier = Modifier, viewModel: TimerViewModel = hiltViewModel()) {
    val timers by viewModel.timers.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val is24 = rememberIs24Hour(settings.timeFormat)
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var creating by remember { mutableStateOf(false) }
    // A timer that is counting (or paused part-way) is asked about before it goes: Delete sits right under Pause.
    var confirmDelete by remember { mutableStateOf<CountdownTimer?>(null) }
    val list = timers

    // Tick only while something is counting down; the screen is otherwise static.
    val anyRunning = list?.any { it.state == TimerState.RUNNING } == true
    val now by produceState(System.currentTimeMillis(), anyRunning) {
        while (anyRunning) {
            value = System.currentTimeMillis()
            delay(100)
        }
        value = System.currentTimeMillis()
    }

    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = topLevelInsets(),
        topBar = { LargeTopAppBar(title = { Text(stringResource(R.string.timer_title)) }, scrollBehavior = scroll) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { creating = true },
                shape = PolygonShape(Blobs.Cookie),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(84.dp),
            ) { Icon(Icons.Filled.Add, stringResource(R.string.timer_new), Modifier.size(32.dp)) }
        },
    ) { padding ->
        if (list == null) {
            Box(Modifier.fillMaxSize())
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 2.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (list.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.timer_quick_start), style = MaterialTheme.typography.titleMedium)
                    }
                }
                item {
                    androidx.compose.foundation.layout.FlowRow(
                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Presets.forEach { minutes ->
                            AssistChip(
                                onClick = { viewModel.create(minutes * 60_000L, "", true) },
                                label = { Text(stringResource(R.string.unit_minutes, minutes)) },
                            )
                        }
                    }
                }
            }
            items(list, key = { it.id }) { timer ->
                TimerCard(
                    timer = timer, now = now, is24 = is24,
                    onStart = { viewModel.start(timer.id) },
                    onPause = { viewModel.pause(timer.id) },
                    onReset = { viewModel.reset(timer.id) },
                    onAddMinute = { viewModel.addMinute(timer.id) },
                    onDelete = { if (timer.state == TimerState.IDLE) viewModel.delete(timer.id) else confirmDelete = timer },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
    confirmDelete?.let { timer ->
        val left = ((timer.remainingAt(System.currentTimeMillis()) + 999) / 1000) * 1000
        ConfirmDialog(
            title = stringResource(R.string.timer_delete_title),
            text = stringResource(R.string.timer_delete_body, TimeText.clockDuration(left)),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = { viewModel.delete(timer.id); confirmDelete = null },
            onDismiss = { confirmDelete = null },
            destructive = true,
        )
    }
    if (creating) {
        NewTimerSheet(
            onCreate = { ms, label, start -> viewModel.create(ms, label, start); creating = false },
            onDismiss = { creating = false },
        )
    }
}

@Composable
private fun TimerCard(
    timer: CountdownTimer,
    now: Long,
    is24: Boolean,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onReset: () -> Unit,
    onAddMinute: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val remaining = timer.remainingAt(now)
    val running = timer.state == TimerState.RUNNING
    val paused = timer.state == TimerState.PAUSED
    val ringing = timer.state == TimerState.RINGING
    // Ceil to whole seconds so the display reads 00:01 until the very moment the timer is done.
    val shown = ((remaining + 999) / 1000) * 1000
    val resources = LocalResources.current
    val spoken = spokenDuration(resources, shown)
    // Never started (or reset): the button starts it; "Resume" would be odd for a timer that has not run yet.
    val fresh = !running && remaining >= timer.durationMs

    val container = when {
        ringing -> scheme.errorContainer
        running -> scheme.primaryContainer
        else -> scheme.surfaceContainerHigh
    }
    val timeColor = when {
        ringing -> scheme.onErrorContainer
        running -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    val detailColor = when {
        ringing -> scheme.onErrorContainer
        running -> scheme.onPrimaryContainer.copy(alpha = 0.8f)
        else -> scheme.onSurfaceVariant
    }
    val endText = if (running && timer.endsAtMillis > 0) {
        TimeText.format(Instant.ofEpochMilli(timer.endsAtMillis).atZone(ZoneId.systemDefault()).toLocalTime(), is24)
    } else null
    val statusText = when {
        ringing -> stringResource(R.string.ring_timer_done)
        paused -> stringResource(R.string.notif_timer_paused, TimeText.clockDuration(shown))
        else -> endText
    }

    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = container) {
        Row(
            Modifier.padding(start = 14.dp, end = 2.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    AnimatedClockText(TimeText.clockDuration(shown), TimerReadout, color = timeColor, spokenText = spoken)
                    if (timer.label.isNotBlank()) {
                        Text(
                            timer.label, style = MaterialTheme.typography.bodyMedium, color = detailColor,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp).weight(1f, fill = false),
                        )
                    }
                }
                if (statusText != null) {
                    Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (endText != null) {
                            Icon(Icons.Outlined.Schedule, null, tint = detailColor, modifier = Modifier.size(13.dp))
                        }
                        Text(
                            text = statusText,
                            style = if (ringing) MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.bodySmall,
                            color = detailColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = if (endText != null) 4.dp else 0.dp),
                        )
                    }
                }
            }
            FilledTonalIconButton(
                onClick = if (running) onPause else onStart,
                modifier = Modifier.size(48.dp),
                colors = if (ringing) {
                    IconButtonDefaults.filledTonalIconButtonColors(containerColor = scheme.error, contentColor = scheme.onError)
                } else {
                    IconButtonDefaults.filledTonalIconButtonColors()
                },
            ) {
                Icon(
                    if (running) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (running) R.string.action_pause else if (fresh) R.string.action_start else R.string.action_resume),
                    Modifier.size(26.dp),
                )
            }
            TimerMenu(onReset = onReset, onAddMinute = onAddMinute, onDelete = onDelete)
        }
    }
}

@Composable
private fun TimerMenu(onReset: () -> Unit, onAddMinute: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.cd_more_options)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_reset)) },
                leadingIcon = { Icon(Icons.Outlined.Replay, null) },
                onClick = { open = false; onReset() },
            )
            // Says "Add 1 minute" to a screen reader instead of "+1:00".
            val addMinute = stringResource(R.string.cd_add_minute)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_add_minute)) },
                leadingIcon = { Icon(Icons.Filled.Add, null) },
                onClick = { open = false; onAddMinute() },
                modifier = Modifier.semantics { contentDescription = addMinute },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_delete)) },
                leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                onClick = { open = false; onDelete() },
            )
        }
    }
}

/** A calculator-style duration entry: digits shift in from the right, like the system clock apps. */
@Composable
private fun NewTimerSheet(onCreate: (Long, String, Boolean) -> Unit, onDismiss: () -> Unit) {
    val haptics = LocalWakeHaptics.current
    var digits by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    val padded = digits.padStart(6, '0')
    val h = padded.substring(0, 2).toInt()
    val m = padded.substring(2, 4).toInt()
    val s = padded.substring(4, 6).toInt()
    val totalMs = ((h * 60L + m) * 60 + s) * 1000
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        val resources = LocalResources.current
        // Scrolls in landscape or with a large font, so Add and Start never end up below the sheet.
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.semantics { contentDescription = spokenDuration(resources, totalMs) }) {
                Unit3(h, stringResource(R.string.timer_unit_h), digits.length >= 5)
                Unit3(m, stringResource(R.string.timer_unit_m), digits.length >= 3)
                Unit3(s, stringResource(R.string.timer_unit_s), digits.isNotEmpty())
            }
            OutlinedTextField(
                value = label, onValueChange = { if (it.length <= 40) label = it }, singleLine = true,
                label = { Text(stringResource(R.string.timer_label)) }, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
            val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "00", "0", "⌫")
            keys.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    row.forEach { key ->
                        Surface(
                            onClick = {
                                haptics.tick()
                                digits = when (key) {
                                    "⌫" -> digits.dropLast(1)
                                    else -> (digits + key).trimStart('0').takeLast(6)
                                }
                            },
                            shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.weight(1f).height(60.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (key == "⌫") Icon(Icons.AutoMirrored.Filled.Backspace, stringResource(R.string.cd_backspace)) else Text(key, style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { onCreate(totalMs, label, false) }, enabled = totalMs > 0, modifier = Modifier.weight(1f).height(56.dp)) { Text(stringResource(R.string.timer_add)) }
                Button(onClick = { onCreate(totalMs, label, true) }, enabled = totalMs > 0, modifier = Modifier.weight(1f).height(56.dp)) { Text(stringResource(R.string.timer_start)) }
            }
        }
    }
}

@Composable
private fun Unit3(value: Int, unit: String, active: Boolean) {
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(horizontal = 6.dp)) {
        Text("%02d".format(value), style = ClockType.Readout.copy(fontSize = androidx.compose.ui.unit.TextUnit(56f, androidx.compose.ui.unit.TextUnitType.Sp)), color = color)
        Text(unit, style = MaterialTheme.typography.titleLarge, color = color, modifier = Modifier.padding(start = 2.dp, bottom = 10.dp))
    }
}
