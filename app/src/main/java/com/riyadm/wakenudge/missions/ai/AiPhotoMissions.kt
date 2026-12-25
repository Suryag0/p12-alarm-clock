package com.riyadm.wakenudge.missions.ai

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import android.util.Size
import androidx.annotation.StringRes
import androidx.camera.core.ImageProxy
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.NoPhotography
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.ai.AiVisionClient
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.Difficulty
import com.riyadm.wakenudge.domain.model.MissionConfig
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.missions.FallbackReason
import com.riyadm.wakenudge.missions.camera.CameraAnalysisView
import com.riyadm.wakenudge.missions.camera.FrameSampling
import com.riyadm.wakenudge.missions.ui.MissionButton
import com.riyadm.wakenudge.missions.ui.MissionButtonKind
import com.riyadm.wakenudge.missions.ui.MissionNotice
import com.riyadm.wakenudge.missions.ui.MissionPrompt
import com.riyadm.wakenudge.missions.ui.MissionScaffold
import com.riyadm.wakenudge.missions.ui.PermissionGate
import com.riyadm.wakenudge.missions.ui.PulsingBadge
import com.riyadm.wakenudge.missions.ui.ReportFallback
import com.riyadm.wakenudge.missions.ui.TouchTarget
import com.riyadm.wakenudge.ui.components.WavyLinearProgress
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 1.5 minutes of brushing between the two photos. */
private const val BRUSH_TIMER_MS = 90_000L

/** Longest side of the photo sent to the AI (smaller = faster upload, smaller saved state, still plenty for a vision model). */
private const val MAX_PHOTO_SIDE = 768

private const val JPEG_QUALITY = 70

/** Hilt entry point for reading the AI settings from a mission composable (missions are not ViewModels). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AiMissionEntryPoint {
    fun settingsRepository(): SettingsRepository
}

private fun aiSettings(context: android.content.Context): SettingsRepository =
    EntryPointAccessors.fromApplication(context.applicationContext, AiMissionEntryPoint::class.java).settingsRepository()

// ---- prompts sent to the vision model ----------------------------------------------------------------------------

private const val PROMPT_FORMAT = "Reply with ONLY a JSON object, no markdown and no extra text, in exactly this format: " +
    "{\"pass\": true, \"reason\": \"short reason (max 15 words)\"}. Set pass to false when it fails."

/**
 * EASY is lenient, MEDIUM is the normal bar, HARD is strict; the mission's difficulty picks the wording. All levels
 * accept a half-made bed: the bed may be large, the sleeping half is what has to be made, and the other half may hold
 * books, clothes or other items or be left unmade. The blanket/chadar may be spread on the bed or folded/laid on top,
 * and one or two pillows in the frame are fine.
 */
private fun bedPrompt(difficulty: Difficulty): String {
    val criteria = when (difficulty) {
        Difficulty.EASY ->
            "Be lenient (EASY level). A large bed only needs to be made on at least half of it (for example the side the person sleeps on); the other half may have books, clothes or other items, or be left unmade. PASS if a bed is visible and at least half of it is mostly made: the blanket, chadar, duvet or sheet is spread or laid over that half of the mattress. Wrinkles, one or two small items like a phone, books on the other half, or pillows out of place are okay.\n" +
                "FAIL if the bed is clearly unmade on both halves (blanket bunched up or pushed aside everywhere, mattress or sheets exposed), no bed is clearly visible, or the photo is too dark or blurry to tell."
        Difficulty.MEDIUM ->
            "A large bed only needs to be made on at least half of it (for example the side the person sleeps on); the other half may have books, clothes or other items, or be left unmade. The blanket, chadar or duvet may be pulled up over the bed or neatly folded/laid on top of it, and one or two pillows in the frame are fine. PASS only if at least half of the bed is clearly made: the blanket, chadar or duvet covers or is laid neatly on that half, and that half has no loose items lying on it.\n" +
                "FAIL if neither half of the bed is made (the blanket is bunched up or pushed aside on the whole bed, mattress or sheets exposed), no bed is clearly visible, or the photo is too dark or blurry to tell."
        Difficulty.HARD ->
            "Be strict (HARD level). A large bed only needs to be made on at least half of it (for example the side the person sleeps on); the other half may have books, clothes or other items, or be left unmade. The blanket, chadar or duvet may be pulled up over the bed or neatly folded/laid on top of it, and one or two pillows in the frame are fine. PASS only if at least half of the bed is neatly made: the blanket, chadar or duvet on that half is pulled up smoothly or folded/laid neatly on top, with one or two pillows arranged; the sheet is not exposed on that half.\n" +
                "FAIL if neither half of the bed is properly made, the blanket is wrinkled, bunched up or pushed aside on the whole bed, the mattress or sheets are exposed on both halves, or no bed is clearly visible."
    }
    return "You are checking a wake-up mission from one photo taken on a phone. Mission: the person has made their bed.\n$criteria\n$PROMPT_FORMAT"
}

