package com.riyadm.wakenudge.domain.model

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.Serializable

@Serializable
data class Alarm(
    val id: Long = 0,
    val label: String = "",
    val hour: Int = 7,
    val minute: Int = 0,
    val enabled: Boolean = true,
    /** Bit i set = repeats on the weekday with ISO value i+1 (Monday = bit 0). 0 means one-time. */
    val repeatDaysMask: Int = 0,
    /** Epoch day for a one-time alarm pinned to a specific date; null = the next time the clock hits [hour]:[minute]. */
    val oneTimeEpochDay: Long? = null,
    /**
     * A repeating alarm rings every week by default (1). 2 to 4 rings on its days only every 2nd to 4th week, counted
     * in 7-day blocks from [repeatAnchorEpochDay]. See `RepeatRule`, which treats anything else as every week.
     */
    val repeatEveryWeeks: Int = 1,
    /** Days on, days off (both 1 to 14, from [repeatAnchorEpochDay]); 0 for any other pattern. Uses every weekday. */
    val cycleOnDays: Int = 0,
    val cycleOffDays: Int = 0,
    /** The first day of the pattern ("Starting", "First day on"), or null for a plain weekly alarm. */
    val repeatAnchorEpochDay: Long? = null,
    /** P12: "every month on day N" (1 to 31); 0 = not a monthly alarm. A short month rings on its last day. */
    val repeatMonthDay: Int = 0,
    /** P12: "every month on the Nth weekday": 1 to 4, or 5 for the last one; 0 = not this pattern. */
    val repeatNthWeekday: Int = 0,
    /** P12: the weekday of the Nth-weekday pattern (ISO value 1 = Monday .. 7 = Sunday); 0 = not this pattern. */
    val repeatNthDay: Int = 0,
    val groupId: Long? = null,
    val sound: SoundSettings = SoundSettings(),
    val volume: VolumeSettings = VolumeSettings(),
    val vibration: VibrationSettings = VibrationSettings(),
    val snooze: SnoozeSettings = SnoozeSettings(),
    val voice: VoiceSettings = VoiceSettings(),
    val sunrise: SunriseSettings = SunriseSettings(),
    val wakeCheck: WakeCheckSettings = WakeCheckSettings(),
    val antiOversleep: AntiOversleepSettings = AntiOversleepSettings(),
    val missions: List<MissionConfig> = emptyList(),
    /** Missions required to snooze ("Solve-to-Snooze"); empty means snoozing is a plain tap. */
    val snoozeMissions: List<MissionConfig> = emptyList(),
    /** Epoch day of the single occurrence that "skip next" suppressed. */
    val skipEpochDay: Long? = null,
    val respectExceptions: Boolean = true,
    val ignoreVacation: Boolean = false,
    val upcomingNoticeMinutes: Int = 0,
    val deleteAfterUse: Boolean = false,
    /** The package of an app to open once this alarm is dismissed, or null. Only opened after a real dismissal. */
    val afterDismissApp: String? = null,
    /** File name of this alarm's own picture behind the ring screen, inside [RingBackgrounds.DIR], or null. */
    val ringBackground: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
) {
    /** Clamped, so a corrupt row can never make scheduling or the UI throw. */
    val time: LocalTime get() = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
    val isRepeating: Boolean get() = repeatDaysMask != 0
    val oneTimeDate: LocalDate? get() = oneTimeEpochDay?.let(LocalDate::ofEpochDay)

    /**
     * Whether one tap may end this alarm (a notification button, a volume key). False when it has a mission or asks for
     * a hold, so no shortcut gets around what the user set up against oversleeping.
     */
    val dismissesWithOneTap: Boolean get() = missions.isEmpty() && antiOversleep.holdToDismissSeconds == 0

    val repeatDays: Set<DayOfWeek>
        get() = DayOfWeek.entries.filterTo(linkedSetOf()) { repeatDaysMask and it.bit != 0 }

    fun repeatsOn(day: DayOfWeek): Boolean = repeatDaysMask and day.bit != 0

    companion object {
        val DayOfWeek.bit: Int get() = 1 shl (value - 1)

        fun maskOf(days: Collection<DayOfWeek>): Int = days.fold(0) { acc, d -> acc or d.bit }

        val WEEKDAYS_MASK = maskOf(listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY))
        val WEEKEND_MASK = maskOf(listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
        val EVERY_DAY_MASK = WEEKDAYS_MASK or WEEKEND_MASK
    }
}

@Serializable
data class AlarmGroup(
    val id: Long = 0,
    val name: String,
    val enabled: Boolean = true,
    /** Index into the UI's expressive accent palette. */
    val accent: Int = 0,
    val sortOrder: Int = 0,
)

/** Where alarm pictures live and which names are allowed, shared by the editor, the ring screen and backups. */
object RingBackgrounds {
    /** Inside the app's private files; never in a backup, which carries only the name. */
    const val DIR = "ring_backgrounds"
    private val NAME = Regex("^[A-Za-z0-9_-]{1,64}\\.(jpg|png|webp)$")

    fun isValidName(name: String?): Boolean = name != null && NAME.matches(name)
}

/** What a package name may look like, so a stored or restored value can never be anything else. */
object AppPackages {
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    const val MAX_LENGTH = 200

    fun isValid(name: String?): Boolean = name != null && name.length <= MAX_LENGTH && PACKAGE.matches(name)
}
