package com.riyadm.wakenudge.engine.sleeptrack

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.sleep.BedtimeToken
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The way of a touch from the tag's activity to the screen, the stored token, and what a start asks for. */
class BedtimeTagTouchTest {
    private class Clock(var now: Long = 1_000_000L) : TimeSource {
        override fun nowMillis() = 0L
        override fun zone(): ZoneId = ZoneOffset.UTC
        override fun elapsedMillis() = now
    }

    @Test fun `a touch is answered once`() {
        val inbox = BedtimeTagInbox(Clock())
        assertNull(inbox.take())
        inbox.post(tokenMatches = true)
        assertEquals(true, inbox.take()?.tokenMatches)
        assertNull(inbox.take())
    }

    @Test fun `a touch nobody picked up in time never starts anything later`() {
        val clock = Clock()
        val inbox = BedtimeTagInbox(clock)
        inbox.post(tokenMatches = true)
        clock.now += BedtimeTagInbox.MAX_AGE_MS + 1
        assertNull(inbox.take())
        inbox.post(tokenMatches = true)
        clock.now += BedtimeTagInbox.MAX_AGE_MS
        assertNotNull(inbox.take())
    }

    @Test fun `the last touch counts`() {
        val inbox = BedtimeTagInbox(Clock())
        inbox.post(tokenMatches = true)
        inbox.post(tokenMatches = false)
        assertEquals(false, inbox.take()?.tokenMatches)
        assertNull(inbox.take())
    }

    // ---- the stored token ------------------------------------------------------------------------------------------

    private val saved = mutableMapOf<String, String?>()
    private val context: Context = run {
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers { saved[firstArg()] = secondArg(); editor }
        every { editor.remove(any()) } answers { saved.remove(firstArg<String>()); editor }
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(any(), any()) } answers { saved[firstArg()] ?: secondArg() }
        every { prefs.edit() } returns editor
        mockk { every { getSharedPreferences(any(), any()) } returns prefs }
    }

    @Test fun `the token is kept over a restart, and turning off forgets it`() {
        val token = BedtimeToken.random()
        assertNull(BedtimeTagStore(context).token.value)
        BedtimeTagStore(context).save(token)
        val later = BedtimeTagStore(context)
        assertTrue(token.matches(later.token.value))
        later.turnOff()
        assertNull(later.token.value)
        assertNull(BedtimeTagStore(context).token.value)
    }

    // ---- permissions -----------------------------------------------------------------------------------------------

    private val activity = Manifest.permission.ACTIVITY_RECOGNITION
    private val mic = Manifest.permission.RECORD_AUDIO
    private val notifications = Manifest.permission.POST_NOTIFICATIONS

    @Test fun `a start asks for what this Android version needs, and the microphone only with Record snoring`() {
        assertEquals(emptyList<String>(), StartPermissions.missing(29, recordSnoring = false) { false })
        assertEquals(listOf(mic), StartPermissions.missing(29, recordSnoring = true) { false })
        assertEquals(listOf(notifications), StartPermissions.missing(33, recordSnoring = false) { false })
        assertEquals(listOf(activity, mic, notifications), StartPermissions.missing(34, recordSnoring = true) { false })
        assertEquals(listOf(activity, notifications), StartPermissions.missing(34, recordSnoring = false) { false })
        assertEquals(listOf(mic), StartPermissions.missing(37, recordSnoring = true) { it != mic })
        assertEquals(emptyList<String>(), StartPermissions.missing(37, recordSnoring = true) { true })
    }

    // ---- the source ------------------------------------------------------------------------------------------------

    // Unit tests run with the module directory (app/) as the working directory.
    private val sources = File("src/main/java/com/riyadm/wakenudge")
    private val feature = listOf(
        "domain/sleep/BedtimeTag.kt", "engine/sleeptrack/BedtimeTagStore.kt", "engine/sleeptrack/NdefTags.kt",
        "ui/sleeptrack/BedtimeTagActivity.kt", "ui/sleeptrack/BedtimeTagViewModel.kt", "ui/sleeptrack/BedtimeTagUi.kt",
    )

    @Test fun `no tag is ever locked`() {
        sources.walk().filter { it.extension == "kt" }.forEach { f ->
            assertFalse(f.path, Regex("""\b(makeReadOnly|formatReadOnly)\(""").containsMatchIn(f.readText()))
        }
    }

    @Test fun `the feature logs nothing, never stops a night and never touches the ring`() {
        for (path in feature) {
            val text = File(sources, path).readText()
            assertFalse("$path logs", Regex("""\bLog\.|diagnostics|println\(""").containsMatchIn(text))
            assertFalse("$path stops tracking", Regex("""tracker\.stop|SleepTrackService\.stop|ACTION_STOP""").containsMatchIn(text))
            assertFalse("$path changes the ring", Regex("""rings\.(set|update|setUiVisible)\(|RingController""").containsMatchIn(text))
            assertFalse("$path writes the history", Regex("""\bhistory\.(start|update|clear|replaceAll|deleteOlderThan)\(""").containsMatchIn(text))
        }
    }

    @Test fun `the exported activity looks at the alarm and the token, and starts no service itself`() {
        val text = File(sources, "ui/sleeptrack/BedtimeTagActivity.kt").readText()
        assertTrue(text.contains("rings.current == null && !rings.isUiVisible.value"))
        assertTrue(text.contains(".matches("))
        assertFalse(text.contains("SleepTrackService"))
        // The main activity is exported as well: nothing it could be sent may say that a token was right.
        assertFalse(text.contains("putExtra"))
        assertFalse("not over the lock screen", text.contains("setShowWhenLocked"))
    }

    @Test fun `the manifest and the writer agree on the record's type`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val entry = manifest.substringAfter("android:name=\".ui.sleeptrack.BedtimeTagActivity\"").substringBefore("</activity>")
        assertTrue(entry.contains("android:pathPrefix=\"/\${applicationId}${com.riyadm.wakenudge.domain.sleep.BedtimeTagFormat.TYPE_SUFFIX}\""))
        assertTrue(entry.contains("android.nfc.action.NDEF_DISCOVERED"))
        assertFalse(entry.contains("showWhenLocked"))
    }

    @Test fun `the token is not in the app's backup file`() {
        File(sources, "data/backup").listFiles()!!.forEach { assertFalse(it.name, it.readText().contains("bedtime_tag", ignoreCase = true) || it.readText().contains("BedtimeTag")) }
    }
}
