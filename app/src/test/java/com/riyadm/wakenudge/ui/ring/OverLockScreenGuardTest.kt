package com.riyadm.wakenudge.ui.ring

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every screen that must show over the lock screen and light the display does so on Android 8.0 too. There the activity
 * methods and the manifest attributes do not exist yet (both are API 27), and only the window flags work.
 */
class OverLockScreenGuardTest {
    // Unit tests run with the module directory (app/) as the working directory.
    private val screens = File("src/main/java/com/riyadm/wakenudge/ui/ring").listFiles { f -> f.name.endsWith("Activity.kt") }!!.sortedBy { it.name }

    @Test fun `the ring, safe ring and still-awake screens are the ones that show over the lock screen`() {
        assertEquals(
            listOf("RingActivity.kt", "SafeRingActivity.kt", "WakeCheckActivity.kt"),
            screens.filter { it.readText().contains("setShowWhenLocked(true)") }.map { it.name },
        )
    }

    @Test fun `each of them also sets the window flags that Android 8_0 needs`() {
        for (screen in screens) {
            val text = screen.readText()
            if (!text.contains("setShowWhenLocked(true)")) continue
            // The safe ring screen had only the API 27 half: on Android 8.0 it stayed behind the lock screen, display off.
            assertTrue("${screen.name} has no fallback below API 27", Regex("""O_MR1\)\s*\{[^}]*setShowWhenLocked\(true\)[^}]*setTurnScreenOn\(true\)[^}]*\}\s*else\s*\{""").containsMatchIn(text))
            assertTrue("${screen.name} does not show over the lock screen on Android 8.0", text.contains("FLAG_SHOW_WHEN_LOCKED"))
            assertTrue("${screen.name} does not light the display on Android 8.0", text.contains("FLAG_TURN_SCREEN_ON"))
        }
    }
}
