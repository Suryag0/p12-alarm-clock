package com.riyadm.wakenudge.missions.pose

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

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

        /** Loads the bundled model; returns null (never throws) when the model or native library cannot be loaded. */
        fun create(context: Context): PoseLandmarkerHelper? = runCatching {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(Delegate.CPU)
                .build()
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setNumPoses(1)
                .setMinPoseDetectionConfidence(0.5f)
                .setMinPosePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .build()
            PoseLandmarkerHelper(PoseLandmarker.createFromOptions(context.applicationContext ?: context, options))
        }.getOrNull()
    }
}
