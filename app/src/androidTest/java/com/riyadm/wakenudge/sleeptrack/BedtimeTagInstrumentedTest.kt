package com.riyadm.wakenudge.sleeptrack

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.wakenudge.MainActivity
import com.riyadm.wakenudge.data.sleep.SleepRepository
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmEvent
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.repository.HistoryRepository
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.sleep.BedtimeTagFormat
import com.riyadm.wakenudge.domain.sleep.BedtimeToken
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RingSessionStore
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagInbox
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagStore
import com.riyadm.wakenudge.engine.sleeptrack.MovementSensor
import com.riyadm.wakenudge.engine.sleeptrack.SleepTrackService
import com.riyadm.wakenudge.engine.sleeptrack.SleepTracker
import com.riyadm.wakenudge.engine.sleeptrack.toNdefMessage
import com.riyadm.wakenudge.engine.sleeptrack.toTagRecords
import com.riyadm.wakenudge.ui.sleeptrack.BedtimeTagActivity
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bedtime tag's activity with the intents Android's NFC service sends, and the ones another app could make up. No tag
 * and no NFC chip is needed. The phone must be unlocked for the last test, which really tracks for a moment.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class BedtimeTagInstrumentedTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var store: BedtimeTagStore
    @Inject lateinit var inbox: BedtimeTagInbox
    @Inject lateinit var rings: RingSessionStore
    @Inject lateinit var tracker: SleepTracker
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var nights: SleepRepository
    @Inject lateinit var history: HistoryRepository

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val format = BedtimeTagFormat(context.packageName)
    private val token = BedtimeToken.random()
    private var before: BedtimeToken? = null
    private var pastAlarms: List<AlarmEvent>? = null
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @Before fun setUp() {
        hilt.inject()
        before = store.token.value
        store.save(token)
    }

    @After fun tearDown() {
        rings.set(null)
        monitors.forEach(instrumentation::removeMonitor)
        before?.let(store::save) ?: store.turnOff()
        pastAlarms?.let { runBlocking { history.replaceAll(it) } }
    }

    private fun intent(message: NdefMessage?) = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED).setClass(context, BedtimeTagActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .apply { message?.let { putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(it)); data = it.records.first().toUri() } }

    private fun tag(token: BedtimeToken) = format.full(token).toNdefMessage()

    /** Watches for the main activity; [block] keeps it from really opening. */
    private fun watchMain(block: Boolean): Instrumentation.ActivityMonitor =
        Instrumentation.ActivityMonitor(MainActivity::class.java.name, if (block) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null) else null, block)
            .also { instrumentation.addMonitor(it); monitors += it }

    private fun await(what: String, millis: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + millis
        while (!condition()) {
            assertTrue("timed out waiting for $what", SystemClock.elapsedRealtime() < end)
            Thread.sleep(50)
        }
    }

    /** Sends [intent] and returns what the screen is told about the token. */
    private fun told(intent: Intent): Boolean? {
        val main = watchMain(block = true)
        context.startActivity(intent)
        await("Track my sleep to be opened") { main.hits == 1 }
        // Android tells only the first monitor that matches.
        instrumentation.removeMonitor(main)
        return inbox.take()?.tokenMatches
    }

    @Test fun androidSendsATouchedTagHere() {
        val message = tag(token)
        val implicit = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED, message.records.first().toUri()).setPackage(context.packageName)
        val found = context.packageManager.queryIntentActivities(implicit, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        assertEquals(listOf(BedtimeTagActivity::class.java.name), found.map { it.activityInfo.name })

        val other = NdefRecord.createExternal("com.example", "sleep", ByteArray(4))
        val foreign = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED, other.toUri()).setPackage(context.packageName)
        assertTrue(context.packageManager.queryIntentActivities(foreign, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).isEmpty())
    }

    @Test fun whatIsWrittenIsValidNdefOfTheSizeCounted() {
        val records = format.full(token)
        val message = records.toNdefMessage()
        assertEquals(records.sumOf { it.byteSize }, message.byteArrayLength)
        val read = NdefMessage(message.toByteArray()).toTagRecords()
        assertTrue(token.matches(format.tokenIn(read)))
        assertEquals(NdefRecord.createApplicationRecord(context.packageName), message.records.last())
        assertEquals(NdefRecord.createExternal(context.packageName, "sleep", records.first().payload), message.records.first())
    }

    @Test fun theRightTokenIsHandedOverAsRight() {
        assertEquals(true, told(intent(tag(token))))
    }

    @Test fun aWrongTokenIsHandedOverAsWrong() {
        assertEquals(false, told(intent(tag(BedtimeToken.random()))))
    }

    @Test fun madeUpIntentsAreHandedOverAsWrong() {
        assertEquals(false, told(intent(null)))
        assertEquals(false, told(intent(NdefMessage(NdefRecord.createUri("https://example.org")))))
        assertEquals(false, told(intent(NdefMessage(NdefRecord.createExternal(context.packageName, "sleep", ByteArray(500))))))
        assertEquals(false, told(intent(null).putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, "not a message")))
        assertEquals("the right token under another action", false, told(intent(tag(token)).setAction(Intent.ACTION_VIEW)))
    }

    @Test fun anOldTagStopsWorkingOnceTurnedOff() {
        store.turnOff()
        assertEquals(false, told(intent(tag(token))))
        store.save(BedtimeToken.random())
        assertEquals(false, told(intent(tag(token))))
    }

    @Test fun nothingOpensWhileAnAlarmIsOn() {
        val main = watchMain(block = true)
        for (phase in RingPhase.entries) {
            rings.set(RingSession(alarm = Alarm(id = 1), kind = RingKind.PRIMARY, phase = phase, eventId = 1, scheduledAt = 0, startedAt = 0))
            val watch = Instrumentation.ActivityMonitor(BedtimeTagActivity::class.java.name, null, false).also { instrumentation.addMonitor(it); monitors += it }
            context.startActivity(intent(tag(token)))
            assertNotNull("the tag's activity ran", watch.waitForActivityWithTimeout(10_000))
            instrumentation.removeMonitor(watch)
            instrumentation.waitForIdleSync()
            Thread.sleep(500)
            assertEquals("$phase", 0, main.hits)
            assertNull("$phase", inbox.pending.value)
        }
    }

    private fun readyToTrack() {
        assumeTrue("this device can feel movement", MovementSensor.available(context))
        val grants = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        grants.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        runBlocking {
            settings.update { it.copy(onboardingDone = true) }
            // An alarm another test has just dismissed would hold the tag back. Put back in tearDown.
            pastAlarms = history.recent(10_000)
            history.clear()
        }
    }

    /** The phone lies on the tag, and is unlocked right after its alarm was dismissed. */
    @Test fun aTouchRightAfterAnAlarmStartsNothing() {
        readyToTrack()
        val now = System.currentTimeMillis()
        runBlocking {
            history.start(AlarmEvent(alarmId = 1, label = "", scheduledAt = now - 120_000, firedAt = now - 120_000, endedAt = now - 60_000, outcome = AlarmOutcome.DISMISSED))
        }
        val main = watchMain(block = false)
        try {
            context.startActivity(intent(tag(token)))
            await("the touch to be answered", 20_000) { main.hits >= 1 && inbox.pending.value == null }
            Thread.sleep(2_000)
            assertFalse("tracking started right after the alarm", tracker.isActive)
        } finally {
            if (tracker.isActive) SleepTrackService.stop(context)
            main.lastActivity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        }
    }

    /** The whole way: a touch starts the night, and a second one leaves it running. */
    @Test fun aTouchStartsTrackingAndAnotherOneNeverStopsIt() {
        readyToTrack()
        val startedAfter = System.currentTimeMillis()
        val main = watchMain(block = false)
        try {
            context.startActivity(intent(tag(token)))
            await("tracking to start", 20_000) { tracker.isActive }

            context.startActivity(intent(tag(token)))
            await("the second touch to be answered") { main.hits >= 1 && inbox.pending.value == null }
            Thread.sleep(1_500)
            assertTrue("a second touch ended the night", tracker.isActive)

            context.startActivity(intent(tag(BedtimeToken.random())))
            Thread.sleep(1_500)
            assertTrue("a strange tag ended the night", tracker.isActive)
        } finally {
            SleepTrackService.stop(context)
            await("tracking to end") { !tracker.isActive }
            assertFalse(tracker.isActive)
            main.lastActivity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
            // The night goes into the app's own sleep.db: take it out again.
            runBlocking { nights.observeLastNight().first()?.takeIf { it.startedAt >= startedAfter }?.let { nights.deleteNight(it.sessionId) } }
        }
        assertNotNull(store.token.value)
    }
}
