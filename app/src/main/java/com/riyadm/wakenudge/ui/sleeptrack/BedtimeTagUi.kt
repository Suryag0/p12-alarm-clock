package com.riyadm.wakenudge.ui.sleeptrack

import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.sleep.BedtimeTagOutcome
import com.riyadm.wakenudge.domain.sleep.TagWriteResult
import com.riyadm.wakenudge.missions.nfc.NfcReaderEffect
import com.riyadm.wakenudge.missions.nfc.openNfcSettings
import com.riyadm.wakenudge.missions.nfc.rememberNfcEnabled
import com.riyadm.wakenudge.missions.ui.PulsingBadge
import com.riyadm.wakenudge.missions.ui.rememberResumeCount
import com.riyadm.wakenudge.ui.components.ConfirmDialog
import com.riyadm.wakenudge.ui.components.SettingRow
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics

/**
 * Answers a touched bedtime tag once this screen is really in front: only then may the microphone's service start.
 * [onStart] is what the Start button does, permission questions included.
 */
@Composable
fun BedtimeTagTouches(viewModel: BedtimeTagViewModel, permissionMissing: () -> Boolean, onStart: () -> Unit, say: (Int) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val missing by rememberUpdatedState(permissionMissing)
    val start by rememberUpdatedState(onStart)
    val message by rememberUpdatedState(say)
    LaunchedEffect(viewModel, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.touched.collect { tap ->
                if (tap == null) return@collect
                when (viewModel.answer { missing() }) {
                    null, BedtimeTagOutcome.LEAVE_THE_ALARM -> Unit
                    BedtimeTagOutcome.NOT_SET_UP -> message(R.string.bedtimetag_not_set_up)
                    BedtimeTagOutcome.ALREADY_TRACKING -> message(R.string.bedtimetag_already_tracking)
                    BedtimeTagOutcome.ALARM_SNOOZED -> message(R.string.bedtimetag_snoozed)
                    BedtimeTagOutcome.JUST_UP -> message(R.string.bedtimetag_just_up)
                    BedtimeTagOutcome.ASK_THEN_START, BedtimeTagOutcome.START -> start()
                }
            }
        }
    }
}

/** The row on Track my sleep, with its set-up sheet. Show it only where [BedtimeTagViewModel.available]. */
@Composable
fun BedtimeTagRow(viewModel: BedtimeTagViewModel, shape: Shape) {
    val on by viewModel.on.collectAsStateWithLifecycle()
    val nfcOn = rememberNfcEnabled(viewModel.adapter)
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    BedtimeTagRowContent(
        on = on, nfcOn = nfcOn, shape = shape,
        onSetUp = { viewModel.openSheet(); sheetOpen = true }, onTurnOff = { confirmOff = true },
    )
    if (sheetOpen) BedtimeTagSheet(viewModel, nfcOn, onDismiss = { viewModel.closeSheet(); sheetOpen = false })
    if (confirmOff) {
        ConfirmDialog(
            title = stringResource(R.string.bedtimetag_turn_off_title), text = stringResource(R.string.bedtimetag_turn_off_body),
            confirmLabel = stringResource(R.string.bedtimetag_turn_off), onConfirm = viewModel::turnOff, onDismiss = { confirmOff = false },
        )
    }
}

@Composable
internal fun BedtimeTagRowContent(on: Boolean, nfcOn: Boolean, shape: Shape, onSetUp: () -> Unit, onTurnOff: () -> Unit) {
    SettingRow(
        title = stringResource(R.string.bedtimetag_title),
        subtitle = stringResource(
            when {
                !on -> R.string.bedtimetag_off_body
                nfcOn -> R.string.bedtimetag_on_body
                else -> R.string.bedtimetag_nfc_off_body
            },
        ),
        icon = Icons.Outlined.Nfc,
        shape = shape,
        below = {
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (on) TextButton(onClick = onTurnOff) { Text(stringResource(R.string.bedtimetag_turn_off)) }
                FilledTonalButton(onClick = onSetUp) { Text(stringResource(if (on) R.string.bedtimetag_set_up_another else R.string.bedtimetag_set_up)) }
            }
        },
    )
}

