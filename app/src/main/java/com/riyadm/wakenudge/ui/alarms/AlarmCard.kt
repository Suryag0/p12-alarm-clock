package com.riyadm.wakenudge.ui.alarms

import com.riyadm.wakenudge.ui.util.currentLocale
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessAlarm
import androidx.compose.material.icons.outlined.BeachAccess
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material.icons.outlined.Task
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.ui.components.AnimatedClockText
import com.riyadm.wakenudge.ui.components.ExpressiveSwitch
import com.riyadm.wakenudge.ui.theme.ClockType
import com.riyadm.wakenudge.ui.theme.pressScale
import com.riyadm.wakenudge.ui.theme.rememberInteractionSource
import com.riyadm.wakenudge.ui.util.Formatters
import com.riyadm.wakenudge.ui.util.rememberIs24Hour
import java.time.ZonedDateTime

/** Compact list-card time: the stock-clock look (a ~40 sp time over one or two small detail lines). */
private val CardTime = ClockType.Card.copy(fontSize = 40.sp, lineHeight = 42.sp, letterSpacing = (-1).sp)
private val CardSuffixCompact = ClockType.CardSuffix.copy(fontSize = 16.sp, lineHeight = 20.sp)

@Composable
fun AlarmCard(
    item: AlarmItem,
    settings: AppSettings,
    now: ZonedDateTime,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onSkipNext: () -> Unit,
    onClearSkip: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val alarm = item.alarm
    val is24 = rememberIs24Hour(settings.timeFormat)
    val on = item.effectivelyEnabled
    val (digits, suffix) = TimeText.parts(alarm.time, is24)
    val scheme = MaterialTheme.colorScheme
    val contentAlpha = if (on) 1f else 0.62f
    val interaction = rememberInteractionSource()
    val firstDay = settings.firstDayOfWeek(java.time.temporal.WeekFields.of(currentLocale()).firstDayOfWeek)
    val repeat = Formatters.repeatSummary(context, alarm, firstDay)
    val status = statusLine(item, now)
    val summaryOnOff = stringResource(if (on) R.string.state_on else R.string.state_off)
    val extras = extraBadges(item)
    val level = stringResource(com.riyadm.wakenudge.ui.edit.levelName(com.riyadm.wakenudge.domain.model.HardnessPresets.levelOf(alarm)))
    val spokenTime = TimeText.format(alarm.time, is24)
    val title = alarm.label.ifBlank { null }
    // The card's description replaces its texts for a screen reader, so it has to say everything the card shows: the
    // label, the status ("In 7 h", "Skipping Mon", a paused profile) and the extras. On or off is the state, said once.
    val spoken = buildString {
        append(stringResource(R.string.cd_alarm_summary, spokenTime, listOfNotNull(title, repeat).joinToString(", ")))
        if (alarm.enabled) append(". ").append(status.text)
        append(". ").append(level)
        if (extras.isNotEmpty()) append(". ").append(extras)
    }
    val switchLabel = stringResource(R.string.cd_alarm_switch, listOfNotNull(spokenTime, title).joinToString(", "))
    val editLabel = stringResource(R.string.cd_edit_alarm)

    // Everything under the time on one wrapped line: repeat first (never cut before a long label), then label, status,
    // level and the extra badges. The status keeps its emphasis colour inside the line.
    val baseColor = scheme.onSurfaceVariant.copy(alpha = contentAlpha)
    val statusColor = status.tint(scheme).copy(alpha = contentAlpha)
    val secondary = buildAnnotatedString {
        withStyle(SpanStyle(color = baseColor)) { append(repeat) }
        if (title != null) {
            withStyle(SpanStyle(color = baseColor)) { append(" · "); append(title) }
        }
        if (status.text.isNotBlank()) {
            withStyle(SpanStyle(color = baseColor)) { append(" · ") }
            withStyle(SpanStyle(color = statusColor)) { append(status.text) }
        }
        withStyle(SpanStyle(color = baseColor)) { append(" · "); append(level) }
        if (extras.isNotEmpty()) {
            withStyle(SpanStyle(color = baseColor)) { append(" · "); append(extras) }
        }
    }

    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(20.dp),
        color = if (on) scheme.surfaceContainerHigh else scheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.97f)
            .semantics(mergeDescendants = false) {
                contentDescription = spoken
                stateDescription = summaryOnOff
                onClick(label = editLabel) { onClick(); true }
            },
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 2.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    AnimatedClockText(
                        text = digits, style = CardTime,
                        color = scheme.onSurface.copy(alpha = contentAlpha), spokenText = digits,
                    )
                    if (suffix.isNotEmpty()) {
                        Text(
                            suffix, style = CardSuffixCompact, color = scheme.onSurfaceVariant.copy(alpha = contentAlpha),
                            modifier = Modifier.padding(start = 4.dp, bottom = 5.dp),
                        )
                    }
                }
                Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                    status.icon?.let {
                        Icon(it, null, tint = statusColor, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        text = secondary,
                        style = MaterialTheme.typography.bodySmall,
                        color = baseColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = if (status.icon != null) 4.dp else 0.dp),
                    )
                }
            }
            Box(Modifier.padding(start = 4.dp)) {
                ExpressiveSwitch(
                    checked = alarm.enabled && on,
                    onCheckedChange = if (item.lockedMinutes != null && alarm.enabled) null else onToggle,
                    // Among many cards, "On, switch" alone does not say which alarm it is.
                    modifier = Modifier.semantics { contentDescription = switchLabel },
                )
            }
            CardMenu(item, onSkipNext, onClearSkip, onDuplicate, onDelete)
        }
    }
}

