package com.riyadm.wakenudge.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.di.AppScope
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.WorldClockCity
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.repository.WorldClockRepository
import com.riyadm.wakenudge.ui.clock.AddCitySheet
import com.riyadm.wakenudge.ui.clock.WorldClockViewModel
import com.riyadm.wakenudge.ui.components.SectionTitle
import com.riyadm.wakenudge.ui.components.SettingRow
import com.riyadm.wakenudge.ui.components.SettingsGroup
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import com.riyadm.wakenudge.ui.util.Formatters
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * "Which clock?", opened by the launcher when a world clock widget is placed and again from its long-press menu. One tap
 * chooses and closes. Leaving any other way cancels, and the launcher then does not place the widget.
 */
@AndroidEntryPoint
class WorldClockConfigActivity : ComponentActivity() {
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var worldClocks: WorldClockRepository
    @Inject lateinit var choices: WorldClockChoices
    @Inject lateinit var refresher: SurfaceRefresherImpl
    @Inject @AppScope lateinit var appScope: CoroutineScope

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(RESULT_CANCELED, result)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || belongsToAnother(widgetId)) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            val current by produceState<AppSettings?>(null) { settings.settings.collect { value = it } }
            val cities by produceState<List<WorldClockCity>?>(null) { worldClocks.observeCities().collect { value = it } }
            val chosen by produceState<WorldClockChoice?>(null) { value = choices.get(widgetId) }
            val look = current ?: return@setContent
            WakeNudgeTheme(themeMode = look.themeMode, dynamicColor = look.dynamicColor, haptics = look.haptics) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    WorldClockChooser(
                        cities = cities ?: return@Surface,
                        chosen = chosen,
                        onPick = {
                            choices.set(widgetId, it)
                            // Not in this screen's scope: it is closing.
                            appScope.launch { refresher.worldClockChosen() }
                            setResult(RESULT_OK, result)
                            finish()
                        },
                        onBack = { finish() },
                    )
                }
            }
        }
    }

    /** Null when the system does not know the widget (yet); then there is nothing to mistake it for. */
    private fun belongsToAnother(widgetId: Int): Boolean {
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider ?: return false
        return provider != ComponentName(this, WorldClockWidgetReceiver::class.java)
    }
}

@Composable
internal fun WorldClockChooser(
    cities: List<WorldClockCity>,
    chosen: WorldClockChoice?,
    onPick: (WorldClockChoice) -> Unit,
    onBack: () -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(false) }
    val known = cities.filter { WorldClocks.zoneOrNull(it.zoneId) != null }
    // A city picked for this widget alone, or one whose clock has since been deleted in the app.
    val ownCity = (chosen as? WorldClockChoice.City)?.takeIf { city -> known.none { it.zoneId == city.zoneId } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.widget_world_pick_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cd_back)) } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 32.dp),
        ) {
            if (ownCity != null) {
                item {
                    SectionTitle(stringResource(R.string.widget_world_pick_here))
                    SettingsGroup {
                        item { shape -> ChoiceRow(ownCity.label, Formatters.regionName(ownCity.zoneId), true, shape) { onPick(ownCity) } }
                    }
                }
            }
            if (known.isNotEmpty()) {
                item {
                    SectionTitle(stringResource(R.string.widget_world_pick_mine))
                    SettingsGroup {
                        known.forEach { city ->
                            item { shape ->
                                ChoiceRow(
                                    title = city.label, subtitle = Formatters.regionName(city.zoneId),
                                    selected = (chosen as? WorldClockChoice.City)?.zoneId == city.zoneId, shape = shape,
                                ) { onPick(WorldClockChoice.City(city.zoneId, city.label)) }
                            }
                        }
                        item { shape ->
                            ChoiceRow(
                                stringResource(R.string.widget_world_pick_all), stringResource(R.string.widget_world_pick_all_note),
                                selected = chosen == WorldClockChoice.All, shape = shape,
                            ) { onPick(WorldClockChoice.All) }
                        }
                    }
                }
            }
            item {
                SettingsGroup(Modifier.padding(top = 20.dp)) {
                    item { shape ->
                        SettingRow(
                            title = stringResource(if (known.isEmpty()) R.string.widget_world_pick_first else R.string.widget_world_pick_other),
                            subtitle = stringResource(R.string.widget_world_pick_other_note),
                            icon = Icons.Outlined.Search, shape = shape, onClick = { searching = true },
                        )
                    }
                }
            }
        }
    }
    if (searching) {
        AddCitySheet(
            zones = WorldClockViewModel.allZones,
            onPick = { searching = false; onPick(WorldClockChoice.City(it, Formatters.cityName(it))) },
            onDismiss = { searching = false },
        )
    }
}

/** The row is the radio button: name and line are read together, with the selected state. */
@Composable
private fun ChoiceRow(title: String, subtitle: String, selected: Boolean, shape: Shape, onPick: () -> Unit) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
                .defaultMinSize(minHeight = 64.dp)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (subtitle.isNotEmpty()) {
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
