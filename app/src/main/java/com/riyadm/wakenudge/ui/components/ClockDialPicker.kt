package com.riyadm.wakenudge.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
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
import com.riyadm.wakenudge.ui.theme.ClockType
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
 * On a 12-hour clock the hour/minute chips and dial share the left side and a vertical [AmPmWheel] sits to
 * their right, level with the dial; on a 24-hour clock there is no AM/PM wheel and the dial is centred.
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
    diameter: Dp = 212.dp,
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

    // Labels, knob and hand scale down with the dial so the smaller face stays readable and uncluttered.
    val dialScale = diameter.value / 268f
    val labelStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = (15f * dialScale).coerceAtLeast(10f).sp,
        lineHeight = (18f * dialScale).coerceAtLeast(12f).sp,
    )
    val handStroke = (2.dp * dialScale).coerceAtLeast(1.25.dp)

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = hand == DialHand.HOUR,
                        onClick = { hand = DialHand.HOUR },
                        enabled = enabled,
                        label = { Text(stringResource(R.string.picker_hour), style = MaterialTheme.typography.labelMedium) },
                    )
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        selected = hand == DialHand.MINUTE,
                        onClick = { hand = DialHand.MINUTE },
                        enabled = enabled,
                        label = { Text(stringResource(R.string.picker_minute), style = MaterialTheme.typography.labelMedium) },
                    )
                }
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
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
                    val selectedHand = hand
                    Canvas(Modifier.matchParentSize()) {
                        val radius = size.minDimension / 2f
                        val centre = Offset(size.width / 2f, size.height / 2f)
                        val knobRadius = radius * 0.112f
                        drawCircle(color = face, radius = radius, center = centre)

                        val hourOn = selectedHand == DialHand.HOUR
                        val handAngle = if (hourOn) DialMath.hourAngle(hour, is24) else DialMath.minuteAngle(minute)
                        val rad = Math.toRadians(handAngle.toDouble())
                        val handEnd = Offset(centre.x + (sin(rad) * radius * 0.74f).toFloat(), centre.y - (cos(rad) * radius * 0.74f).toFloat())
                        drawLine(color = primary, start = centre, end = handEnd, strokeWidth = handStroke.toPx(), cap = StrokeCap.Round)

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
                            drawDialNumber(measurer, labelStyle, label, angle, radius * 0.82f, centre, selected, primary, primaryContainer, onPrimary, onPrimaryContainer, surface, knobRadius)
                        }
                        if (hourOn && is24) {
                            for (i in 12 until 24) {
                                val angle = i * 15f
                                val label = "%02d".format(i)
                                val selected = i == hour % 24
                                drawDialNumber(measurer, labelStyle, label, angle, radius * 0.56f, centre, selected, primary, primaryContainer, onPrimary, onPrimaryContainer, surface, knobRadius)
                            }
                        }
                    }
                }
            }
            if (!is24) {
                Spacer(Modifier.width(4.dp))
                AmPmWheel(
                    hour = hour,
                    minute = minute,
                    onChange = onChange,
                    enabled = enabled,
                )
            }
        }
    }
}

/**
 * Compact vertical AM/PM wheel shown beside the dial on a 12-hour clock (same wheel look as the scroll
 * picker's AM/PM wheel). Drag up/down or tap the upper/lower half to switch; the hour moves by 12 and the
 * minute is kept. [hour] is a 24-hour value. Read-only when [enabled] is false.
 */
@Composable
fun AmPmWheel(
    hour: Int,
    minute: Int,
    onChange: (hour: Int, minute: Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    width: Dp = 76.dp,
    itemHeight: Dp = 72.dp,
) {
    val haptics = LocalWakeHaptics.current
    val locale = currentLocale()
    // The locale's own markers, as on the alarm cards ("AM"/"PM", "vorm."/"nachm.", ...).
    val amPm = remember(locale) {
        listOf(LocalTime.of(9, 0), LocalTime.of(21, 0)).map { TimeText.parts(it, is24 = false, locale).second }
    }
    val selected = if (hour >= 12) 1 else 0
    val description = stringResource(R.string.picker_am_pm)
    val increaseLabel = stringResource(R.string.cd_increase, description)
    val decreaseLabel = stringResource(R.string.cd_decrease, description)
    val stateText = amPm.getOrElse(selected) { if (selected == 1) "PM" else "AM" }
    val hourNow by rememberUpdatedState(hour)
    val minuteNow by rememberUpdatedState(minute)
    val selectedNow by rememberUpdatedState(selected)
    val enabledNow by rememberUpdatedState(enabled)
    val changeNow by rememberUpdatedState(onChange)

    fun pick(index: Int) {
        if (!enabledNow || index == selectedNow) return
        haptics.tick()
        // DialMath keeps the 12-hour position and only moves it into the AM (0) or PM (12) half.
        changeNow(DialMath.apply12HourDial(if (index == 1) 12 else 0, hourNow % 12), minuteNow)
    }

    val style = ClockType.WheelItem.copy(fontSize = 32.sp, lineHeight = 38.sp)
    Box(
        modifier = modifier
            .width(width)
            .height(itemHeight * 3)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                stateDescription = stateText
                if (enabled) {
                    onClick {
                        pick(1 - selectedNow)
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(increaseLabel) { pick(1); true },
                        CustomAccessibilityAction(decreaseLabel) { pick(0); true },
                    )
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!enabledNow) return@awaitEachGesture
                    val step = itemHeight.toPx()
                    val start = selectedNow
                    fun targetFor(dy: Float): Int = when {
                        dy <= -step / 2f -> 1 // dragging up rolls PM into the centre
                        dy >= step / 2f -> 0 // dragging down rolls AM into the centre
                        else -> start
                    }
                    var dragged = false
                    drag(down.id) { change ->
                        dragged = true
                        pick(targetFor(change.position.y - down.position.y))
                        change.consume()
                    }
                    if (!dragged) {
                        // A tap: upper half picks AM, lower half picks PM.
                        pick(if (down.position.y < size.height / 2f) 0 else 1)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val other = 1 - selected
        val otherLabel = amPm.getOrElse(other) { if (other == 1) "PM" else "AM" }
        Text(
            text = stateText,
            style = style,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Text(
            text = otherLabel,
            style = style,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
            maxLines = 1,
            modifier = Modifier
                .clearAndSetSemantics {}
                .graphicsLayer {
                    translationY = if (other > selected) itemHeight.toPx() else -itemHeight.toPx()
                    scaleX = 0.74f
                    scaleY = 0.74f
                },
        )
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
    knobRadius: Float,
) {
    val a = Math.toRadians(angleDeg.toDouble())
    val pos = Offset(centre.x + (sin(a) * radius).toFloat(), centre.y - (cos(a) * radius).toFloat())
    if (selected) drawCircle(color = container, radius = knobRadius, center = pos)
    val layout = measurer.measure(label, style = style, constraints = Constraints())
    drawText(
        textLayoutResult = layout,
        color = if (selected) onContainer else normal,
        topLeft = Offset(pos.x - layout.size.width / 2f, pos.y - layout.size.height / 2f),
    )
}
