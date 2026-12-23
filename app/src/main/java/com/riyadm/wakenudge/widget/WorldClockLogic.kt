package com.riyadm.wakenudge.widget

import com.riyadm.wakenudge.domain.model.TimeFormat
import com.riyadm.wakenudge.domain.model.WorldClockCity
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.TimeZone
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the user picked for one world clock widget. No choice at all (null) means the first clock of the app's list. */
@Serializable
internal sealed interface WorldClockChoice {
    /** Every clock in the app, following that list as it changes. */
    @Serializable
    @SerialName("all")
    data object All : WorldClockChoice

    /**
     * One city, in the app's list or not. The widget keeps the zone and the name itself, so deleting the clock in the app
     * leaves the widget alone.
     */
    @Serializable
    @SerialName("city")
    data class City(val zoneId: String, val label: String) : WorldClockChoice
}

/** One city as a widget draws it. The time and date are not here: the launcher ticks those. */
internal data class WorldClockFace(
    val label: String,
    /** The id for `TextClock.setTimeZone`, or null when this phone does not know the zone. */
    val clockZone: String?,
    /** How far the city is ahead of the phone (negative: behind). */
    val offsetMinutes: Int = 0,
    /** The city's date minus the phone's date, in days. */
    val dayShift: Int = 0,
    /** The city's day of the week, only when "tomorrow" and "yesterday" do not name it: two dates apart, over the date line. */
    val farDay: DayOfWeek? = null,
)

/** What one world clock widget shows. */
internal sealed interface WorldClockContent {
    /** The app has no clocks and none was picked for this widget. */
    data object Empty : WorldClockContent
    data class One(val face: WorldClockFace) : WorldClockContent
    data class Many(val faces: List<WorldClockFace>) : WorldClockContent
}

internal object WorldClocks {
    /** The zone, or null for an id this phone does not know (an old backup, a zone that was renamed or removed). */
    fun zoneOrNull(zoneId: String): ZoneId? = runCatching { ZoneId.of(zoneId) }.getOrNull()

    /**
     * [zone] under a name `java.util.TimeZone` understands. TextClock silently shows GMT for an id it does not know, and
     * the two disagree on fixed offsets ("+05:45", "UTC+05:45").
     */
    fun clockZoneId(zone: ZoneId): String =
        TimeZone.getTimeZone(if (zone.rules.isFixedOffset) zone.normalized() else zone).id

    fun face(zoneId: String, label: String, now: ZonedDateTime): WorldClockFace {
        val zone = zoneOrNull(zoneId) ?: return WorldClockFace(label, clockZone = null)
        val there = now.withZoneSameInstant(zone)
        val dayShift = ChronoUnit.DAYS.between(now.toLocalDate(), there.toLocalDate()).toInt()
        return WorldClockFace(
            label = label,
            clockZone = clockZoneId(zone),
            offsetMinutes = (there.offset.totalSeconds - now.offset.totalSeconds) / 60,
            dayShift = dayShift,
            farDay = there.dayOfWeek.takeIf { dayShift !in -1..1 },
        )
    }

    fun content(choice: WorldClockChoice?, cities: List<WorldClockCity>, now: ZonedDateTime): WorldClockContent {
        val known = cities.filter { zoneOrNull(it.zoneId) != null }
        return when (choice) {
            null -> known.firstOrNull()?.let { WorldClockContent.One(face(it.zoneId, it.label, now)) } ?: WorldClockContent.Empty
            WorldClockChoice.All ->
                if (known.isEmpty()) WorldClockContent.Empty else WorldClockContent.Many(known.map { face(it.zoneId, it.label, now) })
            is WorldClockChoice.City -> WorldClockContent.One(face(choice.zoneId, renamed(choice, cities).label, now))
        }
    }

    /** [choice] under the name the app's list gives that city now, or as it was when the app no longer has it. */
    fun renamed(choice: WorldClockChoice.City, cities: List<WorldClockCity>): WorldClockChoice.City =
        cities.firstOrNull { it.zoneId == choice.zoneId }?.let { choice.copy(label = it.label) } ?: choice

    /** The zones whose midnights and clock changes alter what a widget with [choice] says. */
    fun zones(choice: WorldClockChoice?, cities: List<WorldClockCity>): Set<ZoneId> = when (choice) {
        null -> setOfNotNull(cities.firstNotNullOfOrNull { zoneOrNull(it.zoneId) })
        WorldClockChoice.All -> cities.mapNotNullTo(linkedSetOf()) { zoneOrNull(it.zoneId) }
        is WorldClockChoice.City -> setOfNotNull(zoneOrNull(choice.zoneId))
    }

