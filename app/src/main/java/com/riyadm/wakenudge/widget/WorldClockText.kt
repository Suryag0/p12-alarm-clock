package com.riyadm.wakenudge.widget

import android.content.Context
import com.riyadm.wakenudge.R
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** The words under a world clock: "5 h ahead", "Same time", or "Tomorrow, +5 h" when the date differs too. */
internal class WorldClockText(private val context: Context, private val locale: Locale = Locale.getDefault()) {

    fun note(face: WorldClockFace): String {
        val minutes = face.offsetMinutes
        val length = length(abs(minutes))
        val day = when (face.dayShift) {
            0 -> return when {
                minutes == 0 -> context.getString(R.string.clock_same_time)
                minutes > 0 -> context.getString(R.string.widget_world_ahead, length)
                else -> context.getString(R.string.widget_world_behind, length)
            }
            1 -> context.getString(R.string.widget_day_tomorrow)
            -1 -> context.getString(R.string.day_yesterday)
            else -> face.farDay?.getDisplayName(TextStyle.FULL, locale).orEmpty()
        }
        return context.getString(if (minutes > 0) R.string.widget_world_day_ahead else R.string.widget_world_day_behind, day, length)
    }

    private fun length(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            m == 0 -> context.getString(R.string.widget_world_hours, h)
            h == 0 -> context.getString(R.string.widget_world_minutes, m)
            else -> context.getString(R.string.widget_world_hours_minutes, h, m)
        }
    }
}