private fun brush1Prompt(difficulty: Difficulty): String {
    val criteria = when (difficulty) {
        Difficulty.EASY ->
            "Be lenient (EASY level). PASS if a person is visible and a toothbrush is in their mouth or held near their mouth. The photo may be a little blurry or dark. Toothpaste foam is not required."
        Difficulty.MEDIUM ->
            "PASS only if a person is visible with a toothbrush in their mouth or held at their mouth, clearly brushing. Toothpaste foam is not required."
        Difficulty.HARD ->
            "Be strict (HARD level). PASS only if the person's face is clearly visible and a toothbrush is clearly in their mouth. Toothpaste foam is not required."
    }
    return "You are checking a wake-up mission from one photo taken on a phone. Mission: the person is brushing their teeth right now. This is photo 1 of 2, taken at the start of a 1.5-minute brush.\n$criteria\n" +
        "FAIL if no person is visible, no toothbrush is visible, the toothbrush is not in or near the mouth, or the photo is too dark or blurry to tell.\n$PROMPT_FORMAT"
}

private fun brush2Prompt(difficulty: Difficulty): String {
    val criteria = when (difficulty) {
        Difficulty.EASY ->
            "Be lenient (EASY level). PASS if a person is visible with a toothbrush in their mouth or held near their mouth, still brushing or finishing up. Toothpaste foam is not required."
        Difficulty.MEDIUM ->
            "PASS only if a person is visible still brushing or finishing up: a toothbrush is in their mouth or in their hand held near their mouth. Toothpaste foam is not required."
        Difficulty.HARD ->
            "Be strict (HARD level). PASS only if the person's face is clearly visible and a toothbrush is in their mouth or held right at the mouth. Toothpaste foam is not required."
    }
    return "You are checking a wake-up mission from one photo taken on a phone. Mission: the person has just finished brushing their teeth for 1.5 minutes. This is photo 2 of 2.\n$criteria\n" +
        "FAIL if no person is visible, no toothbrush is visible, the toothbrush is not in or near the mouth, or the photo is too dark or blurry to tell.\n$PROMPT_FORMAT"
}

// ---- mission definitions -----------------------------------------------------------------------------------------

private enum class Stage { CAPTURE, CHECKING, TIMER, FAILED, DONE }

private data class AiStep(
    @StringRes val promptTitle: Int,
    @StringRes val promptBody: Int,
    @StringRes val checkingText: Int,
    @StringRes val failTitle: Int,
    @StringRes val retakeLabel: Int,
    val verifyPrompt: String,
    /** Countdown started after this step passes (brush teeth); null = go straight to the next step / done. */
    val timerMs: Long? = null,
    /** Brush teeth is shot in the bathroom mirror / at the face, so it uses the front camera; the bed uses the back. */
    val frontCamera: Boolean = false,
)

private fun bedSteps(difficulty: Difficulty) = listOf(
    AiStep(
        promptTitle = R.string.mission_ai_bed_prompt,
        promptBody = R.string.mission_ai_bed_hint,
        checkingText = R.string.mission_ai_checking,
        failTitle = R.string.mission_ai_bed_fail_title,
        retakeLabel = R.string.mission_ai_retake,
        verifyPrompt = bedPrompt(difficulty),
    ),
)

private fun brushSteps(difficulty: Difficulty) = listOf(
    AiStep(
        promptTitle = R.string.mission_ai_brush_step1_prompt,
        promptBody = R.string.mission_ai_brush_step1_hint,
        checkingText = R.string.mission_ai_checking_photo1,
        failTitle = R.string.mission_ai_brush_step1_fail_title,
        retakeLabel = R.string.mission_ai_retake_photo1,
        verifyPrompt = brush1Prompt(difficulty),
        timerMs = BRUSH_TIMER_MS,
        frontCamera = true,
    ),
    AiStep(
        promptTitle = R.string.mission_ai_brush_step2_prompt,
        promptBody = R.string.mission_ai_brush_step2_hint,
        checkingText = R.string.mission_ai_checking_photo2,
        failTitle = R.string.mission_ai_brush_step2_fail_title,
        retakeLabel = R.string.mission_ai_retake_photo2,
        verifyPrompt = brush2Prompt(difficulty),
        frontCamera = true,
    ),
)

