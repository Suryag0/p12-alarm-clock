package com.riyadm.wakenudge.ui

import android.content.Intent
import android.provider.AlarmClock
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmDefaults
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.Hardness
import com.riyadm.wakenudge.domain.model.HardnessPresets
import com.riyadm.wakenudge.domain.usecase.ActionResult
import com.riyadm.wakenudge.domain.usecase.AlarmActions
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import com.riyadm.wakenudge.engine.MemorySettings
import com.riyadm.wakenudge.engine.TimerController
import com.riyadm.wakenudge.update.UpdateChecker
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The update check waits for onboarding; finishing it must not leave a new install unaware of a newer release. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    private val settings = MemorySettings(AppSettings(onboardingDone = false))

    /** Records whether onboarding was already marked done when each check ran, as the real checker reads it. */
    private val checks = mutableListOf<Boolean>()
    private val updates = object : UpdateChecker {
        override suspend fun checkIfDue() { checks += settings.current().onboardingDone }
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val actions = mockk<AlarmActions>(relaxed = true)

    private val timers = mockk<TimerController>(relaxed = true)

    private fun viewModel() = MainViewModel(settings, actions, timers, updates)

    private fun timerIntent(flags: Int) = mockk<Intent>(relaxed = true) {
        every { action } returns AlarmClock.ACTION_SET_TIMER
        every { this@mockk.flags } returns flags
        every { getIntExtra(AlarmClock.EXTRA_LENGTH, any()) } returns 600
        every { getStringExtra(AlarmClock.EXTRA_MESSAGE) } returns "Tea"
    }

    private fun voiceAlarmIntent(flags: Int) = mockk<Intent>(relaxed = true) {
        every { action } returns AlarmClock.ACTION_SET_ALARM
        every { this@mockk.flags } returns flags
        every { hasExtra(AlarmClock.EXTRA_HOUR) } returns true
        every { getIntExtra(AlarmClock.EXTRA_HOUR, any()) } returns 6
        every { getIntExtra(AlarmClock.EXTRA_MINUTES, any()) } returns 30
        every { getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS) } returns null
        every { getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, any()) } returns true
    }

    @Test fun `a timer asked for by voice starts once when the app is opened by that request`() {
        assertTrue(viewModel().handleLaunchIntent(timerIntent(flags = Intent.FLAG_ACTIVITY_NEW_TASK), restored = false))
        coVerify(exactly = 1) { timers.create(600_000L, "Tea", startNow = true) }
    }

    @Test fun `reopening the app from Recents does not start the voice timer a second time`() {
        // Android starts a task again with the intent that first opened it, extras and all, and marks it as coming from
        // the history. That is the old request, not a new one.
        val fromRecents = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertFalse(viewModel().handleLaunchIntent(timerIntent(fromRecents), restored = false))
        coVerify(exactly = 0) { timers.create(any(), any(), any()) }
    }

    @Test fun `reopening the app from Recents does not save the voice alarm a second time`() {
        coEvery { actions.save(any(), any()) } returns ActionResult.Done(1L)
        val vm = viewModel()
        assertTrue(vm.handleLaunchIntent(voiceAlarmIntent(flags = 0), restored = false))
        coVerify(exactly = 1) { actions.save(any(), any()) }
        assertFalse(vm.handleLaunchIntent(voiceAlarmIntent(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), restored = false))
        coVerify(exactly = 1) { actions.save(any(), any()) }
    }

    @Test fun `an activity restored from saved state does not act on its launch intent again`() {
        assertFalse(viewModel().handleLaunchIntent(timerIntent(flags = 0), restored = true))
        coVerify(exactly = 0) { timers.create(any(), any(), any()) }
    }

    @Test fun `a request that reaches the open app is always acted on`() {
        // onNewIntent delivers a new request; it never replays the task's first intent.
        viewModel().handleIntent(timerIntent(flags = 0))
        coVerify(exactly = 1) { timers.create(600_000L, "Tea", startNow = true) }
    }

    @Test fun `a new install does not get the card about levels, which is for people who had alarms before them`() {
        viewModel().finishOnboarding()
        assertTrue(kotlinx.coroutines.runBlocking { settings.current() }.levelsCardSeen)
    }

    @Test fun `an alarm set by voice without the editor is Easy, whatever the default level`() {
        kotlinx.coroutines.runBlocking { settings.replace(AppSettings(onboardingDone = true, defaults = AlarmDefaults(level = Hardness.NO_MERCY))) }
        val saved = slot<Alarm>()
        coEvery { actions.save(capture(saved), any()) } returns ActionResult.Done(1L)
        val intent = mockk<Intent>(relaxed = true) {
            every { action } returns AlarmClock.ACTION_SET_ALARM
            every { hasExtra(AlarmClock.EXTRA_HOUR) } returns true
            every { getIntExtra(AlarmClock.EXTRA_HOUR, any()) } returns 6
            every { getIntExtra(AlarmClock.EXTRA_MINUTES, any()) } returns 30
            every { getStringExtra(AlarmClock.EXTRA_MESSAGE) } returns "Gym"
            every { getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS) } returns null
            every { getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, any()) } returns true
        }
        viewModel().handleIntent(intent)
        assertEquals(Hardness.EASY, HardnessPresets.levelOf(saved.captured))
        assertEquals(6 to 30, saved.captured.hour to saved.captured.minute)
        assertEquals("Gym", saved.captured.label)
    }

    @Test fun `finishing onboarding looks for an update once setup is marked done`() {
        viewModel().finishOnboarding()
        assertEquals(listOf(true), checks)
    }

    @Test fun `coming to the foreground looks for an update`() {
        viewModel().onForeground()
        assertTrue(checks.isNotEmpty())
    }
}
