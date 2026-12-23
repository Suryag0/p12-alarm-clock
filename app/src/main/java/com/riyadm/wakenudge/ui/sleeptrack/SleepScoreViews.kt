package com.riyadm.wakenudge.ui.sleeptrack

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.sleep.SleepScore

fun bandLabel(band: SleepScore.Band): Int = when (band) {
    SleepScore.Band.GREAT -> R.string.sleepscore_great
    SleepScore.Band.GOOD -> R.string.sleepscore_good
    SleepScore.Band.FAIR -> R.string.sleepscore_fair
    SleepScore.Band.POOR -> R.string.sleepscore_poor
}

fun partLabel(part: SleepScore.Part): Int = when (part) {
    SleepScore.Part.ASLEEP -> R.string.sleepscore_part_asleep
    SleepScore.Part.LATENCY -> R.string.sleepscore_part_latency
    SleepScore.Part.AWAKE -> R.string.sleepscore_part_awake
    SleepScore.Part.EFFICIENCY -> R.string.sleepscore_part_efficiency
}

@Composable
private fun bandColor(band: SleepScore.Band): Color = when (band) {
    SleepScore.Band.GREAT, SleepScore.Band.GOOD -> MaterialTheme.colorScheme.primary
    SleepScore.Band.FAIR -> MaterialTheme.colorScheme.tertiary
    SleepScore.Band.POOR -> MaterialTheme.colorScheme.error
}

/**
 * The score as an open ring, filled as far as the score goes, with the number in the middle. [score] null draws an empty
 * ring with a dash. TalkBack reads it as one sentence.
 */
@Composable
fun SleepScoreGauge(score: Int?, caption: String, modifier: Modifier = Modifier) {
    val band = score?.let { SleepScore.bandOf(it) }
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val fill = band?.let { bandColor(it) } ?: track
    val spoken = if (score == null || band == null) stringResource(R.string.sleepscore_spoken_none)
    else stringResource(R.string.sleepscore_spoken, score, stringResource(bandLabel(band)))
    Box(
        modifier.widthIn(max = 240.dp).fillMaxWidth().aspectRatio(1.15f).clearAndSetSemantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val stroke = size.minDimension * 0.075f
            val diameter = minOf(size.width, size.height * 1.15f) - stroke
            val topLeft = androidx.compose.ui.geometry.Offset((size.width - diameter) / 2f, stroke / 2f)
            val arc = androidx.compose.ui.geometry.Size(diameter, diameter)
            // An open ring from lower left round to lower right: 270 degrees, the gap at the bottom.
            drawArc(track, startAngle = 135f, sweepAngle = 270f, useCenter = false, topLeft = topLeft, size = arc, style = Stroke(stroke, cap = StrokeCap.Round))
            if (score != null && score > 0) {
                drawArc(fill, startAngle = 135f, sweepAngle = 270f * score / SleepScore.MAX, useCenter = false, topLeft = topLeft, size = arc, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        // The text has to fit inside the ring, so it grows with the font size only up to 1.3 times. TalkBack reads the
        // whole gauge as one sentence, and the same numbers are written out in full beside it.
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.3f))) {
        Column(Modifier.fillMaxWidth(0.62f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(caption, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1)
            Text(score?.toString() ?: "–", style = MaterialTheme.typography.displayMedium, textAlign = TextAlign.Center)
            Text(
                band?.let { stringResource(bandLabel(it)) } ?: stringResource(R.string.sleepscore_out_of),
                style = MaterialTheme.typography.titleSmall,
                color = band?.let { bandColor(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
        }
    }
}

/** Each part of the score with its points, as a bar, and how the points are given. */
@Composable
fun SleepScoreBreakdown(score: SleepScore.Score, modifier: Modifier = Modifier, otherApp: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SleepScore.Part.entries.forEach { part ->
            val name = stringResource(partLabel(part))
            val points = score.parts[part]
            if (points == null) {
                // Left out of the score, so no empty bar that would read as "0 points".
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(name, style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.sleephealth_not_recorded), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@forEach
            }
            val spoken = stringResource(R.string.sleepscore_part_spoken, name, points, part.max)
            Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.sleepscore_points, points, part.max), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LinearProgressIndicator(progress = { points.toFloat() / part.max }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
            }
        }
        Text(
            stringResource(if (otherApp) R.string.sleephealth_score_how else R.string.sleepscore_how), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
