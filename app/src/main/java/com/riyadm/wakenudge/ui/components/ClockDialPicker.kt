package com.riyadm.wakenudge.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import com.riyadm.wakenudge.ui.util.currentLocale
import java.time.LocalTime
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** What the dial's hand is currently selecting: the hour or the minutes. */
enum class DialHand { HOUR, MINUTE }

/**
 * Round clock-face time picker: drag a hand to the hour, then to the minute (or tap the HOUR / MINUTE chips).
 * Angles come from [DialMath], so a 12-hour dial keeps the AM/PM half of [hour] and a 24-hour dial
 * ([is24]) goes all the way round: 0 = 12 at night, 12 = noon, 23 = 11 at night.
 *
 * [onChange] always reports a 24-hour hour and a minute. Read-only when [enabled] is false.
 */
@Composable
fun ClockDialPicker(
    hour: Int,
    minute: Int,
    is24: Boolean,
    onChange: (hour: Int, minute: Int) -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 268.dp,
    enabled: Boolean = true,
) {
    val haptics = LocalWakeHaptics.current
    val dialDescription = stringResource(R.string.dial_description)
    val hourUp = stringResource(R.string.dial_hour_up)
    val hourDown = stringResource(R.string.dial_hour_down)
    val minuteUp = stringResource(R.string.dial_minute_up)
    val minuteDown = stringResource(R.string.dial_minute_down)
    val locale = currentLocale()
    val stateText = TimeText.format(hour, minute, is24, locale)
    val hourNow by rememberUpdatedState(hour)
    val minuteNow by rememberUpdatedState(minute)
    val is24Now by rememberUpdatedState(is24)
    val enabledNow by rememberUpdatedState(enabled)
    val changeNow by rememberUpdatedState(onChange)
    var hand by remember { mutableStateOf(DialHand.HOUR) }
    val handNow by rememberUpdatedState(hand)

    fun pickHour(angle: Float) {
        val h = if (is24Now) DialMath.hour24FromAngle(angle) else DialMath.apply12HourDial(hourNow, DialMath.hour12FromAngle(angle))
        if (h != hourNow) {
            haptics.tick()
            changeNow(h, minuteNow)
        }
    }

    fun pickMinute(angle: Float) {
        val m = DialMath.minuteFromAngle(angle)
        if (m != minuteNow) {
            haptics.tick()
            changeNow(hourNow, m)
        }
    }

    fun pickAt(angle: Float) {
        if (!enabledNow) return
        if (handNow == DialHand.HOUR) pickHour(angle) else pickMinute(angle)
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = hand == DialHand.HOUR,
                onClick = { hand = DialHand.HOUR },
                enabled = enabled,
                label = { Text(stringResource(R.string.picker_hour)) },
            )
            Box(Modifier.width(8.dp))
            FilterChip(
                selected = hand == DialHand.MINUTE,
                onClick = { hand = DialHand.MINUTE },
                enabled = enabled,
                label = { Text(stringResource(R.string.picker_minute)) },
            )
        }
        if (!is24) {
            // 12-hour dial only shows 1-12 on the face, so AM/PM must be chosen explicitly.
            val locale = currentLocale()
            val amPm = remember(locale) {
                listOf(LocalTime.of(9, 0), LocalTime.of(21, 0)).map { TimeText.parts(it, is24 = false, locale).second }
            }
            val pm = hour >= 12
            Row(modifier = Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = !pm,
                    onClick = { if (enabled) onChange(hour % 12, minute) },
                    enabled = enabled,
                    label = { Text(amPm.getOrElse(0) { "AM" }) },
                )
                Box(Modifier.width(8.dp))
                FilterChip(
                    selected = pm,
                    onClick = { if (enabled) onChange((hour % 12) + 12, minute) },
                    enabled = enabled,
                    label = { Text(amPm.getOrElse(1) { "PM" }) },
                )
            }
        }
        Box(
            Modifier
                .padding(top = 8.dp)
                .size(diameter)
                .semantics {
                    contentDescription = dialDescription
                    stateDescription = stateText
                    if (enabled) {
                        customActions = listOf(
                            CustomAccessibilityAction(hourUp) { changeNow((hour + 1) % 24, minute); true },
                            CustomAccessibilityAction(hourDown) { changeNow((hour + 23) % 24, minute); true },
                            CustomAccessibilityAction(minuteUp) { changeNow(hour, (minute + 1) % 60); true },
                            CustomAccessibilityAction(minuteDown) { changeNow(hour, (minute + 59) % 60); true },
                        )
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!enabledNow) return@awaitEachGesture
                        val centre = Offset(size.width / 2f, size.height / 2f)
                        val reach = size.width.coerceAtMost(size.height) / 2f + 12.dp.toPx()
                        fun angleOf(pos: Offset): Float {
                            val d = pos - centre
                            return DialMath.angleClockwise(d.x, d.y)
                        }
                        fun inside(pos: Offset): Boolean = hypot(pos.x - centre.x, pos.y - centre.y) <= reach

                        var started = false
                        if (inside(down.position)) {
                            started = true
                            pickAt(angleOf(down.position))
                            down.consume()
                        }
                        drag(down.id) { change ->
                            if (!started && inside(change.position)) started = true
                            if (started) {
                                pickAt(angleOf(change.position))
                                change.consume()
                            }
                        }
                        if (started) {
                            // A completed minute gesture finishes the time: the hour comes first next time.
                            hand = if (handNow == DialHand.MINUTE) DialHand.HOUR else DialHand.MINUTE
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val measurer = rememberTextMeasurer()
            val face = MaterialTheme.colorScheme.surfaceContainerHighest
            val surface = MaterialTheme.colorScheme.onSurface
            val primary = MaterialTheme.colorScheme.primary
            val onPrimary = MaterialTheme.colorScheme.onPrimary
            val primaryContainer = MaterialTheme.colorScheme.primaryContainer
            val onPrimaryContainer = MaterialTheme.colorScheme.onPrimaryContainer
            val textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp)
            val selectedHand = hand
            Canvas(Modifier.matchParentSize()) {
                val radius = size.minDimension / 2f
                val centre = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = face, radius = radius, center = centre)

                val hourOn = selectedHand == DialHand.HOUR
                val handAngle = if (hourOn) DialMath.hourAngle(hour, is24) else DialMath.minuteAngle(minute)
                val rad = Math.toRadians(handAngle.toDouble())
                val handEnd = Offset(centre.x + (sin(rad) * radius * 0.74f).toFloat(), centre.y - (cos(rad) * radius * 0.74f).toFloat())
                drawLine(color = primary, start = centre, end = handEnd, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)

                // 12-hour dial: outer ring 1..12 (0 shown as "12"). 24-hour dial: outer ring 00..11 and
                // inner ring 12..23. Minutes: outer ring 00..55, five minutes per step.
                for (i in 0 until 12) {
                    val angle = i * 30f
                    val label: String
                    val selected: Boolean
                    if (hourOn && is24) {
                        label = "%02d".format(i)
                        selected = i == hour % 24
                    } else if (hourOn) {
                        label = if (i == 0) "12" else "$i"
                        selected = i == hour % 12
                    } else {
                        label = "%02d".format(i * 5)
                        selected = i * 5 == minute
                    }
                    drawDialNumber(measurer, textStyle, label, angle, radius * 0.82f, centre, selected, primary, primaryContainer, onPrimary, onPrimaryContainer, surface)
                }
                if (hourOn && is24) {
                    for (i in 12 until 24) {
                        val angle = i * 15f
                        val label = "%02d".format(i)
                        val selected = i == hour % 24
                        drawDialNumber(measurer, textStyle, label, angle, radius * 0.56f, centre, selected, primary, primaryContainer, onPrimary, onPrimaryContainer, surface)
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDialNumber(
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: androidx.compose.ui.text.TextStyle,
    label: String,
    angleDeg: Float,
    radius: Float,
    centre: Offset,
    selected: Boolean,
    primary: Color,
    container: Color,
    onPrimary: Color,
    onContainer: Color,
    normal: Color,
) {
    val a = Math.toRadians(angleDeg.toDouble())
    val pos = Offset(centre.x + (sin(a) * radius).toFloat(), centre.y - (cos(a) * radius).toFloat())
    if (selected) drawCircle(color = container, radius = 15.dp.toPx(), center = pos)
    val layout = measurer.measure(label, style = style, constraints = Constraints())
    drawText(
        textLayoutResult = layout,
        color = if (selected) onContainer else normal,
        topLeft = Offset(pos.x - layout.size.width / 2f, pos.y - layout.size.height / 2f),
    )
}