private class Status(val text: String, val icon: ImageVector?, val emphasis: Emphasis) {
    enum class Emphasis { NORMAL, PRIMARY, WARNING }

    fun tint(s: androidx.compose.material3.ColorScheme) = when (emphasis) {
        Emphasis.NORMAL -> s.onSurfaceVariant
        Emphasis.PRIMARY -> s.primary
        Emphasis.WARNING -> s.tertiary
    }
}

@Composable
private fun statusLine(item: AlarmItem, now: ZonedDateTime): Status {
    val context = LocalContext.current
    val alarm = item.alarm
    return when {
        item.lockedMinutes != null && alarm.enabled ->
            Status(
                if (item.lock?.whileRinging == true) stringResource(R.string.card_locked_ringing)
                else stringResource(R.string.card_locked, com.riyadm.wakenudge.ui.util.LockText.duration(androidx.compose.ui.platform.LocalResources.current, item.lockedMinutes ?: 0)),
                Icons.Outlined.Lock, Status.Emphasis.WARNING,
            )
        !alarm.enabled -> Status(stringResource(R.string.state_off), null, Status.Emphasis.NORMAL)
        item.group?.enabled == false -> Status(stringResource(R.string.card_group_off, item.group.name), Icons.Outlined.Task, Status.Emphasis.NORMAL)
        item.suppression is NextTriggerCalculator.Suppression.SkippedOnce ->
            Status(stringResource(R.string.card_skipping, Formatters.dateShort(item.suppression.date)), Icons.Outlined.SkipNext, Status.Emphasis.WARNING)
        item.suppression is NextTriggerCalculator.Suppression.Exception ->
            Status(stringResource(R.string.card_holiday_skip, Formatters.dateShort(item.suppression.date)), Icons.Outlined.Event, Status.Emphasis.WARNING)
        item.suppression is NextTriggerCalculator.Suppression.Vacation ->
            Status(stringResource(R.string.card_vacation), Icons.Outlined.BeachAccess, Status.Emphasis.WARNING)
        item.nextAt == null -> Status(stringResource(R.string.card_never_rings), null, Status.Emphasis.NORMAL)
        else -> {
            val until = Formatters.untilText(context, now.toInstant().toEpochMilli(), item.nextAt.toInstant().toEpochMilli())
            val day = Formatters.relativeDay(context, item.nextAt, now)
            Status("$until · $day", Icons.Outlined.AccessAlarm, Status.Emphasis.PRIMARY)
        }
    }
}

@Composable
private fun extraBadges(item: AlarmItem): String {
    val a = item.alarm
    val parts = buildList {
        if (a.missions.isNotEmpty()) add(pluralStringResource(R.plurals.badge_missions, a.missions.size, a.missions.size))
        if (a.wakeCheck.enabled) add(stringResource(R.string.badge_wake_check))
        if (a.volume.extraLoudStrength > 0) add(stringResource(R.string.badge_extra_loud))
        if (a.sunrise.enabled) add(stringResource(R.string.badge_sunrise))
        item.group?.let { add(it.name) }
    }
    return parts.joinToString("  ·  ")
}

@Composable
private fun CardMenu(item: AlarmItem, onSkipNext: () -> Unit, onClearSkip: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.cd_more_options)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val skipped = item.alarm.skipEpochDay != null
            if (item.alarm.enabled) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (skipped) R.string.menu_clear_skip else R.string.menu_skip_next)) },
                    leadingIcon = { Icon(if (skipped) Icons.Outlined.Undo else Icons.Outlined.SkipNext, null) },
                    onClick = { open = false; if (skipped) onClearSkip() else onSkipNext() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_duplicate)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                onClick = { open = false; onDuplicate() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_delete)) },
                leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                onClick = { open = false; onDelete() },
            )
        }
    }
}
