package com.riyadm.wakenudge.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import android.text.Spannable
import android.text.SpannableString
import android.text.format.DateFormat
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.domain.model.TimeFormat
import com.riyadm.wakenudge.ui.theme.DarkColors
import com.riyadm.wakenudge.ui.theme.LightColors
import java.util.Locale

/**
 * The time in another city, or in all of the app's cities. Every time and date is a `TextClock` with that city's zone, so
 * the launcher keeps it right without the widget being redrawn. Only "Tomorrow, +5 h" is text of ours, and
 * [SurfaceRollover] has it redrawn when it changes.
 */
class WorldClockWidget : GlanceAppWidget() {

    /** The real size, not a few samples of it: how many clocks fit and how big the digits are depend on it. */
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val source = WorldClockSource(context.surfaceEntry(), setOf(widgetId))
        val initial = source.load()
        provideContent {
            val model by remember { source.updates() }.collectAsState(initial)
            WidgetTheme(model.dynamicColor) { WorldClockBody(model, model.contents.getValue(widgetId)) }
        }
    }
}

class WorldClockWidgetReceiver : SurfaceWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WorldClockWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // A new widget brings new zones, which only the refresher works out and hands to the rollover.
        context.surfaceEntry().refresher().refreshAll()
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        context.surfaceEntry().worldClockChoices().remove(appWidgetIds.toList())
        context.surfaceEntry().refresher().refreshAll()
    }

    override fun onDisabled(context: Context) {
        context.surfaceEntry().worldClockChoices().clear()
        super.onDisabled(context)
    }
}

private const val PADDING_DP = 10f
private const val SIDE_PADDING_DP = 14f

@Composable
private fun WorldClockBody(model: WorldClockModel, content: WorldClockContent) {
    val context = LocalContext.current
    val size = LocalSize.current
    val painter = WorldClockPainter(context, model.timeFormat, model.dynamicColor)

    WidgetSurface(GlanceModifier.clickable(openWorldClockAction(context))) {
        when (content) {
            WorldClockContent.Empty -> Note(context.getString(R.string.widget_world_empty))
            is WorldClockContent.One ->
                if (content.face.clockZone == null) {
                    Note(context.getString(R.string.widget_world_unknown_zone, content.face.label))
                } else {
                    val inner = size.inner()
                    Box(modifier = GlanceModifier.fillMaxSize().padding(horizontal = SIDE_PADDING_DP.dp, vertical = PADDING_DP.dp)) {
                        AndroidRemoteViews(
                            remoteViews = painter.draw(content.face, WorldClockLayout.ofOne(size.width.value, size.height.value), inner),
                            modifier = GlanceModifier.fillMaxSize(),
                        )
                    }
                }
            is WorldClockContent.Many -> ClockList(content.faces, painter)
        }
    }
}

