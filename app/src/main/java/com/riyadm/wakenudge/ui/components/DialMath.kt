package com.riyadm.wakenudge.ui.components

import kotlin.math.atan2

/**
 * Pure geometry for [ClockDialPicker]: angles are degrees clockwise from 12 o'clock (top = 0, 3 o'clock = 90).
 * Kept free of Compose so it can be unit tested.
 */
internal object DialMath {

    /** Angle of the vector (dx, dy) from the dial centre, clockwise from the top. Always in [0, 360). */
    fun angleClockwise(dx: Float, dy: Float): Float {
        val deg = Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())).toFloat()
        return ((deg % 360f) + 360f) % 360f
    }

    /** 12-hour dial position: 0 means "12" on the dial, 1..11 mean 1..11. */
    fun hour12FromAngle(angleDeg: Float): Int = (((angleDeg / 30f).toDouble().let { Math.round(it) }.toInt() % 12) + 12) % 12

    /** 24-hour dial: 0..23. */
    fun hour24FromAngle(angleDeg: Float): Int = ((Math.round(angleDeg / 15f) % 24) + 24) % 24

    /** Minute 0..59, one-minute steps. */
    fun minuteFromAngle(angleDeg: Float): Int = ((Math.round(angleDeg / 6f) % 60) + 60) % 60

    /** Where a 24-hour value sits on the dial when it is selecting hours. */
    fun hourAngle(hour24: Int, is24: Boolean): Float = if (is24) (hour24 % 24) * 15f else (hour24 % 12) * 30f

    fun minuteAngle(minute: Int): Float = (minute % 60) * 6f

    /**
     * A 12-hour dial picks only 1..12, so the AM/PM half of [currentHour] is kept: 7 stays 07:xx,
     * 19 stays 19:xx. [dialIndex] is 0..11 where 0 is 12 on the dial.
     */
    fun apply12HourDial(currentHour: Int, dialIndex: Int): Int = dialIndex + if (currentHour >= 12) 12 else 0
}
