package com.riyadm.wakenudge.ui.sleep

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.sleep.SleepDebt
import com.riyadm.wakenudge.ui.components.StepperRow
import com.riyadm.wakenudge.ui.util.spokenDuration

/**
 * Sleep debt over the last two weeks, right under the score card. Plain text, no colours that would read as a warning:
 * it is an estimate for comparing the user's own weeks.
 */
@Composable
internal fun SleepDebtCard(state: DebtState, onStepNeed: (up: Boolean) -> Unit) {
    val result = state.result ?: return
    val scheme = MaterialTheme.colorScheme
    val res = LocalResources.current
    var changing by rememberSaveable { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (shown, spoken) = when {
                    result is SleepDebt.Result.Debt && result.minutes == 0 -> stringResource(R.string.sleepdebt_none).let { it to it }
                    result is SleepDebt.Result.Debt -> stringResource(R.string.sleepdebt_value, hoursMinutes(result.minutes)) to
                        stringResource(R.string.sleepdebt_value, spokenDuration(res, result.minutes * 60_000L))
                    else -> pluralStringResource(
                        R.plurals.sleepdebt_track_more, SleepDebt.MIN_TRACKED_DAYS, SleepDebt.MIN_TRACKED_DAYS,
                    ).let { it to it }
                }
                Text(
                    shown, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp).semantics { contentDescription = spoken },
                )
                TextButton(onClick = { changing = true }, modifier = Modifier.semantics { contentDescription = res.getString(R.string.sleepdebt_change_cd) }) {
                    Text(stringResource(R.string.sleepdebt_change))
                }
            }
            val need = hoursMinutes(state.needMinutes)
            val needSpoken = spokenDuration(res, state.needMinutes * 60_000L)
            when (result) {
                is SleepDebt.Result.Debt -> {
                    Text(
                        pluralStringResource(R.plurals.sleepdebt_from, result.trackedDays, result.trackedDays, SleepDebt.WINDOW_DAYS, need),
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 12.dp).semantics {
                            contentDescription = res.getQuantityString(R.plurals.sleepdebt_from, result.trackedDays, result.trackedDays, SleepDebt.WINDOW_DAYS, needSpoken)
                        },
                    )
                    Text(
                        stringResource(if (state.otherApps) R.string.sleephealth_debt_footnote else R.string.sleepdebt_footnote), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                }
                is SleepDebt.Result.TooFewNights -> Text(
                    pluralStringResource(R.plurals.sleepdebt_tracked_so_far, result.trackedDays, result.trackedDays, SleepDebt.WINDOW_DAYS),
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp),
                )
            }
        }
    }
    if (changing) SleepNeedDialog(state.needMinutes, onStepNeed, onDismiss = { changing = false })
}

/** The sleep need stepper. Each step is saved at once, like the other steppers on this screen. */
@Composable
private fun SleepNeedDialog(needMinutes: Int, onStepNeed: (up: Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleepdebt_need_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.sleepdebt_need_hint), style = MaterialTheme.typography.bodyMedium)
                StepperRow(
                    title = stringResource(R.string.sleepdebt_need_title), valueText = hoursMinutes(needMinutes),
                    onMinus = { onStepNeed(false) }, onPlus = { onStepNeed(true) },
                    canMinus = SleepDebt.canStep(needMinutes, up = false), canPlus = SleepDebt.canStep(needMinutes, up = true),
                    shape = RoundedCornerShape(20.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sleepdebt_need_done)) } },
    )
}

/** "8 h", "8 h 15 min", "40 min". */
@Composable
private fun hoursMinutes(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> stringResource(R.string.unit_minutes, m)
        m == 0 -> stringResource(R.string.sleepdebt_hours, h)
        else -> stringResource(R.string.sleepdebt_hours_minutes, h, m)
    }
}
