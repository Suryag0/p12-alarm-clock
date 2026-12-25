package com.riyadm.wakenudge.ui.nav

import kotlinx.serialization.Serializable

/** Top-level tabs. */
@Serializable data object AlarmsRoute
@Serializable data object WorldClockRoute
@Serializable data object TimerRoute
@Serializable data object StopwatchRoute
@Serializable data object MorningRoute

/** [alarmId] 0 creates a new alarm; hour/minute/label/daysMask prefill it (set-alarm intents, the sleep planner). */
@Serializable
data class AlarmEditRoute(
    val alarmId: Long = 0,
    val hour: Int = -1,
    val minute: Int = -1,
    val label: String = "",
    val daysMask: Int = -1,
)

@Serializable data object SleepRoute

/** Sleep tracking: start a night, see last night. Owned by the sleep-tracking feature. */
@Serializable data object SleepTrackRoute

/** Sounds to fall asleep to. Owned by the sounds feature. */
@Serializable data object SleepSoundsRoute

/** Guided breathing, opened from the Sleep screen. Owned by the breathing feature. */
@Serializable data object BreatheRoute

/** The habit list, adding and editing habits. Owned by the habits feature. */
@Serializable data object HabitsRoute
@Serializable data object HealthRoute
@Serializable data object SettingsRoute
@Serializable data object DefaultsRoute
@Serializable data object GroupsRoute
@Serializable data object ExceptionsRoute
@Serializable data object BackupRoute
@Serializable data object AboutRoute
@Serializable data object AppearanceSettingsRoute
@Serializable data object AudioSettingsRoute
@Serializable data object TimerSettingsRoute
@Serializable data object ProtectionRoute

/** P12: OpenAI-compatible vision endpoint for the AI photo missions. */
@Serializable data object AiSettingsRoute
