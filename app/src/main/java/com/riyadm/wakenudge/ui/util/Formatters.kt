package com.riyadm.wakenudge.ui.util

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import com.riyadm.wakenudge.domain.model.TimeFormat
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** Human wording for schedules and countdowns. Everything user-visible comes from string resources. */
object Formatters {

    /** "In 7 h 32 min", "In 12 min", "In 2 d 3 h". Never says "0 min": rounds up so it reads true when it rings. */
    fun untilText(context: Context, fromMillis: Long, toMillis: Long): String {
        val minutes = Duration.ofMillis((toMillis - fromMillis).coerceAtLeast(0)).let { (it.toMinutes() + if (it.toMillis() % 60_000 > 0) 1 else 0) }
        val days = minutes / (24 * 60)
        val hours = (minutes % (24 * 60)) / 60
        val mins = minutes % 60
        return when {
            minutes < 1 -> context.getString(R.string.until_less_than_minute)
            days > 0 -> context.getString(R.string.until_days_hours, days, hours)
            hours > 0 -> context.getString(R.string.until_hours_minutes, hours, mins)
            else -> context.getString(R.string.until_minutes, mins)
        }
    }

    /** The Nth weekday of a month, 5 meaning the last one. */
    fun nthOrdinal(context: Context, nth: Int): String = context.getString(
        when (nth) {
            1 -> R.string.repeat_ordinal_first
            2 -> R.string.repeat_ordinal_second
            3 -> R.string.repeat_ordinal_third
            4 -> R.string.repeat_ordinal_fourth
            else -> R.string.repeat_ordinal_last
        },
    )

    /** E.g. "last Sunday": the ordinal ("last") followed by the weekday's full name in the locale. */
    fun nthWeekdayText(context: Context, nth: Int, day: DayOfWeek, locale: Locale = Locale.getDefault()): String =
        nthOrdinal(context, nth) + " " + day.getDisplayName(TextStyle.FULL, locale)

    /** "Every month on day 15" / "Every month on the last Sunday". */
    fun monthlySummary(context: Context, pattern: RepeatRule.Pattern, locale: Locale = Locale.getDefault()): String? = when (pattern) {
        is RepeatRule.Pattern.MonthlyDay -> context.getString(R.string.repeat_summary_monthly_day, pattern.day)
        is RepeatRule.Pattern.NthWeekday -> context.getString(R.string.repeat_summary_monthly_nth, nthOrdinal(context, pattern.nth), pattern.day.getDisplayName(TextStyle.FULL, locale))
        else -> null
    }

    /** Short summary of when an alarm repeats, ordered from the user's first day of the week. */
    fun repeatSummary(context: Context, alarm: Alarm, firstDay: DayOfWeek, locale: Locale = Locale.getDefault()): String {
        val days = weekdaySummary(context, alarm, firstDay, locale)
        if (!alarm.isRepeating) return days
        return when (val pattern = RepeatRule.of(alarm)) {
            RepeatRule.Pattern.Weekly -> days
            is RepeatRule.Pattern.EveryWeeks ->
                context.resources.getQuantityString(R.plurals.repeat_summary_weeks, pattern.weeks, pattern.weeks, days)
            is RepeatRule.Pattern.Cycle -> context.resources.getQuantityString(R.plurals.repeat_summary_cycle, pattern.on, pattern.on, pattern.off)
            is RepeatRule.Pattern.MonthlyDay -> context.getString(R.string.repeat_summary_monthly_day, pattern.day)
            is RepeatRule.Pattern.NthWeekday ->
                context.getString(R.string.repeat_summary_monthly_nth, nthOrdinal(context, pattern.nth), pattern.day.getDisplayName(TextStyle.FULL, locale))
        }
    }

