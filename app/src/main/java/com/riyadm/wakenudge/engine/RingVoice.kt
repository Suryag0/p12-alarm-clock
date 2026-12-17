package com.riyadm.wakenudge.engine

import kotlinx.coroutines.delay

/**
 * When a ring that is on must make no sound: an Emergency pause that silences, a call the ring waits for, a mute in a
 * mission or a volume key set to silence. One answer for everything that makes a sound, so the voice cannot go on speaking
 * through a pause the tone respects.
 */
object RingSilence {
    /** Quiet for an Emergency pause or a call: no sound and no vibration. */
    fun paused(s: RingSession, elapsedNow: Long, quietForCall: Boolean): Boolean =
        (s.pausedAt(elapsedNow) && s.pauseSilences) || quietForCall

    /** No sound at all right now: paused, or muted for a moment (vibration carries on through a mute). */
    fun silenced(s: RingSession, elapsedNow: Long, quietForCall: Boolean): Boolean =
        paused(s, elapsedNow, quietForCall) || s.silencedUntil > elapsedNow
}

/**
 * The spoken announcement of a ring: once after [firstDelayMs], then every [repeatMs], for as long as the caller keeps it
 * running. A turn that falls while the ring is [quiet] is skipped, not saved up: text-to-speech plays at the alarm
 * stream's volume whatever the tone is doing, so it has to be told to hold its tongue.
 */
internal class AnnouncementLoop(
    private val firstDelayMs: Long,
    private val repeatMs: Long,
    private val quiet: () -> Boolean,
    private val speak: () -> Unit,
) {
    suspend fun run() {
        delay(firstDelayMs)
        while (true) {
            if (!quiet()) speak()
            delay(repeatMs)
        }
    }
}