@Composable
private fun BedtimeTagSheet(viewModel: BedtimeTagViewModel, nfcOn: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalWakeHaptics.current
    val step by viewModel.step.collectAsStateWithLifecycle()
    val resumes = rememberResumeCount()
    val blocked = remember(resumes, nfcOn) { nfcOn && tagsMayNotOpenApps(viewModel.adapter) }
    // On for as long as the sheet is open, so a touch is never handed to another app or to the bedtime tag itself.
    NfcReaderEffect(viewModel.adapter, enabled = nfcOn, onTag = viewModel::onTag)
    LaunchedEffect(step) {
        when ((step as? TagSetupStep.Done)?.result) {
            null -> Unit
            TagWriteResult.READY, TagWriteResult.TOUCH_AGAIN -> haptics.confirm()
            else -> haptics.reject()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        BedtimeTagSheetContent(
            step = step, nfcOn = nfcOn, blocked = blocked,
            onReplace = viewModel::replace, onOpenNfc = { openNfcSettings(context) }, onAllow = { openTagPreference(context) }, onClose = onDismiss,
        )
    }
}

@Composable
internal fun BedtimeTagSheetContent(
    step: TagSetupStep, nfcOn: Boolean, blocked: Boolean,
    onReplace: () -> Unit, onOpenNfc: () -> Unit, onAllow: () -> Unit, onClose: () -> Unit,
) {
    val result = (step as? TagSetupStep.Done)?.result
    val ready = result == TagWriteResult.READY
    val asks = result == TagWriteResult.HAS_OTHER_CONTENT || result == TagWriteResult.HAS_OTHER_BEDTIME_TAG
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.bedtimetag_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.bedtimetag_sheet_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (nfcOn) {
            PulsingBadge(
                icon = if (ready) Icons.Filled.Check else Icons.Outlined.Nfc,
                pulsing = !ready && !asks,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        Text(
            stringResource(if (nfcOn) stepText(step) else R.string.bedtimetag_nfc_off),
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (!nfcOn) Button(onClick = onOpenNfc, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.bedtimetag_open_nfc)) }
        if (blocked) {
            Text(stringResource(R.string.bedtimetag_blocked), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            FilledTonalButton(onClick = onAllow, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.bedtimetag_allow)) }
        }
        Text(stringResource(R.string.bedtimetag_sheet_limits), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (ready) {
                Button(onClick = onClose) { Text(stringResource(R.string.bedtimetag_done)) }
            } else {
                TextButton(onClick = onClose) { Text(stringResource(R.string.bedtimetag_close)) }
                if (asks && nfcOn) Button(onClick = onReplace) { Text(stringResource(R.string.bedtimetag_replace)) }
            }
        }
    }
}

@StringRes
internal fun stepText(step: TagSetupStep): Int = when (step) {
    TagSetupStep.Waiting -> R.string.bedtimetag_waiting
    TagSetupStep.Working -> R.string.bedtimetag_working
    is TagSetupStep.Done -> when (step.result) {
        TagWriteResult.READY -> R.string.bedtimetag_ready
        TagWriteResult.TOUCH_AGAIN -> R.string.bedtimetag_touch_again
        TagWriteResult.HAS_OTHER_CONTENT -> R.string.bedtimetag_other_content
        TagWriteResult.HAS_OTHER_BEDTIME_TAG -> R.string.bedtimetag_other_phone
        TagWriteResult.READ_ONLY -> R.string.bedtimetag_read_only
        TagWriteResult.TOO_SMALL -> R.string.bedtimetag_too_small
        TagWriteResult.UNSUPPORTED -> R.string.bedtimetag_unsupported
        TagWriteResult.LOST -> R.string.bedtimetag_lost
        TagWriteResult.FAILED -> R.string.bedtimetag_failed
    }
}

/** Android 16+ lets people stop an app from being opened by tags. */
private fun tagsMayNotOpenApps(adapter: NfcAdapter?): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && adapter != null &&
        runCatching { adapter.isTagIntentAppPreferenceSupported && !adapter.isTagIntentAllowed }.getOrDefault(false)

private fun openTagPreference(context: Context) {
    val opened = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
        runCatching { context.startActivity(Intent(NfcAdapter.ACTION_CHANGE_TAG_INTENT_PREFERENCE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    if (!opened) openNfcSettings(context)
}
