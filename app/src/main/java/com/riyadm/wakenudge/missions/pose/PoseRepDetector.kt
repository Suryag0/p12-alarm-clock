package com.riyadm.wakenudge.missions.pose

import com.riyadm.wakenudge.domain.model.Difficulty
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.sqrt

/** One MediaPipe pose landmark in normalized upright-image coordinates (0..1), with its visibility score (0..1). */
data class PosePoint(val x: Float, val y: Float, val visibility: Float = 1f)

/**
 * Counts push-up / squat repetitions from MediaPipe pose landmarks. Pure Kotlin, so it is unit-testable without Android.
 *
 * The joint angle is measured on whichever body side is more visible (left/right shoulder-elbow-wrist for push-ups,
 * hip-knee-ankle for squats) and fed through a hysteresis state machine: a rep starts when the angle drops to
 * [downAngle] (phase [Phase.DOWN]) and completes when the angle rises back to [upAngle] at least [minRepDurationMs]
 * later. Wobbles inside the band between the two thresholds can neither start nor finish a rep, and frames where the
 * needed landmarks are missing or not visible enough are ignored (the state is kept).
 */
class PoseRepDetector(
    private val downAngle: Float,
    private val upAngle: Float,
    private val sides: List<Triple<Int, Int, Int>>,
    private val minRepDurationMs: Long = MIN_REP_DURATION_MS,
    private val minVisibility: Float = MIN_VISIBILITY,
) {
    init {
        require(upAngle > downAngle) { "upAngle ($upAngle) must be above downAngle ($downAngle)" }
    }

    enum class Phase {
        /** Extended / standing: waiting for the angle to drop to [downAngle]. */
        UP,

        /** Bottom of the movement: waiting for the angle to rise back to [upAngle]. */
        DOWN,
    }

    var phase: Phase = Phase.UP
        private set

    /** True while the user still has to go down to start the next rep. */
    val needsDown: Boolean get() = phase == Phase.UP

    private var downAtMs: Long = -1L

    /**
     * Feeds one frame's landmarks (all 33 MediaPipe points, or null when no pose was found); returns true when this
     * frame completes a rep. [timestampMs] must be monotonic elapsed-realtime milliseconds.
     */
    fun onPose(landmarks: List<PosePoint>?, timestampMs: Long): Boolean {
        val angle = measureAngle(landmarks) ?: return false
        when (phase) {
            Phase.UP -> if (angle <= downAngle) {
                phase = Phase.DOWN
                downAtMs = timestampMs
            }
            Phase.DOWN -> if (angle >= upAngle) {
                val heldMs = timestampMs - downAtMs
                phase = Phase.UP
                downAtMs = -1L
                // Coming straight back up before the minimum duration is a glitch, not a rep: reset without counting.
                return heldMs >= minRepDurationMs
            }
        }
        return false
    }

    private fun measureAngle(landmarks: List<PosePoint>?): Float? {
        if (landmarks == null) return null
        var bestAngle: Float? = null
        var bestVisibility = -1f
        for ((a, b, c) in sides) {
            if (a >= landmarks.size || b >= landmarks.size || c >= landmarks.size) continue
            val pa = landmarks[a]
            val pb = landmarks[b]
            val pc = landmarks[c]
            if (pa.visibility < minVisibility || pb.visibility < minVisibility || pc.visibility < minVisibility) continue
            val visibility = (pa.visibility + pb.visibility + pc.visibility) / 3f
            if (visibility > bestVisibility) {
                bestVisibility = visibility
                bestAngle = angleDegrees(pa, pb, pc)
            }
        }
        return bestAngle
    }

    companion object {
        const val MIN_REP_DURATION_MS = 400L
        const val MIN_VISIBILITY = 0.5f

        // MediaPipe pose landmark indices.
        private const val LEFT_SHOULDER = 11
        private const val RIGHT_SHOULDER = 12
        private const val LEFT_ELBOW = 13
        private const val RIGHT_ELBOW = 14
        private const val LEFT_WRIST = 15
        private const val RIGHT_WRIST = 16
        private const val LEFT_HIP = 23
        private const val RIGHT_HIP = 24
        private const val LEFT_KNEE = 25
        private const val RIGHT_KNEE = 26
        private const val LEFT_ANKLE = 27
        private const val RIGHT_ANKLE = 28

        /** Angle at [b] in degrees (0..180) between the segments b-a and b-c. A collapsed (zero-length) limb reads 180. */
        fun angleDegrees(a: PosePoint, b: PosePoint, c: PosePoint): Float {
            val bax = a.x - b.x
            val bay = a.y - b.y
            val bcx = c.x - b.x
            val bcy = c.y - b.y
            val lengths = sqrt(bax * bax + bay * bay) * sqrt(bcx * bcx + bcy * bcy)
            if (lengths < 1e-6f) return 180f
            val cosine = ((bax * bcx + bay * bcy) / lengths).coerceIn(-1f, 1f)
            return (acos(cosine.toDouble()) * 180.0 / PI).toFloat()
        }

        fun forPushup(difficulty: Difficulty): PoseRepDetector = create(
            difficulty,
            sides = listOf(
                Triple(LEFT_SHOULDER, LEFT_ELBOW, LEFT_WRIST),
                Triple(RIGHT_SHOULDER, RIGHT_ELBOW, RIGHT_WRIST),
            ),
        )

        fun forSquat(difficulty: Difficulty): PoseRepDetector = create(
            difficulty,
            sides = listOf(
                Triple(LEFT_HIP, LEFT_KNEE, LEFT_ANKLE),
                Triple(RIGHT_HIP, RIGHT_KNEE, RIGHT_ANKLE),
            ),
        )

        private fun create(difficulty: Difficulty, sides: List<Triple<Int, Int, Int>>): PoseRepDetector = when (difficulty) {
            Difficulty.EASY -> PoseRepDetector(downAngle = 105f, upAngle = 140f, sides = sides)
            Difficulty.MEDIUM -> PoseRepDetector(downAngle = 95f, upAngle = 150f, sides = sides)
            Difficulty.HARD -> PoseRepDetector(downAngle = 85f, upAngle = 160f, sides = sides)
        }
    }
}
