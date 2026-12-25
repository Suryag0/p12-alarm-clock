package com.riyadm.wakenudge.missions.pose

import android.Manifest
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Size
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NoPhotography
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.MissionConfig
import com.riyadm.wakenudge.missions.FallbackReason
import com.riyadm.wakenudge.missions.camera.CameraAnalysisView
import com.riyadm.wakenudge.missions.camera.FrameSampling
import com.riyadm.wakenudge.missions.photo.RgbImage
import com.riyadm.wakenudge.missions.ui.MissionNotice
import com.riyadm.wakenudge.missions.ui.MissionPrompt
import com.riyadm.wakenudge.missions.ui.MissionScaffold
import com.riyadm.wakenudge.missions.ui.PermissionGate
import com.riyadm.wakenudge.missions.ui.ReportFallback
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Longest side of the upright frame handed to the pose model: plenty for body landmarks, cheap to convert. */
private const val DETECT_LONG_SIDE = 256

/** Landmarks fainter than this are left out of the skeleton overlay (the rep counter itself is stricter). */
private const val OVERLAY_MIN_VISIBILITY = 0.3f

private const val MAX_REPS = 100

/** Highest MediaPipe landmark index drawn (right ankle); lists shorter than this are not drawn. */
private const val MAX_LANDMARK_INDEX = 28

/** Body connections of the skeleton overlay: shoulders, arms, torso, hips, legs (MediaPipe pose indices). */
private val PoseConnections = listOf(
    11 to 12,
    11 to 13, 13 to 15,
    12 to 14, 14 to 16,
    11 to 23, 12 to 24,
    23 to 24,
    23 to 25, 25 to 27,
    24 to 26, 26 to 28,
)

private val PoseJoints = intArrayOf(11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28)

private enum class PoseKind(
    @StringRes val titleRes: Int,
    @StringRes val hintRes: Int,
    @StringRes val upCueRes: Int,
) {
    PUSHUP(R.string.mission_pose_pushup_prompt, R.string.mission_pose_pushup_hint, R.string.mission_pose_cue_pushup),
    SQUAT(R.string.mission_pose_squat_prompt, R.string.mission_pose_squat_hint, R.string.mission_pose_cue_squat_up),
}

/** Count [MissionConfig.count] push-ups, seen by the camera and counted on the phone by MediaPipe pose landmarks. */
@Composable
internal fun PosePushupMission(config: MissionConfig, onInteraction: () -> Unit, onComplete: () -> Unit) =
    PoseMission(PoseKind.PUSHUP, config, onInteraction, onComplete)

/** Count [MissionConfig.count] squats, seen by the camera and counted on the phone by MediaPipe pose landmarks. */
@Composable
internal fun PoseSquatMission(config: MissionConfig, onInteraction: () -> Unit, onComplete: () -> Unit) =
    PoseMission(PoseKind.SQUAT, config, onInteraction, onComplete)