    private fun weekdaySummary(context: Context, alarm: Alarm, firstDay: DayOfWeek, locale: Locale): String {
        val mask = alarm.repeatDaysMask
        return when {
            mask == 0 -> alarm.oneTimeDate?.let { dateShort(it, locale) } ?: context.getString(R.string.repeat_once)
            mask == Alarm.EVERY_DAY_MASK -> context.getString(R.string.repeat_every_day)
            mask == Alarm.WEEKDAYS_MASK -> context.getString(R.string.repeat_weekdays)
            mask == Alarm.WEEKEND_MASK -> context.getString(R.string.repeat_weekends)
            else -> orderedDays(firstDay).filter { alarm.repeatsOn(it) }.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, locale) }
        }
    }

    fun orderedDays(firstDay: DayOfWeek): List<DayOfWeek> = (0 until 7).map { firstDay.plus(it.toLong()) }

    fun dateShort(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)

    fun dayAndDate(at: ZonedDateTime, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(at)

    fun fullDate(at: ZonedDateTime, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale).format(at)

    /** "Today" / "Tomorrow" / "Mon" relative to [now], falling back to a date for far-off rings. */
    fun relativeDay(context: Context, target: ZonedDateTime, now: ZonedDateTime, locale: Locale = Locale.getDefault()): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), target.toLocalDate())
        return when {
            // Negative only for a world-clock city that is still on the previous day.
            days == -1L -> context.getString(R.string.day_yesterday)
            days < -1L -> dayAndDate(target, locale)
            days == 0L -> context.getString(R.string.day_today)
            days == 1L -> context.getString(R.string.day_tomorrow)
            days < 7L -> target.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
            else -> dayAndDate(target, locale)
        }
    }

    /** A short countdown, "2:41" or "1:02:05", never negative. */
    fun countdown(millis: Long): String {
        val total = ((millis.coerceAtLeast(0) + 999) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val sec = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** City label from an IANA id: "America/Port_of_Spain" -> "Port of Spain". */
    fun cityName(zoneId: String): String = zoneId.substringAfterLast('/').replace('_', ' ')

    fun regionName(zoneId: String): String = if ('/' in zoneId) zoneId.substringBefore('/').replace('_', ' ') else ""

    /** "+5 h", "-3 h 30 min", "same time" difference between two zones at the same instant. */
    fun offsetDifference(context: Context, from: ZoneId, to: ZoneId, at: java.time.Instant = java.time.Instant.now()): String {
        val diff = (to.rules.getOffset(at).totalSeconds - from.rules.getOffset(at).totalSeconds) / 60
        if (diff == 0) return context.getString(R.string.clock_same_time)
        val sign = if (diff > 0) "+" else "−"
        val abs = kotlin.math.abs(diff)
        val h = abs / 60
        val m = abs % 60
        return if (m == 0) context.getString(R.string.clock_offset_h, sign, h) else context.getString(R.string.clock_offset_hm, sign, h, m)
    }
}

@Composable
fun rememberIs24Hour(preference: TimeFormat): Boolean {
    val context = LocalContext.current
    return remember(preference, context) { com.riyadm.wakenudge.core.TimeText.is24Hour(context, preference) }
}

/** The user's current locale, observed so formatted text updates when the language changes. */
@androidx.compose.runtime.Composable
@androidx.compose.runtime.ReadOnlyComposable
fun currentLocale(): Locale = androidx.compose.ui.text.intl.Locale.current.platformLocale

/**
 * A length of time for a screen reader: every unit that is not zero, in words and the user's language ("1 minute,
 * 30 seconds"). The compact "1 min" seen on screen drops the seconds, which a timer of 1:30 cannot afford.
 */
fun spokenDuration(res: android.content.res.Resources, totalMillis: Long): String {
    val total = (totalMillis / 1000).coerceAtLeast(0)
    val hours = (total / 3600).toInt()
    val minutes = ((total % 3600) / 60).toInt()
    val seconds = (total % 60).toInt()
    return buildList {
        if (hours > 0) add(res.getQuantityString(R.plurals.spoken_hours, hours, hours))
        if (minutes > 0) add(res.getQuantityString(R.plurals.spoken_minutes, minutes, minutes))
        if (seconds > 0 || isEmpty()) add(res.getQuantityString(R.plurals.spoken_seconds, seconds, seconds))
    }.joinToString(", ")
}
