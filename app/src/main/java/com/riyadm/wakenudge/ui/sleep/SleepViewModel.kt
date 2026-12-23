package com.riyadm.wakenudge.ui.sleep

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.data.sleep.SleepNights
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.BedtimeSettings
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.sleep.Night
import com.riyadm.wakenudge.domain.sleep.SleepDebt
import com.riyadm.wakenudge.domain.sleep.score
import com.riyadm.wakenudge.ui.util.persist
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SleepViewModel @Inject constructor(
    private val settingsRepo: SettingsRepository,
    private val scheduler: AlarmScheduler,
    sleepNights: SleepNights,
    time: TimeSource,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    /** The wake time of the user's next alarm, offered as the planner's starting point. */
    private val _nextWake = MutableStateFlow<LocalTime?>(null)
    val nextWake: StateFlow<LocalTime?> = _nextWake.asStateFlow()

    /**
     * The sleep score card: the latest night of the last 7 days that has a score. A nap or a night with too little data
     * after it does not hide it.
     */
    val lastScored: StateFlow<LastScored> = run {
        val now = time.nowMillis()
        combine(sleepNights.observe(now - RECENT_MS, Long.MAX_VALUE), sleepNights.observeHasAny()) { view, any ->
            LastScored(loaded = true, night = view.nights.filter { it.score != null }.maxByOrNull { it.endedAt }, anyNight = any || view.nights.isNotEmpty())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LastScored())

    /**
     * Sleep debt over the last two weeks against the user's sleep need, which is stored as the bedtime settings' sleep
     * goal. Read-only on the sleep data; no alarm reads it.
     */
    val sleepDebt: StateFlow<DebtState> = run {
        val zone = time.zone()
        val today = time.now().toLocalDate()
        val from = SleepDebt.windowStart(today).atStartOfDay(zone).toInstant().toEpochMilli()
        val need = settingsRepo.settings.map { it.bedtime.sleepGoalMinutes }.distinctUntilChanged()
        combine(sleepNights.observe(from, Long.MAX_VALUE), need) { view, needMinutes ->
            DebtState(
                loaded = true, result = SleepDebt.of(view.nights, needMinutes, today, zone), needMinutes = needMinutes,
                otherApps = view.nights.any { it.health != null },
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DebtState())

    init {
        viewModelScope.launch { _nextWake.value = scheduler.nextAlarm()?.at?.toLocalTime() }
    }

    fun setLowBatteryWarning(on: Boolean) = viewModelScope.launch {
        settingsRepo.update { it.copy(lowBatteryWarning = on) }
    }

    fun updateBedtime(block: (BedtimeSettings) -> BedtimeSettings) = persist {
        settingsRepo.update { it.copy(bedtime = block(it.bedtime)) }
        scheduler.refreshBedtime()
    }

    /** One step of the sleep need stepper. Only the sleep debt reads it, so nothing is rescheduled. */
    fun stepSleepNeed(up: Boolean) = persist {
        settingsRepo.update { it.copy(bedtime = it.bedtime.copy(sleepGoalMinutes = SleepDebt.stepNeed(it.bedtime.sleepGoalMinutes, up))) }
    }
}

data class DebtState(val loaded: Boolean = false, val result: SleepDebt.Result? = null, val needMinutes: Int = 8 * 60, val otherApps: Boolean = false)

data class LastScored(val loaded: Boolean = false, val night: Night? = null, val anyNight: Boolean = false)

private const val RECENT_MS = 7L * 24 * 60 * 60_000L
