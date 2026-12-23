package com.riyadm.wakenudge.widget

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.riyadm.wakenudge.core.WakeJson
import com.riyadm.wakenudge.domain.model.WorldClockCity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which city each world clock widget shows, by widget id. Plain preferences rather than Glance's state, because a
 * receiver has to read the zones at once to arm [SurfaceRollover]. In credential-encrypted storage like the rest of the
 * widgets' bookkeeping, so it is opened on first use and never before the first unlock.
 */
@Singleton
class WorldClockChoices internal constructor(open: () -> SharedPreferences) {

    @Inject constructor(@ApplicationContext context: Context) :
        this({ context.getSharedPreferences("world_clock_widgets", Context.MODE_PRIVATE) })

    private val prefs by lazy(open)

    /** Null when nothing was picked, or when what is stored cannot be read. */
    @Synchronized
    internal fun get(widgetId: Int): WorldClockChoice? = prefs.getString(key(widgetId), null)
        ?.let { runCatching { WakeJson.instance.decodeFromString(WorldClockChoice.serializer(), it) }.getOrNull() }

    @Synchronized
    internal fun set(widgetId: Int, choice: WorldClockChoice) =
        prefs.edit { putString(key(widgetId), WakeJson.instance.encodeToString(WorldClockChoice.serializer(), choice)) }

    /** Remembers the name [cities] now gives the widget's city, so it is still the right one if the clock is deleted later. */
    @Synchronized
    internal fun followNames(widgetId: Int, cities: List<WorldClockCity>) {
        val choice = get(widgetId) as? WorldClockChoice.City ?: return
        val renamed = WorldClocks.renamed(choice, cities)
        if (renamed != choice) set(widgetId, renamed)
    }

    @Synchronized
    fun remove(widgetIds: Collection<Int>) = prefs.edit { widgetIds.forEach { remove(key(it)) } }

    /** The last widget is gone: nothing stored here means anything any more. */
    @Synchronized
    fun clear() = prefs.edit { clear() }

    /** The zones the placed widgets showed when they were last looked at, for arming the rollover without the database. */
    @Synchronized
    fun lastZones(): Set<ZoneId> = prefs.getString(ZONES, null).orEmpty()
        .split(' ').mapNotNullTo(linkedSetOf(), WorldClocks::zoneOrNull)

    @Synchronized
    fun rememberZones(zones: Set<ZoneId>) {
        if (zones != lastZones()) prefs.edit { putString(ZONES, zones.joinToString(" ") { it.id }) }
    }

    private fun key(widgetId: Int) = "widget_$widgetId"

    private companion object {
        const val ZONES = "zones"
    }
}