@Composable
private fun ClockList(faces: List<WorldClockFace>, painter: WorldClockPainter) {
    val context = LocalContext.current
    val size = LocalSize.current
    val inner = size.inner()
    val rows = WorldClockLayout.rows(inner.height.value, faces.size, painter.fontScale)
    val moreHeight = if (rows.moreLine > 0) WorldClockLayout.MORE_LINE_DP * painter.fontScale.coerceIn(1f, 2f) else 0f
    val rowSize = DpSize(inner.width, ((inner.height.value - moreHeight) / rows.shown).dp)

    Column(modifier = GlanceModifier.fillMaxSize().padding(horizontal = SIDE_PADDING_DP.dp, vertical = PADDING_DP.dp)) {
        faces.take(rows.shown).forEach { face ->
            AndroidRemoteViews(
                remoteViews = painter.draw(face, WorldClockLayout.ofRow(size.width.value), rowSize),
                modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            )
        }
        if (rows.moreLine > 0) {
            Text(
                text = context.resources.getQuantityString(R.plurals.widget_list_more, rows.moreLine, rows.moreLine),
                modifier = GlanceModifier.fillMaxWidth(),
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun Note(text: String) {
    Box(modifier = GlanceModifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, textAlign = TextAlign.Center),
        )
    }
}

private fun DpSize.inner() = DpSize(
    (width.value - 2 * SIDE_PADDING_DP).coerceAtLeast(1f).dp,
    (height.value - 2 * PADDING_DP).coerceAtLeast(1f).dp,
)

/** Fills the RemoteViews layouts for one city. Public to the module so a device test can inflate what it returns. */
internal class WorldClockPainter(
    private val context: Context,
    timeFormat: TimeFormat,
    private val dynamicColor: Boolean,
    private val locale: Locale = Locale.getDefault(),
) {
    val fontScale: Float = context.resources.configuration.fontScale
    private val is24 = TimeText.is24Hour(context, timeFormat)
    private val formats = WorldClockFormats.of(timeFormat, DateFormat.getBestDateTimePattern(locale, "EEEMMMd"))
    private val words = WorldClockText(context, locale)

    /** [size] is the space the layout gets, padding already taken off. */
    fun draw(face: WorldClockFace, shape: WorldClockLayout.Shape, size: DpSize): RemoteViews = when (shape) {
        WorldClockLayout.Shape.TALL -> tall(face, size.width.value, size.height.value)
        WorldClockLayout.Shape.WIDE -> wide(face, size.width.value, size.height.value)
        WorldClockLayout.Shape.COMPACT -> compact(face, size.width.value, size.height.value)
    }

    private fun tall(face: WorldClockFace, width: Float, height: Float) = views(R.layout.widget_world_clock_tall).apply {
        // The digits size themselves to what the lines leave (autoSizeTextType in the layout), so they fit whatever wraps.
        clock(R.id.widget_world_hours, face, formats.hours12, formats.hours24)
        clock(R.id.widget_world_minutes, face, WorldClockFormats.MINUTES, WorldClockFormats.MINUTES)
        clock(R.id.widget_world_date, face, formats.dateWithMarker12, formats.dateWithMarker24)
        val line = height * 0.11f
        text(R.id.widget_world_date, DATE_LETTERS, 14f, line, width)
        label(R.id.widget_world_city, face.label, 16f, line, width)
        label(R.id.widget_world_note, words.note(face), 13f, line, width)
        accent(R.id.widget_world_hours)
        accent(R.id.widget_world_minutes)
    }

    private fun wide(face: WorldClockFace, width: Float, height: Float) = views(R.layout.widget_world_clock_wide).apply {
        // The two halves of the layout, with the gap between them.
        val half = width / 2 - 4
        val withDate = height >= DATE_FROM_DP
        val share = if (withDate) height / 3 else height / 2
        clock(R.id.widget_world_time, face, withSmallMarker(formats.time12), withSmallMarker(formats.time24))
        setTextViewTextSize(R.id.widget_world_time, TypedValue.COMPLEX_UNIT_SP, WorldClockLayout.timeSp(64f, height, half, is24, fontScale))
        label(R.id.widget_world_city, face.label, if (withDate) 20f else 16f, share, half)
        label(R.id.widget_world_note, words.note(face), if (withDate) 14f else 13f, share * 0.9f, half)
        setViewVisibility(R.id.widget_world_date, if (withDate) View.VISIBLE else View.GONE)
        if (withDate) {
            clock(R.id.widget_world_date, face, formats.date, formats.date)
            text(R.id.widget_world_date, DATE_LETTERS, 14f, share * 0.9f, half)
        }
        accent(R.id.widget_world_time)
    }

    private fun compact(face: WorldClockFace, width: Float, height: Float) = views(R.layout.widget_world_clock_compact).apply {
        clock(R.id.widget_world_time, face, withSmallMarker(formats.time12), withSmallMarker(formats.time24))
        setTextViewTextSize(R.id.widget_world_time, TypedValue.COMPLEX_UNIT_SP, WorldClockLayout.timeSp(48f, height * 0.6f, width, is24, fontScale))
        label(R.id.widget_world_city, context.getString(R.string.widget_world_city_and_note, face.label, words.note(face)), 13f, height * 0.38f, width)
        accent(R.id.widget_world_time)
    }

    private fun views(layout: Int) = RemoteViews(context.packageName, layout)

    private fun RemoteViews.clock(id: Int, face: WorldClockFace, format12: CharSequence, format24: CharSequence) {
        setString(id, "setTimeZone", face.clockZone)
        setCharSequence(id, "setFormat12Hour", format12)
        setCharSequence(id, "setFormat24Hour", format24)
    }

    private fun RemoteViews.label(id: Int, text: String, wanted: Float, maxHeight: Float, width: Float) {
        setTextViewText(id, text)
        text(id, text.length, wanted, maxHeight, width)
    }

    private fun RemoteViews.text(id: Int, length: Int, wanted: Float, maxHeight: Float, width: Float) =
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, WorldClockLayout.textSp(length, wanted, maxHeight, width, fontScale))

    /** The layouts' accent colour is the wallpaper's from Android 12 on; with those colours off in the app it is the brand's. */
    private fun RemoteViews.accent(id: Int) {
        if (!dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorInt(id, "setTextColor", LightColors.primary.toArgb(), DarkColors.primary.toArgb())
        }
    }

    /** AM/PM in small letters behind the digits; the span survives the trip to the launcher and the formatting there. */
    private fun withSmallMarker(pattern: String): CharSequence {
        val at = pattern.indexOf('a')
        if (at < 0) return pattern
        return SpannableString(pattern).apply {
            setSpan(RelativeSizeSpan(WorldClockLayout.MARKER_RATIO), at, at + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private companion object {
        /** "Wed, Sep 23 · PM" */
        const val DATE_LETTERS = 16

        /** From this height a one-line clock has room for the date too. */
        const val DATE_FROM_DP = 90f
    }
}
