package com.riyadm.wakenudge.engine

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ring starts that Android has been asked for but that have not reached the ring service yet.
 *
 * `startForegroundService` returns at once; `onStartCommand` runs later, on the main thread. A ring that ended in between
 * found nothing waiting and stopped the service, with the new ring's start still in the main thread's queue: that start
 * then ran on a service being destroyed and its ring was lost, and stopping a service that still owes Android a
 * `startForeground` is what the system answers with a crash. So a start counts from the moment it is asked for
 * ([asked]) until it reaches the service or Android refuses it ([settled]), and the service does not stop while one is on
 * its way ([anyOnTheWay]).
 *
 * A start that never arrives must not keep the service up for good, so each one only counts for [GRACE_MS]. Tokens are
 * per process: a start Android redelivers after the process died carries an old one, which settles nothing here.
 */
@Singleton
class RingStarts @Inject constructor() {
    /** Token to when it was asked for, on the elapsed clock. */
    private val onTheWay = ConcurrentHashMap<Long, Long>()
    private val tokens = AtomicLong(ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE / 2))

    /** A start is about to be asked of Android. Returns the token to send with it. */
    fun asked(elapsedNow: Long): Long {
        val token = tokens.incrementAndGet()
        onTheWay[token] = elapsedNow
        return token
    }

    /** The start reached the service, or Android refused it. Unknown tokens (none, or one from an earlier process) are ignored. */
    fun settled(token: Long) {
        onTheWay.remove(token)
    }

    /** Whether a start asked for in the last [GRACE_MS] has still to reach the service. */
    fun anyOnTheWay(elapsedNow: Long): Boolean {
        onTheWay.values.removeIf { elapsedNow - it !in 0..GRACE_MS }
        return onTheWay.isNotEmpty()
    }

    companion object {
        /** Far longer than the main thread takes to get to a start, far shorter than anyone would notice an idle service. */
        const val GRACE_MS = 10_000L

        /** What an intent without a token reads as. Never handed out. */
        const val NO_TOKEN = 0L
    }
}
