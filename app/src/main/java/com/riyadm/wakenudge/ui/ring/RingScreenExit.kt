package com.riyadm.wakenudge.ui.ring

import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RingTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * What the ring screen does when the ring it shows ends: a moment of "You're up" after a dismissal from the screen, the
 * app the alarm opens, and then the screen goes. Unless another ring has begun by then: a queued alarm or timer starts the
 * moment the one before it ends, on this same screen, and the screen is the only place its missions can be done. Then it
 * stays, and nothing noted for the ring before is used for the new one. Free of the activity, so it is tested on the JVM.
 */
internal class RingScreenExit(
    private val sessions: StateFlow<RingSession?>,
    /** The ring now on screen, on every change of it: its brightness and screenshot rule. */
    private val onRing: (RingSession) -> Unit,
    /** Shows "You're up" (whether a still-awake check follows), or takes it away with null. */
    private val showYoureUp: (checkFollows: Boolean?) -> Unit,
    private val openApp: (alarmId: Long, app: String) -> Unit,
    private val close: () -> Unit,
    private val youreUpMs: Long = YOURE_UP_MS,
) {
    private class Ending(val target: RingTarget, val youreUp: Boolean?, val app: Pair<Long, String>?)

    @Volatile private var ending: Ending? = null

    /**
     * Noted just before the controller is asked to end [session] from this screen: whether "You're up" follows (and with
     * it, whether a still-awake check does; null for no message) and the app to open once the ring is over.
     */
    fun expect(session: RingSession, youreUp: Boolean?, app: Pair<Long, String>?) {
        ending = Ending(RingTarget.of(session), youreUp, app)
    }

    /** The controller refused: the ring goes on, and nothing follows it. */
    fun refused() {
        ending = null
    }

    /** Runs for as long as the screen exists. */
    suspend fun run() {
        // The last ring this screen showed; what [expect] noted counts only for that one.
        var shown: RingSession? = null
        var saidYoureUp = false
        // collectLatest: a ring that begins during the moment of "You're up" ends the wait.
        sessions.collectLatest { s ->
            if (s != null) {
                if (ending?.target?.matches(s) == false) ending = null
                if (saidYoureUp) {
                    saidYoureUp = false
                    showYoureUp(null)
                }
                shown = s
                onRing(s)
                return@collectLatest
            }
            // No ring seen yet: a stale launch, which the activity closes by itself.
            val ended = shown ?: return@collectLatest
            val noted = ending?.takeIf { it.target.matches(ended) }
            ending = null
            noted?.youreUp?.let { checkFollows ->
                saidYoureUp = true
                showYoureUp(checkFollows)
                delay(youreUpMs)
            }
            // A ring that began in this very instant has not reached the collector yet: look, rather than close under it.
            if (sessions.value != null) return@collectLatest
            noted?.app?.let { (alarmId, app) -> openApp(alarmId, app) }
            close()
        }
    }

    companion object {
        const val YOURE_UP_MS = 1_800L
    }
}
