package com.riyadm.wakenudge.ui.components

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dial angles are degrees clockwise from 12 o'clock: top = 0, 3 o'clock = 90, 6 o'clock = 180, 9 o'clock = 270.
 */
class DialMathTest {

    private val eps = 0.001f

    // ---- angleClockwise ---------------------------------------------------------------------------------------------

    @Test fun `angleClockwise maps the four compass points clockwise from the top`() {
        assertEquals(0f, DialMath.angleClockwise(0f, -1f), eps)   // 12 o'clock
        assertEquals(90f, DialMath.angleClockwise(1f, 0f), eps)   // 3 o'clock
        assertEquals(180f, DialMath.angleClockwise(0f, 1f), eps)  // 6 o'clock
        assertEquals(270f, DialMath.angleClockwise(-1f, 0f), eps) // 9 o'clock
    }

    @Test fun `angleClockwise puts diagonals and other vectors in the right quadrant`() {
        assertEquals(45f, DialMath.angleClockwise(1f, -1f), eps)
        assertEquals(135f, DialMath.angleClockwise(1f, 1f), eps)
        assertEquals(225f, DialMath.angleClockwise(-1f, 1f), eps)
        assertEquals(315f, DialMath.angleClockwise(-1f, -1f), eps)
        assertEquals(36.87f, DialMath.angleClockwise(3f, -4f), 0.01f)
        assertEquals(306.87f, DialMath.angleClockwise(-4f, -3f), 0.01f)
    }

    @Test fun `angleClockwise stays in zero until 360 for every direction`() {
        var deg = 0.0
        while (deg < 360.0) {
            val rad = Math.toRadians(deg)
            val angle = DialMath.angleClockwise(sin(rad).toFloat(), -cos(rad).toFloat())
            assertTrue("$deg degrees gave $angle", angle >= 0f && angle < 360f)
            assertEquals("$deg degrees", deg.toFloat(), angle, 0.01f)
            deg += 0.25
        }
    }

    // ---- hour12FromAngle --------------------------------------------------------------------------------------------

    @Test fun `hour12FromAngle gives zero for twelve and three for a quarter turn`() {
        assertEquals(0, DialMath.hour12FromAngle(0f))
        assertEquals(3, DialMath.hour12FromAngle(90f))
        assertEquals(6, DialMath.hour12FromAngle(180f))
        assertEquals(9, DialMath.hour12FromAngle(270f))
        assertEquals(0, DialMath.hour12FromAngle(359f))
        assertEquals(0, DialMath.hour12FromAngle(360f))
    }

    @Test fun `hour12FromAngle rounds to the nearest hour and wraps 12 back to zero`() {
        // 30 degrees per hour, Math.round rounds half up, so the boundary is 15 degrees (and 345).
        assertEquals(0, DialMath.hour12FromAngle(14f))
        assertEquals(1, DialMath.hour12FromAngle(15f))
        assertEquals(1, DialMath.hour12FromAngle(29f))  // 29/30 = 0.967 -> rounds to 1, NOT 0
        assertEquals(1, DialMath.hour12FromAngle(31f))
        assertEquals(11, DialMath.hour12FromAngle(344f))
        assertEquals(0, DialMath.hour12FromAngle(345f)) // 11.5 -> 12 -> wraps to 0
    }

    @Test fun `hour12FromAngle normalises negative angles`() {
        assertEquals(11, DialMath.hour12FromAngle(-30f))
        assertEquals(3, DialMath.hour12FromAngle(-270f))
        assertEquals(0, DialMath.hour12FromAngle(-15f)) // Math.round(-0.5) = 0 (half rounds towards +infinity)
    }

    // ---- apply12HourDial --------------------------------------------------------------------------------------------

    @Test fun `apply12HourDial keeps the AM PM half for the dial index`() {
        // dialIndex is 0-based: 0 is "12" on the dial, 1..11 are 1..11.
        assertEquals(0, DialMath.apply12HourDial(7, 0))   // 12 on dial, AM half -> 00:xx
        assertEquals(12, DialMath.apply12HourDial(19, 0)) // 12 on dial, PM half -> 12:xx
        assertEquals(7, DialMath.apply12HourDial(7, 7))   // 7 on dial, AM half -> 07:xx
        assertEquals(19, DialMath.apply12HourDial(19, 7)) // 7 on dial, PM half -> 19:xx
        assertEquals(17, DialMath.apply12HourDial(19, 5)) // 5 on dial, PM half -> 17:xx
    }

    @Test fun `apply12HourDial treats midnight as AM and noon as PM`() {
        assertEquals(0, DialMath.apply12HourDial(0, 0))
        assertEquals(12, DialMath.apply12HourDial(12, 0))
        assertEquals(11, DialMath.apply12HourDial(0, 11))
        assertEquals(23, DialMath.apply12HourDial(12, 11))
    }

