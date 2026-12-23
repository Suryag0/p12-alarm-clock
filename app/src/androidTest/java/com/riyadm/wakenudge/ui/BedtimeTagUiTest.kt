package com.riyadm.wakenudge.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.domain.sleep.TagWriteResult
import com.riyadm.wakenudge.ui.sleeptrack.BedtimeTagRowContent
import com.riyadm.wakenudge.ui.sleeptrack.BedtimeTagSheetContent
import com.riyadm.wakenudge.ui.sleeptrack.TagSetupStep
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The bedtime tag's row and set-up sheet: every button is there when it is needed, also on a narrow phone with huge text. */
@RunWith(AndroidJUnit4::class)
class BedtimeTagUiTest {
    @get:Rule val compose = createComposeRule()

    private val clicks = mutableListOf<String>()

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        // The badge pulses for ever, so the screen is never idle on its own.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                WakeNudgeTheme { Box(Modifier.width(320.dp)) { content() } }
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    private fun tap(text: String) {
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(500)
    }

    @Test fun theRowOffersTurnOffOnlyWhenItIsOn() {
        var on by mutableStateOf(false)
        show {
            Box(Modifier.verticalScroll(rememberScrollState())) {
                BedtimeTagRowContent(on = on, nfcOn = true, shape = RoundedCornerShape(8.dp), onSetUp = { clicks += "set up" }, onTurnOff = { clicks += "off" })
            }
        }
        compose.onNodeWithText("Turn off").assertDoesNotExist()
        tap("Set up a tag")
        on = true
        compose.mainClock.advanceTimeBy(500)
        tap("Set up another tag")
        tap("Turn off")
        assertEquals(listOf("set up", "set up", "off"), clicks)
    }

    @Test fun theSheetAsksBeforeReplacingAndSaysWhenItIsDone() {
        var step by mutableStateOf<TagSetupStep>(TagSetupStep.Waiting)
        show {
            BedtimeTagSheetContent(step, nfcOn = true, blocked = false, onReplace = { clicks += "replace" }, onOpenNfc = {}, onAllow = {}, onClose = { clicks += "close" })
        }
        compose.onNodeWithText("Replace").assertDoesNotExist()
        for (asks in listOf(TagWriteResult.HAS_OTHER_CONTENT, TagWriteResult.HAS_OTHER_BEDTIME_TAG)) {
            step = TagSetupStep.Done(asks)
            compose.mainClock.advanceTimeBy(500)
            tap("Replace")
        }
        step = TagSetupStep.Done(TagWriteResult.READY)
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Replace").assertDoesNotExist()
        tap("Done")
        assertEquals(listOf("replace", "replace", "close"), clicks)
    }

    @Test fun withNfcOffTheSheetLeadsToTheSetting() {
        show {
            BedtimeTagSheetContent(TagSetupStep.Waiting, nfcOn = false, blocked = false, onReplace = {}, onOpenNfc = { clicks += "nfc" }, onAllow = {}, onClose = {})
        }
        compose.onNodeWithText("Hold the back of your phone against the tag.").assertDoesNotExist()
        tap("Open NFC settings")
        assertEquals(listOf("nfc"), clicks)
    }

    @Test fun whenAndroidBlocksTagsTheSheetLeadsToTheSetting() {
        show {
            BedtimeTagSheetContent(TagSetupStep.Waiting, nfcOn = true, blocked = true, onReplace = {}, onOpenNfc = {}, onAllow = { clicks += "allow" }, onClose = {})
        }
        tap("Open settings")
        assertEquals(listOf("allow"), clicks)
    }
}
