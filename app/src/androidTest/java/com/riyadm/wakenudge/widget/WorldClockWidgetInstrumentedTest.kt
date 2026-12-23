package com.riyadm.wakenudge.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.TimeFormat
import com.riyadm.wakenudge.domain.model.WorldClockCity
import com.riyadm.wakenudge.domain.repository.WorldClockRepository
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The world clock widget's real layouts, inflated the way a launcher does it, and its "Which clock?" screen. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class WorldClockWidgetInstrumentedTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @Inject lateinit var choices: WorldClockChoices
    @Inject lateinit var worldClocks: WorldClockRepository

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /** No widget of any launcher has such an id. */
    private val widgetId = Int.MAX_VALUE - 7

    @Before fun setUp() {
        hilt.inject()
        choices.remove(listOf(widgetId))
    }

    @After fun tearDown() = choices.remove(listOf(widgetId))

    private fun face(zone: String, label: String) = WorldClocks.face(zone, label, java.time.ZonedDateTime.now())

    private fun scaled(fontScale: Float): Context =
        context.createConfigurationContext(Configuration(context.resources.configuration).also { it.fontScale = fontScale })

    /** Draws [face] and lays it out in [size]. */
    private fun inflate(context: Context, face: WorldClockFace, format: TimeFormat, shape: WorldClockLayout.Shape, size: DpSize): View {
        val views = WorldClockPainter(context, format, dynamicColor = true, locale = Locale.US).draw(face, shape, size)
        lateinit var root: View
        instrumentation.runOnMainSync {
            val parent = FrameLayout(context)
            root = views.apply(context, parent)
            parent.addView(root)
            val density = context.resources.displayMetrics.density
            val width = (size.width.value * density).toInt()
            val height = (size.height.value * density).toInt()
            parent.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            parent.layout(0, 0, width, height)
        }
        return root
    }

    @Test fun everyClockOnTheCardTicksInTheCitysZone() {
        val root = inflate(context, face("Asia/Kathmandu", "Kathmandu"), TimeFormat.H24, WorldClockLayout.Shape.TALL, DpSize(130.dp, 220.dp))
        for (id in listOf(R.id.widget_world_date, R.id.widget_world_hours, R.id.widget_world_minutes)) {
            assertEquals("Asia/Kathmandu", root.findViewById<TextClock>(id).timeZone)
        }
        assertEquals("Kathmandu", root.findViewById<TextView>(R.id.widget_world_city).text.toString())
    }

    @Test fun theTimeShownIsTheCitysTimeInTheAppsClockStyle() {
        fun shown(format: TimeFormat) =
            inflate(context, face("Asia/Kathmandu", "Kathmandu"), format, WorldClockLayout.Shape.WIDE, DpSize(280.dp, 60.dp))
                .findViewById<TextClock>(R.id.widget_world_time).text.toString()

        fun expected(pattern: String) = DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.of("Asia/Kathmandu"))
        // The minute may turn between drawing and looking.
        val before = Instant.now()
        val full = shown(TimeFormat.H24)
        val twelve = shown(TimeFormat.H12)
        val after = Instant.now()
        assertTrue(full, full in listOf(before, after).map { expected("HH:mm").format(it) })
        assertTrue(twelve, twelve.substringBefore(' ') in listOf(before, after).map { expected("h:mm").format(it) })
        assertTrue("AM/PM is shown on a 12-hour clock: $twelve", twelve.length > twelve.substringBefore(' ').length + 1)
    }

    @Test fun nothingIsCutOffAtTheLargestFont() {
        val sizes = mapOf(
            WorldClockLayout.Shape.TALL to listOf(DpSize(90.dp, 160.dp), DpSize(130.dp, 220.dp), DpSize(300.dp, 400.dp)),
            WorldClockLayout.Shape.WIDE to listOf(DpSize(180.dp, 40.dp), DpSize(280.dp, 60.dp), DpSize(320.dp, 180.dp)),
            WorldClockLayout.Shape.COMPACT to listOf(DpSize(90.dp, 40.dp), DpSize(160.dp, 90.dp)),
        )
        val face = face("Asia/Kathmandu", "Kathmandu")
        for (scale in listOf(1f, 2f)) for ((shape, all) in sizes) for (size in all) for (format in listOf(TimeFormat.H12, TimeFormat.H24)) {
            val root = inflate(scaled(scale), face, format, shape, size)
            for (id in listOf(R.id.widget_world_hours, R.id.widget_world_minutes, R.id.widget_world_time, R.id.widget_world_city)) {
                val view = root.findViewById<TextView>(id) ?: continue
                val where = "${context.resources.getResourceEntryName(id)} $shape $size x$scale $format"
                val layout = view.layout
                assertNotNull(where, layout)
                assertTrue("$where is too high: ${layout.height} in ${view.height}", layout.height <= view.height)
                assertTrue("$where is too wide", layout.getLineWidth(0) <= view.width + 1)
                assertTrue("$where reaches outside the card", view.top >= -1 && view.bottom <= (view.parent as View).height + 1)
            }
        }
    }

    // ---- "Which clock?" -----------------------------------------------------------------------------------------------

    private fun configure() = ActivityScenario.launchActivityForResult<WorldClockConfigActivity>(
        Intent(context, WorldClockConfigActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
    )

    private fun text(id: Int) = context.getString(id)

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun goingBackCancelsAndStoresNothing() {
        configure().use { scenario ->
            waitFor(text(R.string.widget_world_pick_title))
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
        assertNull(choices.get(widgetId))
    }

    @Test fun aTapOnOneOfTheAppsClocksChoosesIt() {
        runBlocking { worldClocks.replaceAll(listOf(WorldClockCity("Asia/Tokyo", "Kenji"), WorldClockCity("Europe/Paris", "Paris", 1))) }
        configure().use { scenario ->
            waitFor("Kenji")
            compose.onNodeWithText("Kenji").performClick()
            val result = scenario.result
            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals(widgetId, result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        }
        assertEquals(WorldClockChoice.City("Asia/Tokyo", "Kenji"), choices.get(widgetId))
        configure().use {
            waitFor("Kenji")
            compose.onNodeWithText("Kenji").assertIsSelected()
        }
    }

    @Test fun anotherCityIsForThisWidgetOnly() {
        runBlocking { worldClocks.replaceAll(emptyList()) }
        configure().use { scenario ->
            waitFor(text(R.string.widget_world_pick_first))
            compose.onNodeWithText(text(R.string.widget_world_pick_first)).performClick()
            waitFor("Tokyo")
            compose.onNodeWithText("Tokyo").performClick()
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
        }
        assertEquals(WorldClockChoice.City("Asia/Tokyo", "Tokyo"), choices.get(widgetId))
        assertTrue("the app's own list is untouched", runBlocking { worldClocks.getCities() }.isEmpty())
    }

    @Test fun withoutAWidgetIdItClosesAtOnce() {
        ActivityScenario.launchActivityForResult<WorldClockConfigActivity>(Intent(context, WorldClockConfigActivity::class.java)).use {
            assertEquals(Activity.RESULT_CANCELED, it.result.resultCode)
            assertEquals(Lifecycle.State.DESTROYED, it.state)
        }
    }
}
