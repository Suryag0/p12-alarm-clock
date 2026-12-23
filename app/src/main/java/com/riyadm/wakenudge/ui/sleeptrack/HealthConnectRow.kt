package com.riyadm.wakenudge.ui.sleeptrack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.data.sleep.HealthConnectSource
import com.riyadm.wakenudge.data.sleep.HealthLink
import com.riyadm.wakenudge.data.sleep.HealthRead
import com.riyadm.wakenudge.data.sleep.SleepNights
import com.riyadm.wakenudge.domain.sleep.HealthOrigin
import com.riyadm.wakenudge.ui.components.SettingRow
import com.riyadm.wakenudge.ui.components.SettingsGroup
import com.riyadm.wakenudge.ui.components.SwitchRow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The "Use sleep from Health Connect" switch. The nights themselves come through each screen's own view model. */
@HiltViewModel
class HealthConnectViewModel @Inject constructor(private val nights: SleepNights) : ViewModel() {
    val link: StateFlow<HealthLink> = nights.link.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HealthLink.HIDDEN)

    private val refused = MutableStateFlow(false)

    /** The user was asked and sleep is still not shared. Android stops asking after two refusals, so the way there is shown. */
    val denied: StateFlow<Boolean> = refused.asStateFlow()

    /** The screen is back in front, perhaps from Health Connect's settings, where a refusal may have been undone. */
    fun refresh() {
        nights.refresh()
        if (refused.value) viewModelScope.launch { if (nights.canRead()) allowed() }
    }

    /** Switches on when reading is allowed already; [ask] opens Health Connect's own question otherwise. */
    fun turnOn(ask: () -> Unit) {
        viewModelScope.launch { if (nights.canRead()) allowed() else ask() }
    }

    fun turnOff() {
        refused.value = false
        nights.setEnabled(false)
    }

    /** After Health Connect's question, or when it could not even be opened. */
    fun answered() {
        viewModelScope.launch { if (nights.canRead()) allowed() else refused.value = true }
    }

    private fun allowed() {
        refused.value = false
        nights.setEnabled(true)
        nights.refresh()
    }
}

@Immutable
class HealthConnectActions(
    val onToggle: (Boolean) -> Unit = {},
    val onAllow: () -> Unit = {},
    val onOpen: () -> Unit = {},
    val onUpdate: () -> Unit = {},
)

@Immutable
class HealthConnectUi(val link: HealthLink, val denied: Boolean, val actions: HealthConnectActions)

/** The row's state and actions for a screen that shows it; also reads Health Connect again when the screen comes back. */
@Composable
fun rememberHealthConnect(viewModel: HealthConnectViewModel = hiltViewModel()): HealthConnectUi {
    val context = LocalContext.current
    val link by viewModel.link.collectAsStateWithLifecycle()
    val denied by viewModel.denied.collectAsStateWithLifecycle()
    // Only ever this one permission: read sleep.
    val question = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { viewModel.answered() }
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    val ask = { runCatching { question.launch(setOf(HealthConnectSource.READ_SLEEP)) }.onFailure { viewModel.answered() }; Unit }
    return HealthConnectUi(
        link, denied,
        HealthConnectActions(
            onToggle = { on -> if (on) viewModel.turnOn(ask) else viewModel.turnOff() },
            onAllow = ask,
            onOpen = { openHealthConnect(context) },
            onUpdate = { openUpdate(context) },
        ),
    )
}

/** Health Connect's own settings, where any app's access is given or taken back; App info if this phone will not open them. */
private fun openHealthConnect(context: Context) {
    runCatching { context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }.recoverCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }
}

/** The phone's app store on Health Connect's page. This app downloads nothing itself. */
private fun openUpdate(context: Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "market://details?id=${HealthConnectSource.PROVIDER}".toUri())) }.recoverCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", HealthConnectSource.PROVIDER, null)))
    }
}

/** Adds the row, or nothing at all on a phone without Health Connect. */
fun LazyListScope.healthConnectItem(ui: HealthConnectUi) {
    if (ui.link != HealthLink.HIDDEN) item(key = "health-connect") { HealthConnectRow(ui) }
}

@Composable
fun HealthConnectRow(ui: HealthConnectUi, modifier: Modifier = Modifier) {
    if (ui.link == HealthLink.HIDDEN) return
    SettingsGroup(modifier) {
        if (ui.link == HealthLink.UPDATE_NEEDED) {
            item { shape ->
                SettingRow(
                    title = stringResource(R.string.sleephealth_switch), subtitle = stringResource(R.string.sleephealth_update_needed),
                    icon = Icons.Outlined.Watch, shape = shape, onClick = ui.actions.onUpdate,
                )
            }
            return@SettingsGroup
        }
        item { shape ->
            SwitchRow(
                title = stringResource(R.string.sleephealth_switch), subtitle = stringResource(R.string.sleephealth_switch_hint),
                icon = Icons.Outlined.Watch, checked = ui.link != HealthLink.OFF, onCheckedChange = ui.actions.onToggle, shape = shape,
            )
        }
        val revoked = ui.link == HealthLink.NOT_ALLOWED
        if (revoked || (ui.denied && ui.link == HealthLink.OFF)) {
            item { shape ->
                SettingRow(
                    title = stringResource(R.string.sleephealth_not_allowed),
                    subtitle = stringResource(R.string.sleephealth_not_allowed_hint),
                    shape = shape,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    below = {
                        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (revoked) FilledTonalButton(onClick = ui.actions.onAllow) { Text(stringResource(R.string.sleephealth_allow)) }
                            OutlinedButton(onClick = ui.actions.onOpen) { Text(stringResource(R.string.sleephealth_open)) }
                        }
                    },
                )
            }
        }
    }
}

/** At most two quiet lines about nights that may be missing; no item when there is nothing to say. */
fun LazyListScope.healthNotesItem(read: HealthRead, beforeAccess: Boolean) {
    val failed = read == HealthRead.FAILED
    if (!failed && !beforeAccess) return
    item(key = "health-notes") {
        Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (failed) QuietLine(stringResource(R.string.sleephealth_read_failed))
            if (beforeAccess) QuietLine(stringResource(R.string.sleephealth_before_access))
        }
    }
}

/** "From Fitbit", or "From Health Connect" when Android does not tell the other app's name. */
@Composable
fun NightOriginLine(origin: HealthOrigin, withSounds: Boolean = false) {
    val from = origin.label?.let { stringResource(R.string.sleephealth_from, it) } ?: stringResource(R.string.sleephealth_from_unknown)
    QuietLine(if (withSounds) from + " · " + stringResource(R.string.sleephealth_sounds_here) else from)
}

@Composable
private fun QuietLine(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
