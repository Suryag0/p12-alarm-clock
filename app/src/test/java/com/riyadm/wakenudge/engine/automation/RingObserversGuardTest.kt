package com.riyadm.wakenudge.engine.automation

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sleep tracking and the automation events watch the ring and the history without ever acting on them: a bug in either
 * must not be able to change an alarm. They follow the history for what no ring session shows (a snoozed alarm dismissed
 * from its notification), and that must stay a read.
 */
class RingObserversGuardTest {

    // Unit tests run with the module directory (app/) as the working directory.
    private val sources = File("src/main/java/com/riyadm/wakenudge")
    private val observers = listOf("engine/sleeptrack/SleepTracker.kt", "engine/automation/AutomationBroadcaster.kt")

    @Test fun `the observers follow the history`() {
        for (path in observers) assertTrue(path, File(sources, path).readText().contains("history.observeRecent("))
    }

    @Test fun `the observers never write the history or the ring, and never reach the ring controller`() {
        for (path in observers) {
            val text = File(sources, path).readText()
            assertFalse("$path writes the history", Regex("""\bhistory\.(start|update|clear|replaceAll|deleteOlderThan)\(""").containsMatchIn(text))
            assertFalse("$path changes the ring", Regex("""ringStore\.(set|update|setUiVisible)\(""").containsMatchIn(text))
            assertFalse("$path reaches the ring controller", text.contains("RingController"))
            assertFalse("$path reacts inside the call that changed the ring", text.contains("Dispatchers.Main.immediate"))
        }
    }
}
