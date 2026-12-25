package com.riyadm.wakenudge.missions.pose

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.nio.ByteBuffer

/**
 * Thin wrapper around MediaPipe's on-device Pose Landmarker (model from assets, CPU, IMAGE mode). Everything runs
 * offline on the phone; frames are never stored or sent anywhere.
 *
 * [detect] is throttled to at most one run per [MIN_INTERVAL_MS] so the camera thread stays responsive. Call [isDue]
 * before converting a camera frame (conversion is the expensive part) and [detect] with the same timestamp; call from
 * one background thread. [close] is safe to call from another thread while a detection is running.
 */
internal class PoseLandmarkerHelper private constructor(private val landmarker: PoseLandmarker) {
    private val lock = Any()
    private var closed = false
    private var lastDetectAtMs = Long.MIN_VALUE

    /** True when at least [MIN_INTERVAL_MS] has passed since the previous detection and the helper is still open. */
    fun isDue(nowMs: Long = SystemClock.elapsedRealtime()): Boolean = synchronized(lock) {
        !closed && isDueLocked(nowMs)
    }

    /**
     * Runs pose detection on an upright [bitmap] (the bitmap may be reused by the caller once this returns). Returns
     * the 33 normalized landmarks, or null when throttled, when no pose was found, or when detection failed.
     */
    fun detect(bitmap: Bitmap, nowMs: Long = SystemClock.elapsedRealtime()): List<PosePoint>? {
        synchronized(lock) {
            if (closed || !isDueLocked(nowMs)) return null
            lastDetectAtMs = nowMs
            return runCatching {
                val result = landmarker.detect(BitmapImageBuilder(bitmap).build())
                result.landmarks().firstOrNull()?.map { point ->
                    PosePoint(point.x(), point.y(), point.visibility().orElse(1f))
                }
            }.getOrNull()
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { landmarker.close() }
        }
    }

    private fun isDueLocked(nowMs: Long): Boolean =
        lastDetectAtMs == Long.MIN_VALUE || nowMs - lastDetectAtMs >= MIN_INTERVAL_MS

    companion object {
        const val MODEL_ASSET = "pose_landmarker_lite.task"
        const val MIN_INTERVAL_MS = 120L

        /** Why the last [create] failed, for the notice shown when the model cannot be loaded; null when it worked. */
        @Volatile var lastError: String? = null
            private set

        /**
         * Loads the bundled model; returns null (never throws) when the model or native library cannot be loaded.
         * First tries the asset path; if that fails (for example a compressed asset the native loader cannot open), reads
         * the asset into a direct buffer and hands that to MediaPipe instead.
         */
        fun create(context: Context): PoseLandmarkerHelper? {
            val app = context.applicationContext ?: context
            val errors = mutableListOf<String>()
            runCatching {
                createWith(app) { BaseOptions.builder().setModelAssetPath(MODEL_ASSET) }
            }.onSuccess {
                lastError = null
                return it
            }.onFailure { e ->
                errors += "asset: ${e.describe()}"
            }
            runCatching {
                val bytes = app.assets.open(MODEL_ASSET).use { it.readBytes() }
                val buffer = ByteBuffer.allocateDirect(bytes.size).also {
                    it.put(bytes)
                    it.rewind()
                }
                createWith(app) { BaseOptions.builder().setModelAssetBuffer(buffer) }
            }.onSuccess {
                lastError = null
                return it
            }.onFailure { e ->
                errors += "buffer: ${e.describe()}"
            }
            lastError = errors.joinToString("; ")
            return null
        }

        /** The exception and its causes, so the notice shows the real reason (e.g. a missing class inside a wrapper). */
        private fun Throwable.describe(): String {
            val parts = mutableListOf<String>()
            var t: Throwable? = this
            while (t != null && parts.size < 5) {
                parts += "${t.javaClass.simpleName}: ${t.message ?: "no message"}"
                val next = t.cause
                if (next === t) break
                t = next
            }
            return parts.joinToString(" <- ")
        }

        private fun createWith(context: Context, base: () -> BaseOptions.Builder): PoseLandmarkerHelper {
            val baseOptions = base().setDelegate(Delegate.CPU).build()
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setNumPoses(1)
                .setMinPoseDetectionConfidence(0.5f)
                .setMinPosePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .build()
            return PoseLandmarkerHelper(PoseLandmarker.createFromOptions(context, options))
        }
    }
}
