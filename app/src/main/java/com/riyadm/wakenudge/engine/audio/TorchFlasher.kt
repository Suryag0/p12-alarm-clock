package com.riyadm.wakenudge.engine.audio

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.repository.DiagnosticsLog
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RingSessionStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * When the torch flashes for an ignored alarm, for people who may not hear it: only on an alarm set to
 * ([com.riyadm.wakenudge.domain.model.AntiOversleepSettings.torchWhenIgnored]), only once it got louder for being ignored,
 * never during an Emergency pause or a mute, never while a camera mission has the camera, and never faster than once a
 * second: on for half a second, off for half a second, well below the rates that can set off a seizure.
 */
object TorchFlashPolicy {
    const val HALF_PERIOD_MS = 500L

    fun shouldFlash(session: RingSession?, elapsedNow: Long, cameraInUse: Boolean): Boolean =
        session != null && !session.isTimer && session.phase == RingPhase.RINGING &&
            session.alarm.antiOversleep.torchWhenIgnored && session.intensified &&
            !session.pausedAt(elapsedNow) && session.silencedUntil <= elapsedNow && session.muteStartedAt == 0L &&
            !cameraInUse

    /** Whether a ring may flash at all, so nothing runs for the many rings that never will. */
    fun mayFlash(session: RingSession?): Boolean =
        session != null && !session.isTimer && session.alarm.antiOversleep.torchWhenIgnored

    /**
     * How long the torch must still stay dark at [now] before it may come on, given when it last came on and when it last
     * changed at all (all on one clock): a full period after the last time it came on, and half a period after it went
     * off. Whatever makes the flasher start over (a ring ending and the next beginning, a camera mission opening and
     * closing) is held to this, so the rate never depends on how often that happens. Switching off never waits.
     */
    fun waitBeforeOn(now: Long, lastOnAt: Long, lastChangeAt: Long): Long =
        maxOf(lastOnAt + 2 * HALF_PERIOD_MS - now, lastChangeAt + HALF_PERIOD_MS - now, 0L)
}

/** The phone's torch, or nothing if it has none. Returns false when the torch could not be set (the camera is in use). */
fun interface Torch {
    fun set(on: Boolean): Boolean
}

/** Set while a mission shows the camera: it needs the camera, and with it the flash, for itself. */
object CameraInUse {
    private val count = MutableStateFlow(0)
    val inUse: StateFlow<Int> = count.asStateFlow()

    fun acquire() = count.update { it + 1 }
    fun release() = count.update { (it - 1).coerceAtLeast(0) }

    private inline fun MutableStateFlow<Int>.update(f: (Int) -> Int) {
        while (true) {
            val v = value
            if (compareAndSet(v, f(v))) return
        }
    }
}

/**
 * Flashes the torch while [TorchFlashPolicy] says so. It watches the ring session and the camera, so the ring service
 * needs to know nothing about it; anything that goes wrong turns the torch off and stops, and never touches the ring.
 * It only ever switches off a torch it switched on.
 */
@Singleton
class TorchFlasher internal constructor(
    private val sessions: RingSessionStore,
    private val time: TimeSource,
    private val torch: Torch,
    private val log: DiagnosticsLog,
    private val cameraInUse: StateFlow<Int>,
) {
    @Inject constructor(
        sessions: RingSessionStore,
        time: TimeSource,
        @ApplicationContext context: Context,
        log: DiagnosticsLog,
    ) : this(sessions, time, CameraTorch(context), log, CameraInUse.inUse)

    private var job: Job? = null

    /** When the torch last came on and last changed, on the elapsed clock. They outlive the flash loop, which starts over. */
    private var lastOnAt = NEVER
    private var lastChangeAt = NEVER

    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch {
            // The loop starts over only for what really stops or allows the flashing: whether the ring may flash at all, and
            // the camera. The session itself is written many times a second (every touch, every sensor sample of a Shake
            // mission on a ring that stays escalated), and each of those used to switch the torch off and on again at once.
            // What the session says now is read inside the loop, every half period.
            combine(
                sessions.session.map { TorchFlashPolicy.mayFlash(it) }.distinctUntilChanged(),
                cameraInUse.map { it > 0 }.distinctUntilChanged(),
            ) { may, camera -> may to camera }.collectLatest { (may, camera) ->
                if (!may) return@collectLatest
                var lit = false
                try {
                    while (true) {
                        val now = time.elapsedMillis()
                        val want = TorchFlashPolicy.shouldFlash(sessions.current, now, camera) && !lit
                        if (want) {
                            // A loop that has just started over knows nothing of the flash before it: the clock does.
                            val wait = TorchFlashPolicy.waitBeforeOn(now, lastOnAt, lastChangeAt)
                            if (wait > 0) {
                                delay(wait)
                                continue
                            }
                        }
                        if (want != lit) {
                            if (!torch.set(want) && want) {
                                // The torch is busy or gone: try again later, never faster.
                                delay(TorchFlashPolicy.HALF_PERIOD_MS * 2)
                                continue
                            }
                            lit = want
                            lastChangeAt = now
                            if (want) lastOnAt = now
                        }
                        delay(TorchFlashPolicy.HALF_PERIOD_MS)
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    log.warn("Torch", "flashing stopped: ${t.message}")
                } finally {
                    if (lit) {
                        runCatching { torch.set(false) }
                        lastChangeAt = time.elapsedMillis()
                    }
                }
            }
        }
    }

    private companion object {
        /** Long before anything, without overflowing when a period is added. */
        const val NEVER = Long.MIN_VALUE / 2
    }
}

/** The back camera's flash through [CameraManager.setTorchMode], which needs no camera permission. */
private class CameraTorch(private val context: Context) : Torch {
    private val id: String? by lazy {
        runCatching {
            val manager = context.getSystemService(CameraManager::class.java) ?: return@runCatching null
            manager.cameraIdList.firstOrNull { id ->
                val c = manager.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        }.getOrNull()
    }

    override fun set(on: Boolean): Boolean {
        val camera = id ?: return false
        return runCatching { context.getSystemService(CameraManager::class.java)?.setTorchMode(camera, on); true }.getOrDefault(false)
    }
}
