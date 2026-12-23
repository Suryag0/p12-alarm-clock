package com.riyadm.wakenudge.widget

import com.riyadm.wakenudge.domain.model.TimeFormat
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Everything the world clock widgets draw, by widget id; two equal models look identical. */
internal data class WorldClockModel(
    val timeFormat: TimeFormat,
    val dynamicColor: Boolean,
    val contents: Map<Int, WorldClockContent>,
    /** The zones on show, whose midnights and clock changes call for a redraw. */
    val zones: Set<ZoneId>,
)

internal class WorldClockSource(private val entry: SurfaceEntryPoint, private val widgetIds: Set<Int>) {

    suspend fun load(): WorldClockModel {
        val settings = entry.settings().current()
        val cities = entry.worldClocks().getCities()
        val choices = entry.worldClockChoices()
        val now = entry.time().now()
        val picked = widgetIds.associateWith {
            choices.followNames(it, cities)
            choices.get(it)
        }
        return WorldClockModel(
            timeFormat = settings.timeFormat,
            dynamicColor = settings.dynamicColor,
            contents = picked.mapValues { (_, choice) -> WorldClocks.content(choice, cities, now) },
            zones = picked.values.flatMapTo(linkedSetOf()) { WorldClocks.zones(it, cities) },
        )
    }

    /** Reloads when a clock or a setting changes, and when the surfaces are refreshed (midnight, a new choice). */
    fun updates(): Flow<WorldClockModel> {
        val stored = combine(entry.worldClocks().observeCities(), entry.settings().settings) { _, _ -> }.drop(1)
        return merge(stored, entry.refreshSignal().ticks).map { load() }.distinctUntilChanged()
    }
}
