package com.riyadm.wakenudge.data.extras

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules

/** One open microphone, as [MicTake] uses it: mono 16-bit samples at [sampleRate]. */
internal interface Mic {
    val sampleRate: Int

    /** Blocks for up to [count] samples; zero or less when there is nothing more to read. */
    fun read(into: ShortArray, count: Int): Int
    fun stop()
    fun release()
}

/** Opens the microphone, which takes a moment. Null without the permission, or when the phone refuses (another app holds it, say). */
internal fun interface MicSource {
    fun open(): Mic?
}

/**
 * One take from the microphone for a recorded alarm sound: mono 16-bit, at most [RecordedSoundRules.MAX_SECONDS]. Used
 * only while the recorder sheet is on screen. [open] then [record] (blocking, on a background thread) until [stop] or the
 * limit; [stop] is safe from any thread and more than once, and returns at once. Nothing here is kept: the caller gets the
 * samples and decides.
 *
 * A take is used once, and [stop] is final whenever it comes: before [open], or while the microphone is still opening
 * (that takes a moment, on another thread), the take never listens.
 */
class MicTake internal constructor(private val source: MicSource) {
    constructor(context: Context) : this(AudioRecordSource(context))

    private val lock = Any()

    /** Set by [stop], for good. Guarded by [lock], as is handing over the microphone that has just opened. */
    private var stopped = false
    @Volatile private var running = false
    @Volatile private var mic: Mic? = null
    var sampleRate: Int = 0
        private set

    /**
     * Opens the microphone. False without the permission, or when the phone refuses (another app holds it, say). A take
     * that was stopped already is not a refusal: it is true, and [record] returns an empty take at once.
     */
    fun open(): Boolean {
        // Stopped before it began: the microphone is not opened at all.
        if (synchronized(lock) { stopped }) return true
        val opened = source.open() ?: return false
        sampleRate = opened.sampleRate
        val wanted = synchronized(lock) {
            if (!stopped) {
                mic = opened
                running = true
            }
            !stopped
        }
        // Stopped while it was opening (the sheet closed, the app left the screen, an alarm began): that stop found no
        // microphone to stop, and the take used to go on listening for its full length. It is let go here instead.
        if (!wanted) {
            opened.stop()
            opened.release()
        }
        return true
    }

    /**
     * Reads until [stop] or the limit and returns what was heard. [onFrame] gets the meter level (0..1) and the samples so
     * far about every 50 ms. Always releases the microphone before it returns.
     */
    fun record(onFrame: (level: Float, samples: Int) -> Unit): ShortArray {
        val m = mic ?: return ShortArray(0)
        val rate = sampleRate
        val buffer = ShortArray(RecordedSoundRules.maxSamples(rate))
        val frame = ShortArray(rate / 20)
        var filled = 0
        try {
            while (running && filled < buffer.size) {
                val n = m.read(frame, minOf(frame.size, buffer.size - filled))
                if (n <= 0) break
                frame.copyInto(buffer, filled, 0, n)
                filled += n
                onFrame(RecordedSoundRules.meterLevel(frame, n), filled)
            }
        } finally {
            running = false
            m.stop()
            m.release()
            if (mic === m) mic = null
        }
        return buffer.copyOf(filled)
    }

    /** Stops listening now, and for good. */
    fun stop() {
        val open = synchronized(lock) {
            stopped = true
            running = false
            mic
        }
        open?.stop()
    }
}

/** The phone's microphone through [AudioRecord], at the first sample rate it accepts. */
private class AudioRecordSource(private val context: Context) : MicSource {
    override fun open(): Mic? {
        if (!granted()) return null
        for (rate in intArrayOf(44_100, 48_000, 16_000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = try {
                if (!granted()) return null
                AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5 * 2))
            } catch (_: SecurityException) {
                return null
            } catch (_: Exception) {
                continue
            }
            if (r.state == AudioRecord.STATE_INITIALIZED) {
                val started = runCatching { r.startRecording(); r.recordingState == AudioRecord.RECORDSTATE_RECORDING }.getOrDefault(false)
                if (started) return AudioRecordMic(r, rate)
            }
            runCatching { r.release() }
        }
        return null
    }

    private fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}

private class AudioRecordMic(private val record: AudioRecord, override val sampleRate: Int) : Mic {
    override fun read(into: ShortArray, count: Int): Int = record.read(into, 0, count)

    override fun stop() {
        runCatching { record.stop() }
    }

    override fun release() {
        runCatching { record.release() }
    }
}
