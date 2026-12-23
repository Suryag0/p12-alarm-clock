package com.riyadm.wakenudge.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.wakenudge.data.sleep.HealthConnectSource
import com.riyadm.wakenudge.data.sleep.HealthLink
import com.riyadm.wakenudge.domain.sleep.HealthOrigin
import com.riyadm.wakenudge.domain.sleep.SleepScore
import com.riyadm.wakenudge.ui.sleeptrack.HealthConnectActions
import com.riyadm.wakenudge.ui.sleeptrack.HealthConnectRow
import com.riyadm.wakenudge.ui.sleeptrack.HealthConnectUi
import com.riyadm.wakenudge.ui.sleeptrack.HealthRationaleActivity
import com.riyadm.wakenudge.ui.sleeptrack.HealthRationaleScreen
import com.riyadm.wakenudge.ui.sleeptrack.NightOriginLine
import com.riyadm.wakenudge.ui.sleeptrack.SleepScoreBreakdown
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Health Connect row in every state, at a large font on a narrow phone, and the page Health Connect opens. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class HealthConnectUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tapped = mutableListOf<String>()
    private val actions = HealthConnectActions(
        onToggle = { tapped += "toggle $it" }, onAllow = { tapped += "allow" }, onOpen = { tapped += "open" }, onUpdate = { tapped += "update" },
    )
    private var ui by mutableStateOf(HealthConnectUi(HealthLink.OFF, denied = false, actions = actions))

    private fun show() = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
            WakeNudgeTheme { Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { HealthConnectRow(ui) } }
        }
    }

    @Test fun theRowInEveryState() {
        show()
        val switch = "Use sleep from Health Connect"
        compose.onNode(isToggleable()).assertIsOff().performClick()
        compose.onNodeWithText("Open Health Connect").assertDoesNotExist()

        compose.runOnIdle { ui = HealthConnectUi(HealthLink.OFF, denied = true, actions = actions) }
        compose.onNode(isToggleable()).assertIsOff()
        compose.onNodeWithText("Open Health Connect").performScrollTo().assertIsDisplayed().performClick()

        compose.runOnIdle { ui = HealthConnectUi(HealthLink.ON, denied = false, actions = actions) }
        compose.onNode(isToggleable()).performScrollTo().assertIsOn().performClick()

        compose.runOnIdle { ui = HealthConnectUi(HealthLink.NOT_ALLOWED, denied = false, actions = actions) }
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Allow").performScrollTo().assertIsDisplayed().performClick()

        compose.runOnIdle { ui = HealthConnectUi(HealthLink.UPDATE_NEEDED, denied = false, actions = actions) }
        compose.onNodeWithText(switch).performScrollTo().performClick()

        compose.runOnIdle { ui = HealthConnectUi(HealthLink.HIDDEN, denied = true, actions = actions) }
        compose.onNodeWithText(switch).assertDoesNotExist()
        assertEquals(listOf("toggle true", "open", "toggle false", "allow", "update"), tapped)
    }

    @Test fun aNightSaysWhereItCameFromAndWhatWasNotRecorded() {
        compose.setContent {
            WakeNudgeTheme {
                Column {
                    NightOriginLine(HealthOrigin("com.fitbit", "Fitbit"))
                    NightOriginLine(HealthOrigin("com.example"))
                    SleepScoreBreakdown(SleepScore.Score(100, mapOf(SleepScore.Part.ASLEEP to 40, SleepScore.Part.AWAKE to 20, SleepScore.Part.EFFICIENCY to 25)), otherApp = true)
                }
            }
        }
        compose.onNodeWithText("From Fitbit").assertIsDisplayed()
        compose.onNodeWithText("From Health Connect").assertIsDisplayed()
        compose.onNodeWithText("Not recorded, so not counted", substring = true).assertIsDisplayed()
    }

    @Test fun thePageSaysWhySleepIsReadAtALargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { WakeNudgeTheme { HealthRationaleScreen {} } }
        }
        compose.onNodeWithText("You can stop at any time", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun healthConnectCanOpenThePage() {
        val pm = context.packageManager
        val before14 = Intent("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE").setPackage(context.packageName)
        assertEquals(HealthRationaleActivity::class.java.name, pm.resolveActivity(before14, 0)?.activityInfo?.name)
        ActivityScenario.launch<HealthRationaleActivity>(before14).use { it.onActivity { page -> assertNotNull(page) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val from14 = Intent("android.intent.action.VIEW_PERMISSION_USAGE").addCategory("android.intent.category.HEALTH_PERMISSIONS").setPackage(context.packageName)
            assertEquals("android.permission.START_VIEW_PERMISSION_USAGE", pm.resolveActivity(from14, 0)?.activityInfo?.permission)
        }
    }

    @Test fun sleepIsTheOnlyHealthPermissionOfTheInstalledApp() {
        @Suppress("DEPRECATION")
        val asked = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertEquals(listOf(HealthConnectSource.READ_SLEEP), asked.filter { it.startsWith("android.permission.health.") })
    }
}