@Composable
private fun PoseMission(kind: PoseKind, config: MissionConfig, onInteraction: () -> Unit, onComplete: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalWakeHaptics.current
    val scope = rememberCoroutineScope()
    val latestOnInteraction by rememberUpdatedState(onInteraction)
    val total = config.count.coerceIn(1, MAX_REPS)
    var reps by rememberSaveable { mutableIntStateOf(0) }
    var finished by rememberSaveable { mutableStateOf(false) }
    var phase by remember { mutableStateOf(PoseRepDetector.Phase.UP) }
    var landmarks by remember { mutableStateOf<List<PosePoint>?>(null) }
    // Width / height of the upright frame the landmarks refer to (portrait 3:4 until the first frame arrives).
    var frameAspect by remember { mutableFloatStateOf(3f / 4f) }
    var cameraProblem by remember { mutableStateOf<FallbackReason?>(null) }
    val detector = remember(kind, config.difficulty) {
        when (kind) {
            PoseKind.PUSHUP -> PoseRepDetector.forPushup(config.difficulty)
            PoseKind.SQUAT -> PoseRepDetector.forSquat(config.difficulty)
        }
    }
    // Loading the bundled model takes a moment; a failure is shown as a notice (and hands over to the backup mission).
    val helper = remember { PoseLandmarkerHelper.create(context) }
    DisposableEffect(helper) {
        onDispose { helper?.close() }
    }
    val scratch = remember { BitmapScratch() }

    LaunchedEffect(finished) {
        if (finished) {
            delay(450)
            onComplete()
        }
    }

    if (helper == null) {
        MissionScaffold(scrollable = false, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MissionPrompt(stringResource(kind.titleRes), body = stringResource(kind.hintRes))
            ReportFallback(FallbackReason.CAMERA_FAILED)
            MissionNotice(
                icon = Icons.Filled.NoPhotography,
                title = stringResource(R.string.mission_pose_model_failed_title),
                body = stringResource(R.string.mission_pose_model_failed_body) +
                    (PoseLandmarkerHelper.lastError?.let { "\n\n$it" } ?: ""),
                modifier = Modifier.weight(1f),
                scrollable = true,
            )
        }
        return
    }
    PermissionGate(
        permission = Manifest.permission.CAMERA,
        icon = Icons.Filled.PhotoCamera,
        title = stringResource(R.string.mission_camera_permission_title),
        rationale = stringResource(R.string.mission_pose_permission_rationale),
        modifier = Modifier.fillMaxSize(),
    ) {
        val problem = cameraProblem
        if (problem != null) {
            MissionScaffold(scrollable = false, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MissionPrompt(stringResource(kind.titleRes), body = stringResource(kind.hintRes))
                ReportFallback(problem)
                MissionNotice(
                    icon = Icons.Filled.NoPhotography,
                    title = stringResource(R.string.mission_camera_failed_title),
                    body = stringResource(R.string.mission_camera_failed_body),
                    modifier = Modifier.weight(1f),
                    scrollable = true,
                )
            }
        } else {
            // Full-screen front camera: the phone stands in front of the person, who faces it for push-ups or squats.
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                CameraAnalysisView(
                    modifier = Modifier.fillMaxSize(),
                    analysisSize = Size(640, 480),
                    preferFront = true,
                    onUnavailable = { cameraProblem = FallbackReason.CAMERA_FAILED },
                    onDark = { cameraProblem = FallbackReason.CAMERA_DARK },
                ) { image ->
                            if (finished) return@CameraAnalysisView
                            val now = SystemClock.elapsedRealtime()
                            if (!helper.isDue(now)) return@CameraAnalysisView
                            // Convert the upright frame (rotation applied, aspect kept) into a small bitmap for the model.
                            val (uprightW, uprightH) = FrameSampling.uprightSize(image)
                            val scale = DETECT_LONG_SIDE.toFloat() / maxOf(uprightW, uprightH)
                            val outW = (uprightW * scale).roundToInt().coerceAtLeast(16)
                            val outH = (uprightH * scale).roundToInt().coerceAtLeast(16)
                            val rgb = FrameSampling.rgb(image, outW, outH)
                            val pose = helper.detect(scratch.fill(rgb), now)
                            frameAspect = rgb.width.toFloat() / rgb.height
                            landmarks = pose
                            val repDone = detector.onPose(pose, now)
                            val newPhase = detector.phase
                            if (newPhase != phase) {
                                phase = newPhase
                                if (newPhase == PoseRepDetector.Phase.DOWN) {
                                    scope.launch {
                                        haptics.tick()
                                        latestOnInteraction()
                                    }
                                }
                            }
                            if (repDone) {
                                scope.launch {
                                    if (finished) return@launch
                                    reps++
                                    latestOnInteraction()
                                    if (reps >= total) {
                                        haptics.confirm()
                                        finished = true
                                    } else {
                                        haptics.threshold()
                                    }
                                }
                            }
                        }
                val pose = landmarks
                // The front camera preview is mirrored like a mirror, so mirror the landmarks to match it.
                if (pose != null) PoseSkeleton(pose, frameAspect, Modifier.fillMaxSize(), mirror = true)
                Column(
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PoseHud(
                        kind = kind,
                        reps = reps,
                        total = total,
                        phase = phase,
                        finished = finished,
                        poseSeen = pose != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(kind.hintRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/** Rep counter and the next-movement cue, on a dark scrim so it reads over any camera image. */
@Composable
private fun PoseHud(
    kind: PoseKind,
    reps: Int,
    total: Int,
    phase: PoseRepDetector.Phase,
    finished: Boolean,
    poseSeen: Boolean,
    modifier: Modifier = Modifier,
) {
    val cueRes = when {
        finished -> R.string.mission_pose_cue_done
        !poseSeen -> R.string.mission_pose_cue_nobody
        phase == PoseRepDetector.Phase.DOWN -> kind.upCueRes
        else -> R.string.mission_pose_cue_down
    }
    val shown = reps.coerceAtMost(total)
    val description = stringResource(R.string.mission_counter_description, shown, total)
    Column(
        modifier
            .clip(MaterialTheme.shapes.large)
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            stringResource(R.string.mission_pose_reps, shown, total),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.semantics { contentDescription = description },
        )
        Text(
            stringResource(cueRes),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (phase == PoseRepDetector.Phase.DOWN && poseSeen && !finished) MaterialTheme.colorScheme.tertiary else Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * Skeleton overlay: draws the body connections and joints from normalized landmarks. The preview fills its box
 * (centre-crop), so the upright detection frame is mapped onto the canvas the same way.
 */
@Composable
private fun PoseSkeleton(points: List<PosePoint>, frameAspect: Float, modifier: Modifier = Modifier, mirror: Boolean = false) {
    val lineColor = MaterialTheme.colorScheme.primary
    val jointColor = MaterialTheme.colorScheme.tertiary
    Canvas(modifier) {
        if (points.size <= MAX_LANDMARK_INDEX || frameAspect <= 0f) return@Canvas
        val scale = maxOf(size.width / frameAspect, size.height)
        val drawWidth = frameAspect * scale
        val offsetX = (size.width - drawWidth) / 2f
        val offsetY = (size.height - scale) / 2f
        fun map(point: PosePoint): Offset {
            val x = point.x.coerceIn(0f, 1f).let { if (mirror) 1f - it else it }
            return Offset(offsetX + x * drawWidth, offsetY + point.y.coerceIn(0f, 1f) * scale)
        }
        val stroke = 3.dp.toPx()
        for ((a, b) in PoseConnections) {
            val pa = points[a]
            val pb = points[b]
            if (pa.visibility < OVERLAY_MIN_VISIBILITY || pb.visibility < OVERLAY_MIN_VISIBILITY) continue
            drawLine(lineColor.copy(alpha = 0.9f), map(pa), map(pb), strokeWidth = stroke, cap = StrokeCap.Round)
        }
        val radius = 4.dp.toPx()
        for (index in PoseJoints) {
            val point = points[index]
            if (point.visibility < OVERLAY_MIN_VISIBILITY) continue
            drawCircle(color = jointColor, radius = radius, center = map(point))
        }
    }
}

/** Reuses one ARGB_8888 bitmap for every analysed frame so the camera thread does not allocate per frame. */
private class BitmapScratch {
    private var bitmap: Bitmap? = null

    fun fill(image: RgbImage): Bitmap {
        val target = bitmap?.takeIf { it.width == image.width && it.height == image.height }
            ?: Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        target.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height)
        return target
    }
}