    /**
     * The next instant at which "Tomorrow, +5 h" can become untrue: the date changes in one of [zones], or the clocks go
     * forward or back there or here. Null without zones. The phone's own midnight is not included, the caller has it.
     */
    fun nextChange(now: ZonedDateTime, zones: Collection<ZoneId>): Instant? {
        if (zones.isEmpty()) return null
        val instant = now.toInstant()
        val midnights = zones.map { zone ->
            now.withZoneSameInstant(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
        }
        val clockChanges = (zones + now.zone).mapNotNull { it.rules.nextTransition(instant)?.instant }
        return (midnights + clockChanges).filter { it.isAfter(instant) }.minOrNull()
    }
}

/** The patterns of the world clock widget's TextClocks, for a system on a 12-hour and on a 24-hour clock. */
internal data class WorldClockFormats(
    val hours12: String,
    val hours24: String,
    /** The whole time; on a 12-hour clock it ends in the AM/PM marker. */
    val time12: String,
    val time24: String,
    /** The date, followed by AM/PM when the hours above minutes have no room for it. */
    val dateWithMarker12: String,
    val dateWithMarker24: String,
    val date: String,
) {
    companion object {
        const val MINUTES = "mm"

        fun of(preference: TimeFormat, date: String): WorldClockFormats {
            val clock = ClockFormats.of(preference)
            fun hours(time: String) = if (time.startsWith("HH")) "HH" else "hh"
            return WorldClockFormats(
                hours12 = hours(clock.time12),
                hours24 = hours(clock.time24),
                time12 = "${clock.time12} ${clock.marker12}".trim(),
                time24 = "${clock.time24} ${clock.marker24}".trim(),
                dateWithMarker12 = if (clock.marker12.isEmpty()) date else "$date · ${clock.marker12}",
                dateWithMarker24 = if (clock.marker24.isEmpty()) date else "$date · ${clock.marker24}",
                date = date,
            )
        }
    }
}

/** How a widget of a given size is laid out, in dp and sp. Plain sums, so that nothing overflows at a large font either. */
internal object WorldClockLayout {
    enum class Shape {
        /** Date, hours over minutes, city, difference: the tall card. */
        TALL,

        /** City and difference on one side, the time on the other. */
        WIDE,

        /** The time over one line with the city: small and narrow. */
        COMPACT,
    }

    /** Rows of "All my clocks" and the clocks that did not fit (0 when all do, or when there is no room to say so). */
    data class Rows(val shown: Int, val moreLine: Int)

    /** Glance draws at most ten children in a column; one is left for the "more" line. */
    const val MAX_ROWS = 9
    const val MORE_LINE_DP = 20f

    private const val TALL_FROM_DP = 150f
    private const val WIDE_FROM_DP = 200f
    private const val ROW_DP = 46f

    /** Line height of the system font over its size. */
    private const val LINE = 1.2f

    /** Width of an average letter and of a digit over the font size, on the generous side. */
    private const val LETTER = 0.55f
    private const val SMALLEST_SP = 9f

    fun ofOne(widthDp: Float, heightDp: Float): Shape = when {
        heightDp >= TALL_FROM_DP && heightDp >= widthDp * 0.9f -> Shape.TALL
        else -> ofRow(widthDp)
    }

    fun ofRow(widthDp: Float): Shape = if (widthDp >= WIDE_FROM_DP) Shape.WIDE else Shape.COMPACT

    /** As many rows as fit in [heightDp]. Rows are taller at a large font, so fewer fit, but there is always one. */
    fun rows(heightDp: Float, count: Int, fontScale: Float): Rows {
        val scale = fontScale.coerceIn(1f, 2f)
        val row = ROW_DP * scale
        val more = MORE_LINE_DP * scale
        if (count <= MAX_ROWS && count * row <= heightDp) return Rows(count, 0)
        val shown = ((heightDp - more) / row).toInt().coerceIn(1, MAX_ROWS).coerceAtMost(count)
        val roomForMore = shown * row + more <= heightDp
        return Rows(shown, if (roomForMore) count - shown else 0)
    }

    /**
     * The size in sp for one line of [length] letters: [wanted], or less if at this font scale it would be higher than
     * [maxHeightDp] or wider than [widthDp]. Never below a readable minimum; the view cuts the text off after that.
     */
    fun textSp(length: Int, wanted: Float, maxHeightDp: Float, widthDp: Float, fontScale: Float): Float {
        val byHeight = maxHeightDp / LINE
        val byWidth = maxOf(widthDp / (length.coerceAtLeast(1) * LETTER), SMALLEST_SP)
        return minOf(wanted * fontScale, byHeight, byWidth).coerceAtLeast(1f) / fontScale
    }

    /**
     * The size in sp for a whole time. Measured on the longest time there is, not the current one, so it neither grows and
     * shrinks through the day nor differs from row to row.
     */
    fun timeSp(maxSp: Float, maxHeightDp: Float, widthDp: Float, is24: Boolean, fontScale: Float): Float {
        val widthInSizes = if (is24) TIME_24_WIDTH else TIME_12_WIDTH
        return minOf(maxSp * fontScale, maxHeightDp / LINE, widthDp / widthInSizes).coerceAtLeast(1f) / fontScale
    }

    /** "10:39" and "10:39 PM" with the marker at [MARKER_RATIO], over the font size, with a little to spare. */
    private const val TIME_24_WIDTH = 2.8f
    private const val TIME_12_WIDTH = 3.9f
    const val MARKER_RATIO = 0.45f
}