    @Test fun `apply12HourDial switches the half at hours 0 and 12`() {
        assertEquals(0, DialMath.apply12HourDial(11, 0))  // 11 AM + 12 on dial -> 12 AM (midnight)
        assertEquals(12, DialMath.apply12HourDial(13, 0)) // 1 PM + 12 on dial -> 12 PM (noon)
    }

    @Test fun `a 12-hour dial angle keeps the AM PM half of the current hour`() {
        assertEquals(3, DialMath.apply12HourDial(7, DialMath.hour12FromAngle(90f)))    // 3 AM
        assertEquals(15, DialMath.apply12HourDial(19, DialMath.hour12FromAngle(90f)))  // 3 PM
    }

    // ---- hour24FromAngle --------------------------------------------------------------------------------------------

    @Test fun `hour24FromAngle uses fifteen degree steps`() {
        assertEquals(0, DialMath.hour24FromAngle(0f))
        assertEquals(1, DialMath.hour24FromAngle(15f))
        assertEquals(12, DialMath.hour24FromAngle(180f))
        assertEquals(23, DialMath.hour24FromAngle(345f))
        assertEquals(23, DialMath.hour24FromAngle(352.4f))
        assertEquals(0, DialMath.hour24FromAngle(359f))
    }

    @Test fun `hour24FromAngle rounds half hours up so 352_5 degrees wraps to zero`() {
        assertEquals(1, DialMath.hour24FromAngle(7.5f))    // round(0.5) = 1
        assertEquals(0, DialMath.hour24FromAngle(352.5f))  // round(23.5) = 24 -> % 24 = 0, NOT 23
        assertEquals(12, DialMath.hour24FromAngle(172.5f)) // round(11.5) = 12
        assertEquals(13, DialMath.hour24FromAngle(187.5f)) // round(12.5) = 13
    }

    @Test fun `hour24FromAngle normalises negative angles`() {
        assertEquals(23, DialMath.hour24FromAngle(-15f))
        assertEquals(12, DialMath.hour24FromAngle(-180f))
    }

    // ---- minuteFromAngle --------------------------------------------------------------------------------------------

    @Test fun `minuteFromAngle uses six degree steps`() {
        assertEquals(0, DialMath.minuteFromAngle(0f))
        assertEquals(1, DialMath.minuteFromAngle(6f))
        assertEquals(30, DialMath.minuteFromAngle(180f))
        assertEquals(59, DialMath.minuteFromAngle(354f))
        assertEquals(0, DialMath.minuteFromAngle(359.9f))
    }

    @Test fun `minuteFromAngle rounds half minutes up and wraps sixty back to zero`() {
        assertEquals(0, DialMath.minuteFromAngle(2.9f))
        assertEquals(1, DialMath.minuteFromAngle(3f))    // round(0.5) = 1
        assertEquals(59, DialMath.minuteFromAngle(356.9f))
        assertEquals(0, DialMath.minuteFromAngle(357f))  // round(59.5) = 60 -> 0
    }

    @Test fun `minuteFromAngle normalises negative angles`() {
        assertEquals(59, DialMath.minuteFromAngle(-6f))
        assertEquals(30, DialMath.minuteFromAngle(-180f))
    }

    // ---- hourAngle --------------------------------------------------------------------------------------------------

    @Test fun `hourAngle spaces hours over 24 hours on a 24-hour dial`() {
        assertEquals(0f, DialMath.hourAngle(0, is24 = true), eps)
        assertEquals(195f, DialMath.hourAngle(13, is24 = true), eps)
        assertEquals(345f, DialMath.hourAngle(23, is24 = true), eps)
        assertEquals(285f, DialMath.hourAngle(19, is24 = true), eps)
    }

    @Test fun `hourAngle compresses hours onto a 12-hour dial`() {
        assertEquals(210f, DialMath.hourAngle(19, is24 = false), eps) // 19 % 12 = 7 -> 7 * 30
        assertEquals(0f, DialMath.hourAngle(12, is24 = false), eps)
        assertEquals(0f, DialMath.hourAngle(0, is24 = false), eps)
        assertEquals(90f, DialMath.hourAngle(15, is24 = false), eps) // 15 % 12 = 3
    }

    // ---- minuteAngle ------------------------------------------------------------------------------------------------

    @Test fun `minuteAngle spaces minutes six degrees apart`() {
        assertEquals(0f, DialMath.minuteAngle(0), eps)
        assertEquals(180f, DialMath.minuteAngle(30), eps)
        assertEquals(354f, DialMath.minuteAngle(59), eps)
        assertEquals(0f, DialMath.minuteAngle(60), eps)
    }
}
