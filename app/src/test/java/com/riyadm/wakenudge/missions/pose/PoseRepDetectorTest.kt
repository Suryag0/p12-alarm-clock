package com.riyadm.wakenudge.missions.pose

import com.riyadm.wakenudge.domain.model.Difficulty
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseRepDetectorTest {
    /**
     * A pose whose only visible side is shoulder/hip ([a]) - elbow/knee ([b]) - wrist/ankle ([c]), bent by
     * [angleDegrees] at [b]. All other landmarks have visibility 0 so the other side is ignored.
     */
    private fun sidePose(a: Int, b: Int, c: Int, angleDegrees: Float, visibility: Float = 0.9f): List<PosePoint> {
        val points = MutableList(33) { PosePoint(0.5f, 0.5f, 0f) }
        val rad = angleDegrees * PI.toFloat() / 180f
        points[a] = PosePoint(0.4f, 0.4f, visibility)
        points[b] = PosePoint(0.4f, 0.6f, visibility)
        points[c] = PosePoint(0.4f + 0.2f * sin(rad), 0.6f - 0.2f * cos(rad), visibility)
        return points
    }

    private fun pushup(angle: Float, visibility: Float = 0.9f) = sidePose(11, 13, 15, angle, visibility)
    private fun squat(angle: Float, visibility: Float = 0.9f) = sidePose(23, 25, 27, angle, visibility)

    @Test
    fun angleDegreesMatchesGeometry() {
        val b = PosePoint(0f, 0f)
        assertEquals(90f, PoseRepDetector.angleDegrees(PosePoint(0f, -1f), b, PosePoint(1f, 0f)), 0.01f)
        assertEquals(180f, PoseRepDetector.angleDegrees(PosePoint(0f, -1f), b, PosePoint(0f, 1f)), 0.01f)
        assertEquals(45f, PoseRepDetector.angleDegrees(PosePoint(0f, -1f), b, PosePoint(1f, -1f)), 0.01f)
        assertEquals(0f, PoseRepDetector.angleDegrees(PosePoint(1f, 0f), b, PosePoint(2f, 0f)), 0.01f)
        assertEquals(180f, PoseRepDetector.angleDegrees(b, b, PosePoint(1f, 0f)), 0.01f)
        // The synthetic poses really have the angle they are built for.
        for (angle in listOf(60f, 90f, 120f, 165f)) {
            val pose = pushup(angle)
            assertEquals(angle, PoseRepDetector.angleDegrees(pose[11], pose[13], pose[15]), 0.05f)
        }
    }

    @Test
    fun pushupCountsExactReps() {
        val detector = PoseRepDetector.forPushup(Difficulty.MEDIUM)
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        assertTrue(detector.needsDown)
        var t = 0L
        fun feed(angle: Float): Boolean {
            t += 100
            return detector.onPose(pushup(angle), t)
        }
        var reps = 0
        repeat(5) {
            assertFalse(feed(165f))
            assertFalse(feed(140f))
            assertFalse(feed(110f))
            assertFalse(feed(90f)) // reaches the bottom (<= 95): phase DOWN
            assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
            assertFalse(detector.needsDown)
            assertFalse(feed(88f))
            assertFalse(feed(88f))
            assertFalse(feed(110f))
            assertFalse(feed(135f))
            if (feed(155f)) reps++ // back up (>= 150) after >= 400 ms
            assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        }
        assertEquals(5, reps)
    }

    @Test
    fun squatCountsExactReps() {
        val detector = PoseRepDetector.forSquat(Difficulty.HARD)
        var t = 0L
        fun feed(angle: Float): Boolean {
            t += 100
            return detector.onPose(squat(angle), t)
        }
        var reps = 0
        repeat(3) {
            assertFalse(feed(170f))
            assertFalse(feed(150f))
            assertFalse(feed(120f))
            assertFalse(feed(80f)) // <= 85: DOWN
            assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
            assertFalse(feed(80f))
            assertFalse(feed(100f))
            assertFalse(feed(130f))
            assertFalse(feed(150f))
            if (feed(165f)) reps++ // >= 160: rep
            assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        }
        assertEquals(3, reps)
    }

    @Test
    fun jitterWithinThresholdsDoesNotDoubleCount() {
        val detector = PoseRepDetector.forPushup(Difficulty.MEDIUM)
        var t = 0L
        fun feed(angle: Float): Boolean {
            t += 100
            return detector.onPose(pushup(angle), t)
        }
        var reps = 0
        assertFalse(feed(160f))
        if (feed(94f)) reps++
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        // Wobbling across the down threshold stays in DOWN and never counts.
        repeat(10) { i -> if (feed(if (i % 2 == 0) 96f else 94f)) reps++ }
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        // Wobbling just below the up threshold is not a rep either.
        repeat(5) { if (feed(149f)) reps++ }
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        // One clean rise above the up threshold counts exactly one rep.
        if (feed(151f)) reps++
        assertEquals(1, reps)
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        // Wobbling around the up threshold and inside the band after the rep adds nothing.
        repeat(10) { i -> if (feed(if (i % 2 == 0) 149f else 151f)) reps++ }
        repeat(5) { if (feed(120f)) reps++ }
        assertEquals(1, reps)
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
    }

    @Test
    fun lowVisibilityAndMissingPoseAreIgnored() {
        val detector = PoseRepDetector.forSquat(Difficulty.MEDIUM)
        var t = 0L
        fun feed(angle: Float, visibility: Float = 0.9f): Boolean {
            t += 100
            return detector.onPose(squat(angle, visibility), t)
        }
        assertFalse(feed(165f))
        // Too faint to trust: even a full squat does nothing.
        assertFalse(feed(70f, visibility = 0.2f))
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        assertFalse(detector.onPose(null, t + 100))
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        // A valid bottom, then a faint "up" must not finish the rep.
        assertFalse(feed(80f))
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        assertFalse(feed(165f, visibility = 0.3f))
        assertFalse(feed(100f))
        assertFalse(feed(100f))
        assertFalse(feed(100f))
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        assertTrue(feed(165f))
    }

    @Test
    fun incompleteDownDoesNotCount() {
        val detector = PoseRepDetector.forPushup(Difficulty.MEDIUM)
        var t = 0L
        fun feed(angle: Float): Boolean {
            t += 100
            return detector.onPose(pushup(angle), t)
        }
        assertFalse(feed(165f))
        // 100 is above the MEDIUM down threshold (95): not a rep, phase stays UP.
        repeat(6) { assertFalse(feed(100f)) }
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        assertFalse(feed(165f))

        // EASY accepts the same depth (down <= 105) and a lower top (up >= 140).
        val easy = PoseRepDetector.forPushup(Difficulty.EASY)
        var et = 0L
        fun feedEasy(angle: Float): Boolean {
            et += 100
            return easy.onPose(pushup(angle), et)
        }
        assertFalse(feedEasy(165f))
        assertFalse(feedEasy(100f))
        assertEquals(PoseRepDetector.Phase.DOWN, easy.phase)
        assertFalse(feedEasy(100f))
        assertFalse(feedEasy(100f))
        assertFalse(feedEasy(100f))
        assertTrue(feedEasy(140f))
    }

    @Test
    fun tooFastBounceIsNotARep() {
        val detector = PoseRepDetector.forPushup(Difficulty.MEDIUM)
        var t = 0L
        fun feed(angle: Float): Boolean {
            t += 100
            return detector.onPose(pushup(angle), t)
        }
        assertFalse(feed(165f))
        assertFalse(feed(80f)) // DOWN
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        // Up again after only 100 ms: a glitch, reset to UP without counting.
        assertFalse(feed(165f))
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        // A real rep afterwards still counts.
        assertFalse(feed(80f))
        assertFalse(feed(80f))
        assertFalse(feed(80f))
        assertFalse(feed(80f))
        assertTrue(feed(165f))
    }

    @Test
    fun hardNeedsDeeperDownAndHigherUp() {
        val detector = PoseRepDetector.forSquat(Difficulty.HARD)
        var t = 0L
        fun feed(angle: Float): Boolean {
            t += 100
            return detector.onPose(squat(angle), t)
        }
        assertFalse(feed(170f))
        // 90 is not below the HARD down threshold (85).
        repeat(5) { assertFalse(feed(90f)) }
        assertEquals(PoseRepDetector.Phase.UP, detector.phase)
        assertFalse(feed(85f))
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        assertFalse(feed(85f))
        assertFalse(feed(85f))
        assertFalse(feed(85f))
        assertFalse(feed(159f)) // not high enough to finish (>= 160)
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        assertTrue(feed(160f))
    }

    @Test
    fun usesTheMoreVisibleSide() {
        val detector = PoseRepDetector.forPushup(Difficulty.MEDIUM)
        fun both(leftAngle: Float, leftVis: Float, rightAngle: Float, rightVis: Float): List<PosePoint> {
            val points = MutableList(33) { PosePoint(0.5f, 0.5f, 0f) }
            fun put(shoulder: Int, elbow: Int, wrist: Int, angle: Float, vis: Float) {
                val rad = angle * PI.toFloat() / 180f
                points[shoulder] = PosePoint(0.4f, 0.4f, vis)
                points[elbow] = PosePoint(0.4f, 0.6f, vis)
                points[wrist] = PosePoint(0.4f + 0.2f * sin(rad), 0.6f - 0.2f * cos(rad), vis)
            }
            put(11, 13, 15, leftAngle, leftVis)
            put(12, 14, 16, rightAngle, rightVis)
            return points
        }
        var t = 0L
        fun feed(pose: List<PosePoint>): Boolean {
            t += 100
            return detector.onPose(pose, t)
        }
        // Left arm is bent (DOWN) and more visible; the fainter right arm reads straight throughout.
        assertFalse(feed(both(80f, 0.9f, 170f, 0.6f)))
        assertEquals(PoseRepDetector.Phase.DOWN, detector.phase)
        assertFalse(feed(both(80f, 0.9f, 170f, 0.6f)))
        assertFalse(feed(both(80f, 0.9f, 170f, 0.6f)))
        assertFalse(feed(both(80f, 0.9f, 170f, 0.6f)))
        assertTrue(feed(both(170f, 0.9f, 170f, 0.6f)))
    }
}
