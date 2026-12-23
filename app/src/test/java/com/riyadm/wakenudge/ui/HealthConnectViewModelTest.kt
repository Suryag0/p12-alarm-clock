package com.riyadm.wakenudge.ui

import com.riyadm.wakenudge.data.sleep.SleepNights
import com.riyadm.wakenudge.ui.sleeptrack.HealthConnectViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Switching Health Connect on: already allowed, allowed now, refused, refused for good, and allowed later in its settings. */
@OptIn(ExperimentalCoroutinesApi::class)
class HealthConnectViewModelTest {
    private var allowed = false
    private val nights = mockk<SleepNights>(relaxed = true) {
        every { link } returns emptyFlow()
        coEvery { canRead() } answers { allowed }
    }
    private var asked = 0

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `allowed already - on without a question`() {
        allowed = true
        HealthConnectViewModel(nights).turnOn { asked++ }
        assertEquals(0, asked)
        verify(exactly = 1) { nights.setEnabled(true) }
    }

    @Test fun `allowed when asked`() {
        val vm = HealthConnectViewModel(nights)
        vm.turnOn { asked++ }
        assertEquals(1, asked)
        verify(exactly = 0) { nights.setEnabled(any()) }
        allowed = true
        vm.answered()
        verify(exactly = 1) { nights.setEnabled(true) }
        assertFalse(vm.denied.value)
    }

    @Test fun `refused, also when Android does not ask any more, shows the way to the settings and stays off`() {
        val vm = HealthConnectViewModel(nights)
        repeat(3) {
            vm.turnOn { asked++; vm.answered() }
            assertTrue(vm.denied.value)
        }
        assertEquals(3, asked)
        vm.refresh()
        assertTrue(vm.denied.value)
        verify(exactly = 0) { nights.setEnabled(any()) }
    }

    @Test fun `allowed in Health Connect's settings after a refusal - on when the user comes back`() {
        val vm = HealthConnectViewModel(nights)
        vm.turnOn { vm.answered() }
        allowed = true
        vm.refresh()
        assertFalse(vm.denied.value)
        verify(exactly = 1) { nights.setEnabled(true) }
    }

    @Test fun `coming back never switches on what the user did not ask for`() {
        allowed = true
        val vm = HealthConnectViewModel(nights)
        vm.refresh()
        vm.turnOff()
        vm.refresh()
        verify(exactly = 0) { nights.setEnabled(true) }
        verify(exactly = 1) { nights.setEnabled(false) }
    }
}
