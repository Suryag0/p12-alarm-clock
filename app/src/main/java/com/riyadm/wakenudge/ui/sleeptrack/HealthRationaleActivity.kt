package com.riyadm.wakenudge.ui.sleeptrack

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Why the app reads sleep, which Health Connect opens from its permission question and its settings (it will not ask for
 * the permission without it). Exported, since another app opens it; it only shows this text and reads nothing from the
 * request.
 */
@AndroidEntryPoint
class HealthRationaleActivity : ComponentActivity() {
    @Inject lateinit var settings: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val current by produceState<AppSettings?>(null) { settings.settings.collect { value = it } }
            val value = current ?: return@setContent
            WakeNudgeTheme(themeMode = value.themeMode, dynamicColor = value.dynamicColor, haptics = value.haptics) {
                HealthRationaleScreen(onClose = ::finish)
            }
        }
    }
}

@Composable
fun HealthRationaleScreen(onClose: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sleephealth_why_title)) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.sleeptrack_close)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            listOf(
                R.string.sleephealth_why_what, R.string.sleephealth_why_when, R.string.sleephealth_why_where, R.string.sleephealth_why_stop,
            ).forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyLarge) }
        }
    }
}
