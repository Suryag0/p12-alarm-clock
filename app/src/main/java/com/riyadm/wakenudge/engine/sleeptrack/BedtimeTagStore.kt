package com.riyadm.wakenudge.engine.sleeptrack

import android.content.Context
import androidx.core.content.edit
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.sleep.BedtimeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The token of this phone's bedtime tags; none while the feature is off. Credential-encrypted, like the rest of sleep
 * tracking. It is in no backup, neither Android's (the app opts out) nor the app's own file: a restored phone starts with
 * no tag, says so when one is touched, and setting the tag up again takes one touch. Carried over, the old phone and
 * anyone holding the backup file could start the microphone here.
 */
@Singleton
class BedtimeTagStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("bedtime_tag", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(BedtimeToken.fromHex(runCatching { prefs.getString(KEY, null) }.getOrNull()))
    val token: StateFlow<BedtimeToken?> = state.asStateFlow()

    fun save(token: BedtimeToken) {
        prefs.edit { putString(KEY, token.toHex()) }
        state.value = token
    }

    /** Every tag set up so far stops working; the next one gets a new token. */
    fun turnOff() {
        prefs.edit { remove(KEY) }
        state.value = null
    }

    private companion object {
        const val KEY = "token"
    }
}

/** A bedtime tag was touched; [tokenMatches] says whether it is one of this phone's. */
data class BedtimeTagTap(val tokenMatches: Boolean, val at: Long)

/**
 * Carries a touch from the activity the tag opens to the Track my sleep screen. In memory and not in the intent: the main
 * activity is exported too, and an extra saying "the token was right" could come from any app. A touch nobody picked up
 * in time is dropped, so opening the screen later never starts anything by itself.
 */
@Singleton
class BedtimeTagInbox @Inject constructor(private val time: TimeSource) {
    private val state = MutableStateFlow<BedtimeTagTap?>(null)
    val pending: StateFlow<BedtimeTagTap?> = state.asStateFlow()

    fun post(tokenMatches: Boolean) {
        state.value = BedtimeTagTap(tokenMatches, time.elapsedMillis())
    }

    /** The waiting touch, once. */
    fun take(): BedtimeTagTap? {
        val tap = state.value ?: return null
        if (!state.compareAndSet(tap, null)) return null
        return tap.takeIf { time.elapsedMillis() - it.at in 0..MAX_AGE_MS }
    }

    companion object {
        /** Enough for a cold start of the app on a slow phone. */
        const val MAX_AGE_MS = 30_000L
    }
}
