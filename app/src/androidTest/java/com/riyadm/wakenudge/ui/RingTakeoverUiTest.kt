package com.riyadm.wakenudge.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.Difficulty
import com.riyadm.wakenudge.domain.model.MissionConfig
import com.riyadm.wakenudge.domain.model.MissionType
import com.riyadm.wakenudge.domain.model.SnoozeSettings
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.missions.MissionHost
import com.riyadm.wakenudge.ui.ring.HoldButton
import com.riyadm.wakenudge.ui.ring.RingActions
import com.riyadm.wakenudge.ui.ring.RingMissionContent
import com.riyadm.wakenudge.ui.ring.RingScreen
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One ring taking over the screen of another, as a queued alarm or timer does the moment the ring before it ends: the
 * session changes under a screen that stays where it is. Nothing the screen remembered for the first ring may act on the
 * second.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class RingTakeoverUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()

    private val dismissed = AtomicInteger()
    private val snoozed = AtomicInteger()
    private val math = listOf(MissionConfig(MissionType.MATH, Difficulty.EASY, 1))

    private fun session(alarm: Alarm, kind: RingKind = RingKind.PRIMARY, eventId: Long = alarm.id) = RingSession(
        alarm = alarm, kind = kind, phase = RingPhase.RINGING, eventId = eventId, scheduledAt = 0, startedAt = 0,
        timerId = if (kind == RingKind.TIMER) 7 else 0,
    )

    /** Shows [first], and returns the way to put another ring on the same screen. */
    private fun show(first: RingSession): (RingSession) -> Unit {
        var session by mutableStateOf(first)
        compose.setContent {
            WakeNudgeTheme {
                RingScreen(
                    session = session, settings = AppSettings(),
                    actions = RingActions(
                        onSnooze = { snoozed.incrementAndGet() }, onDismiss = { dismissed.incrementAndGet() },
                        onEmergencyStop = {}, onAddMinute = {}, onHide = {}, onInteraction = {}, onMissionProgress = {},
                    ),
                    missionContent = { missions, onInteraction, onProgress, onComplete, done -> RingMissionContent(missions, onInteraction, onProgress, onComplete, done) },
                )
            }
        }
        return { next -> compose.runOnUiThread { session = next } }
    }

    @Test fun aPlainAlarmTakingOverAMissionScreenIsNotDismissedByIt() {
        val takeOver = show(session(Alarm(id = 1, label = "First", missions = math)))
        compose.onNodeWithText("Solve to dismiss").performClick()
        compose.onNodeWithText("Complete to dismiss").assertIsDisplayed()

        takeOver(session(Alarm(id = 2, label = "Second")))
        compose.waitForIdle()

        assertEquals("the second alarm was dismissed without a touch", 0, dismissed.get())
        // It starts on its own screen, with its own way to end it.
        compose.onNodeWithText("Second").assertIsDisplayed()
        compose.onNodeWithText("Slide to dismiss").assertIsDisplayed()
        compose.onNodeWithText("Complete to dismiss").assertDoesNotExist()
    }

    @Test fun aTimerTakingOverAMissionScreenIsNotStoppedByIt() {
        val takeOver = show(session(Alarm(id = 1, missions = math)))
        compose.onNodeWithText("Solve to dismiss").performClick()

        takeOver(session(Alarm(id = -1007, label = "Eggs"), kind = RingKind.TIMER, eventId = -1))
        compose.waitForIdle()

        assertEquals(0, dismissed.get())
        compose.onNodeWithText("Slide to stop").assertIsDisplayed()
    }

    @Test fun anAlarmTakingOverASnoozeMissionScreenIsNotSnoozedByIt() {
        val takeOver = show(session(Alarm(id = 1, snoozeMissions = math)))
        compose.onNodeWithText("Solve to snooze").performClick()
        compose.onNodeWithText("Complete to snooze").assertIsDisplayed()

        takeOver(session(Alarm(id = 2, label = "Second", snooze = SnoozeSettings(minutes = 7))))
        compose.waitForIdle()

        assertEquals("the second alarm was snoozed without a touch", 0, snoozed.get())
        assertEquals(0, dismissed.get())
        compose.onNodeWithText("Snooze · 7 min").assertIsDisplayed()
    }

    @Test fun anotherAlarmWithMissionsStartsOnItsOwnScreenNotInsideTheMission() {
        val takeOver = show(session(Alarm(id = 1, missions = math)))
        compose.onNodeWithText("Solve to dismiss").performClick()

        takeOver(session(Alarm(id = 2, label = "Second", missions = math)))
        compose.waitForIdle()

        compose.onNodeWithText("Second").assertIsDisplayed()
        compose.onNodeWithText("Solve to dismiss").assertIsDisplayed()
        assertEquals(0, dismissed.get())
    }

    @Test fun aHoldActsForWhatTheButtonIsDrawnForNowNotWhatItWasFirstDrawnFor() {
        var drawnFor by mutableStateOf("first")
        val completed = mutableListOf<String>()
        compose.setContent {
            WakeNudgeTheme {
                val now = drawnFor
                HoldButton(label = "Hold 1 s to dismiss", holdSeconds = 1, actionDescription = "Dismiss alarm", onComplete = { completed += now })
            }
        }
        compose.runOnUiThread { drawnFor = "second" }
        compose.waitForIdle()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Dismiss alarm").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithContentDescription("Dismiss alarm").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertEquals("the hold completed for the composition it was first set up in", listOf("second"), completed)
    }

    @Test fun aChainOfNoMissionsNeverReportsItselfDone() {
        val completed = AtomicInteger()
        compose.setContent {
            WakeNudgeTheme { MissionHost(emptyList(), progressKeptElsewhere = true, onComplete = { completed.incrementAndGet() }) }
        }
        compose.waitForIdle()
        assertEquals(0, completed.get())
        compose.onNodeWithText("All done!").assertDoesNotExist()
    }
}