/** Bed made: one photo, AI checks the bed is made (prompt follows the mission's difficulty). */
@Composable
internal fun AiBedMission(config: MissionConfig, onInteraction: () -> Unit, onComplete: () -> Unit) {
    val steps = remember(config.difficulty) { bedSteps(config.difficulty) }
    AiPhotoMission(steps, onInteraction, onComplete)
}

/** Brush teeth: front-camera photo 1 -> AI check -> 1.5-minute timer -> front-camera photo 2 -> AI check. */
@Composable
internal fun AiBrushMission(config: MissionConfig, onInteraction: () -> Unit, onComplete: () -> Unit) {
    val steps = remember(config.difficulty) { brushSteps(config.difficulty) }
    AiPhotoMission(steps, onInteraction, onComplete)
}

/**
 * Shared flow for the AI photo missions. Nothing passes without a positive verdict from the configured endpoint: a
 * failed request or an unreadable reply shows the error with Retry / Retake. Frames are never stored; only the one
 * captured photo is kept (in memory, as base64) while it is checked and shown back to the user.
 */
@Composable
private fun AiPhotoMission(steps: List<AiStep>, onInteraction: () -> Unit, onComplete: () -> Unit) {
    val context = LocalContext.current
    val failNoReason = stringResource(R.string.mission_ai_fail_no_reason)
    val networkErrorText = stringResource(R.string.mission_ai_network_error)
    val haptics = LocalWakeHaptics.current
    val scope = rememberCoroutineScope()
    val latestOnInteraction by rememberUpdatedState(onInteraction)
    val latestOnComplete by rememberUpdatedState(onComplete)
    val settingsRepo = remember(context) { aiSettings(context) }
    var settings by remember { mutableStateOf<AppSettings?>(null) }

    LaunchedEffect(Unit) {
        try {
            settingsRepo.settings.collect { settings = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Settings could not be observed: fall back to "not set up" instead of waiting forever.
            if (settings == null) settings = AppSettings()
        }
    }

    var step by rememberSaveable { mutableIntStateOf(0) }
    var stage by rememberSaveable { mutableStateOf(Stage.CAPTURE) }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var networkError by rememberSaveable { mutableStateOf(false) }
    var timerStartElapsed by rememberSaveable { mutableLongStateOf(0L) }
    var remainingMs by remember { mutableLongStateOf(0L) }
    var torchOn by rememberSaveable { mutableStateOf(false) }
    var torchAvailable by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }
    var cameraProblem by remember { mutableStateOf<FallbackReason?>(null) }
    val captureRequested = remember { AtomicBoolean(false) }
    val lastInteractionNs = remember { AtomicLong(0L) }

    // Mission progress is reported at most once a second (the ring controller also throttles it).
    fun interact() {
        val now = SystemClock.elapsedRealtimeNanos()
        if (now - lastInteractionNs.get() >= 1_000_000_000L) {
            lastInteractionNs.set(now)
            scope.launch { latestOnInteraction() }
        }
    }

    val activeStep = steps.getOrNull(step) ?: steps.last()
    // Ready = endpoint and model are set (the key may be empty for local servers). Keyed in the effect below so a
    // check that was waiting for the settings to load starts as soon as they arrive.
    val aiConfig = settings?.takeIf { it.aiBaseUrl.isNotBlank() && it.aiModel.isNotBlank() }

    LaunchedEffect(stage, step, aiConfig != null) {
        when (stage) {
            Stage.CHECKING -> {
                val cfg = aiConfig ?: return@LaunchedEffect
                val image = photo
                if (image == null) {
                    stage = Stage.CAPTURE
                    return@LaunchedEffect
                }
                val result = AiVisionClient.verify(cfg.aiBaseUrl, cfg.aiApiKey, cfg.aiModel, activeStep.verifyPrompt, image)
                result.onSuccess { verdict ->
                    if (verdict.pass) {
                        haptics.confirm()
                        error = null
                        networkError = false
                        val timer = activeStep.timerMs
                        if (timer != null) {
                            timerStartElapsed = SystemClock.elapsedRealtime()
                            remainingMs = timer
                            stage = Stage.TIMER
                        } else if (step + 1 < steps.size) {
                            step += 1
                            photo = null
                            stage = Stage.CAPTURE
                        } else {
                            stage = Stage.DONE
                        }
                        interact()
                    } else {
                        haptics.reject()
                        networkError = false
                        error = verdict.reason.ifBlank { failNoReason }
                        stage = Stage.FAILED
                    }
                }.onFailure { e ->
                    haptics.reject()
                    networkError = true
                    error = e.message?.takeIf { it.isNotBlank() } ?: networkErrorText
                    stage = Stage.FAILED
                }
            }

            Stage.TIMER -> {
                val total = activeStep.timerMs ?: BRUSH_TIMER_MS
                val now = SystemClock.elapsedRealtime()
                // elapsedRealtime resets on reboot: a saved start in the future means "start now".
                if (timerStartElapsed <= 0L || timerStartElapsed > now) timerStartElapsed = now
                val deadline = timerStartElapsed + total
                while (true) {
                    val remaining = (deadline - SystemClock.elapsedRealtime()).coerceIn(0L, total)
                    remainingMs = remaining
                    if (remaining <= 0L) break
                    delay(minOf(250L, remaining))
                }
                haptics.confirm()
                error = null
                if (step + 1 < steps.size) {
                    step += 1
                    photo = null
                    stage = Stage.CAPTURE
                } else {
                    stage = Stage.DONE
                }
                interact()
            }

            Stage.DONE -> {
                delay(800)
                latestOnComplete()
            }

            else -> Unit
        }
    }

    MissionScaffold(scrollable = false, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val cfg = settings
        if (cfg == null) {
            BusyView(stringResource(R.string.mission_ai_loading), Modifier.weight(1f))
            return@MissionScaffold
        }
        if (cfg.aiBaseUrl.isBlank() || cfg.aiModel.isBlank()) {
            ReportFallback(FallbackReason.NOT_SET_UP)
            MissionNotice(
                icon = Icons.Filled.Settings,
                title = stringResource(R.string.mission_ai_not_setup_title),
                body = stringResource(R.string.mission_ai_not_setup_body),
                modifier = Modifier.weight(1f),
                scrollable = true,
            ) {
                MissionButton(
                    stringResource(R.string.mission_ai_check_again),
                    {
                        scope.launch { runCatching { settingsRepo.current() }.getOrNull()?.let { settings = it } }
                        interact()
                    },
                    Modifier.fillMaxWidth(),
                    kind = MissionButtonKind.Tonal,
                )
            }
            return@MissionScaffold
        }

        when (stage) {
            Stage.CAPTURE -> {
                MissionPrompt(stringResource(activeStep.promptTitle), body = stringResource(activeStep.promptBody))
                PermissionGate(
                    permission = Manifest.permission.CAMERA,
                    icon = Icons.Filled.PhotoCamera,
                    title = stringResource(R.string.mission_camera_permission_title),
                    rationale = stringResource(R.string.mission_ai_camera_rationale),
                    modifier = Modifier.weight(1f),
                ) {
                    if (cameraFailed) {
                        ReportFallback(cameraProblem ?: FallbackReason.CAMERA_FAILED)
                        MissionNotice(
                            Icons.Filled.NoPhotography, stringResource(R.string.mission_camera_failed_title), stringResource(R.string.mission_camera_failed_body),
                            Modifier.weight(1f), scrollable = true,
                        )
                    } else {
                        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(Color.Black)) {
                                CameraAnalysisView(
                                    modifier = Modifier.fillMaxSize(),
                                    analysisSize = Size(960, 720),
                                    torchOn = torchOn,
                                    preferFront = activeStep.frontCamera,
                                    onTorchAvailable = { torchAvailable = it },
                                    onUnavailable = { cameraFailed = true },
                                    onDark = { cameraProblem = FallbackReason.CAMERA_DARK; cameraFailed = true },
                                ) { image ->
                                    if (!captureRequested.compareAndSet(true, false)) return@CameraAnalysisView
                                    // Runs on the camera's analysis thread while the frame is still open: encode it now.
                                    val encoded = runCatching { image.toJpegBase64() }.getOrNull()
                                    if (encoded != null) {
                                        scope.launch {
                                            photo = encoded
                                            error = null
                                            networkError = false
                                            stage = Stage.CHECKING
                                            interact()
                                        }
                                    }
                                }
                                if (torchAvailable) {
                                    IconButton(onClick = { torchOn = !torchOn }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(TouchTarget)) {
                                        Icon(
                                            if (torchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                                            contentDescription = stringResource(if (torchOn) R.string.mission_torch_off else R.string.mission_torch_on),
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }
                            MissionButton(
                                stringResource(R.string.mission_ai_capture),
                                {
                                    captureRequested.set(true)
                                    interact()
                                },
                                Modifier.fillMaxWidth(),
                                icon = Icons.Filled.PhotoCamera,
                            )
                        }
                    }
                }
            }

            Stage.CHECKING -> {
                MissionPrompt(stringResource(activeStep.checkingText))
                PhotoPreview(photo, Modifier.weight(1f).fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text(
                        stringResource(R.string.mission_ai_checking_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Stage.TIMER -> {
                val totalMs = activeStep.timerMs ?: BRUSH_TIMER_MS
                val remaining = if (remainingMs in 1..totalMs) remainingMs else (timerStartElapsed + totalMs - SystemClock.elapsedRealtime()).coerceIn(0L, totalMs)
                MissionPrompt(stringResource(R.string.mission_ai_brush_timer_title), body = stringResource(R.string.mission_ai_brush_timer_body))
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        mmss(remaining),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(24.dp))
                    WavyLinearProgress(progress = 1f - remaining.toFloat() / totalMs, modifier = Modifier.fillMaxWidth().height(20.dp))
                }
            }

            Stage.FAILED -> {
                MissionPrompt(stringResource(activeStep.failTitle))
                PhotoPreview(photo, Modifier.weight(1f).fillMaxWidth())
                Text(
                    error ?: stringResource(R.string.mission_ai_fail_no_reason),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (networkError) {
                    MissionButton(
                        stringResource(R.string.mission_ai_retry),
                        {
                            error = null
                            networkError = false
                            stage = Stage.CHECKING
                            interact()
                        },
                        Modifier.fillMaxWidth(),
                    )
                }
                MissionButton(
                    stringResource(activeStep.retakeLabel),
                    {
                        photo = null
                        error = null
                        networkError = false
                        stage = Stage.CAPTURE
                        interact()
                    },
                    Modifier.fillMaxWidth(),
                    kind = if (networkError) MissionButtonKind.Tonal else MissionButtonKind.Filled,
                    icon = Icons.Filled.PhotoCamera,
                )
            }

            Stage.DONE -> {
                MissionPrompt(stringResource(R.string.mission_ai_pass_title), body = stringResource(R.string.mission_ai_pass_body))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    PulsingBadge(Icons.Filled.CheckCircle, size = 96.dp)
                }
            }
        }
    }
}

@Composable
private fun BusyView(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PhotoPreview(photo: String?, modifier: Modifier = Modifier) {
    val bitmap = remember(photo) { decodePhoto(photo) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = stringResource(R.string.mission_ai_photo_description),
            contentScale = ContentScale.Fit,
            modifier = modifier.clip(MaterialTheme.shapes.extraLarge),
        )
    } else {
        Spacer(modifier)
    }
}

private fun decodePhoto(encoded: String?): ImageBitmap? {
    if (encoded.isNullOrBlank()) return null
    return runCatching {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

/** The current camera frame as a base64 JPEG (upright, longest side at most [MAX_PHOTO_SIDE]). Must run inside onFrame. */
private fun ImageProxy.toJpegBase64(): String? {
    val (uprightW, uprightH) = FrameSampling.uprightSize(this)
    if (uprightW <= 0 || uprightH <= 0) return null
    val scale = minOf(1f, MAX_PHOTO_SIDE.toFloat() / maxOf(uprightW, uprightH))
    val width = (uprightW * scale).roundToInt().coerceAtLeast(16)
    val height = (uprightH * scale).roundToInt().coerceAtLeast(16)
    val rgb = FrameSampling.rgb(this, width, height)
    val bitmap = Bitmap.createBitmap(rgb.pixels, rgb.width, rgb.height, Bitmap.Config.ARGB_8888)
    try {
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return null
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } finally {
        bitmap.recycle()
    }
}

/** "m:ss" for the brush countdown. */
internal fun mmss(remainingMs: Long): String {
    val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L)
    return "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"
}
