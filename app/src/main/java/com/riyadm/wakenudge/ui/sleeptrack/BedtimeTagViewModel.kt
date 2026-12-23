package com.riyadm.wakenudge.ui.sleeptrack

import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.data.sleep.SleepRepository
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.repository.HistoryRepository
import com.riyadm.wakenudge.domain.sleep.BedtimeTagFormat
import com.riyadm.wakenudge.domain.sleep.BedtimeTagOutcome
import com.riyadm.wakenudge.domain.sleep.BedtimeTagPolicy
import com.riyadm.wakenudge.domain.sleep.BedtimeTagSetup
import com.riyadm.wakenudge.domain.sleep.BedtimeToken
import com.riyadm.wakenudge.domain.sleep.TagWriteResult
import com.riyadm.wakenudge.engine.RingSessionStore
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagInbox
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagStore
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagTap
import com.riyadm.wakenudge.engine.sleeptrack.MovementSensor
import com.riyadm.wakenudge.engine.sleeptrack.NdefTagPort
import com.riyadm.wakenudge.engine.sleeptrack.SleepTracker
import com.riyadm.wakenudge.missions.nfc.letGoOf
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the set-up sheet is. */
sealed interface TagSetupStep {
    data object Waiting : TagSetupStep
    data object Working : TagSetupStep
    data class Done(val result: TagWriteResult) : TagSetupStep
}

/** The bedtime tag on Track my sleep: setting one up, turning it off, and answering a touch. */
@HiltViewModel
class BedtimeTagViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: BedtimeTagStore,
    private val inbox: BedtimeTagInbox,
    private val tracker: SleepTracker,
    private val rings: RingSessionStore,
    private val history: HistoryRepository,
    private val nights: SleepRepository,
    private val time: TimeSource,
) : ViewModel() {
    val adapter: NfcAdapter? = runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()

    /** Only where a tag can be read and a night can be tracked. */
    val available: Boolean = adapter != null && MovementSensor.available(context)

    val on: StateFlow<Boolean> = store.token.map { it != null }.stateIn(viewModelScope, SharingStarted.Eagerly, store.token.value != null)

    fun turnOff() = store.turnOff()

    // ---- a touch ---------------------------------------------------------------------------------------------------

    val touched: StateFlow<BedtimeTagTap?> = inbox.pending

    /** Decides about the waiting touch with everything as it is now, or null when there is none. */
    suspend fun answer(permissionMissing: () -> Boolean): BedtimeTagOutcome? {
        val tap = inbox.take() ?: return null
        val snoozed = tap.tokenMatches && known { snoozePending() }
        val justUp = tap.tokenMatches && known { gotUpJustNow() }
        return BedtimeTagPolicy.decide(
            alarmOn = rings.current != null || rings.isUiVisible.value,
            tokenMatches = tap.tokenMatches,
            tracking = tracker.isActive,
            snoozed = snoozed,
            justUp = justUp,
            permissionMissing = permissionMissing(),
        )
    }

    private suspend fun snoozePending(): Boolean {
        val now = time.nowMillis()
        return history.withFollowUps().any { it.snoozeUntil > now }
    }

    private suspend fun gotUpJustNow(): Boolean = BedtimeTagPolicy.justUp(
        now = time.nowMillis(),
        lastNight = nights.lastNightSpan(),
        alarmEndedAt = history.recent(RECENT_ALARMS).filter { it.outcome in ENDED_BY_HAND }.mapNotNull { it.endedAt }.maxOrNull(),
    )

    /** Only what is known for sure counts: storage that cannot be read does not keep anyone from tracking. */
    private suspend fun known(check: suspend () -> Boolean): Boolean = try {
        check()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    // ---- setting one up --------------------------------------------------------------------------------------------

    private var token = newOrCurrentToken()
    private var setup = newSetup()
    private var lastTag: Tag? = null
    private val _step = MutableStateFlow<TagSetupStep>(TagSetupStep.Waiting)
    val step: StateFlow<TagSetupStep> = _step.asStateFlow()

    /** Another tag gets the same token, so several tags (or a replacement) work side by side. */
    private fun newOrCurrentToken() = store.token.value ?: BedtimeToken.random()
    private fun newSetup() = BedtimeTagSetup(BedtimeTagFormat(context.packageName), token)

    fun openSheet() {
        token = newOrCurrentToken()
        setup = newSetup()
        lastTag = null
        _step.value = TagSetupStep.Waiting
    }

    /** Closing with a tag still under the phone must not have Android open it there and then. */
    fun closeSheet() {
        lastTag?.let { letGoOf(adapter, it) }
        lastTag = null
    }

    fun onTag(tag: Tag) {
        if (_step.value == TagSetupStep.Working) return
        lastTag = tag
        attempt(tag)
    }

    /** Yes to "Replace it?": at once if the tag is still there, otherwise at its next touch. */
    fun replace() {
        val tag = lastTag ?: return
        if (_step.value == TagSetupStep.Working) return
        setup.allowOverwrite(tag.id)
        attempt(tag)
    }

    private fun attempt(tag: Tag) {
        _step.value = TagSetupStep.Working
        val setup = setup
        val token = token
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { setup.attempt(tag.id, NdefTagPort(tag)) }.getOrDefault(TagWriteResult.FAILED) }
            if (result == TagWriteResult.READY) {
                store.save(token)
                letGoOf(adapter, tag)
            }
            _step.value = TagSetupStep.Done(result)
        }
    }

    private companion object {
        /** Several alarms can end within the same few minutes. */
        const val RECENT_ALARMS = 10

        /** Not an alarm nobody answered: whoever slept through it did not get up. */
        val ENDED_BY_HAND = setOf(AlarmOutcome.DISMISSED, AlarmOutcome.EMERGENCY_STOPPED)
    }
}
