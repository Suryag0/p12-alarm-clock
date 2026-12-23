package com.riyadm.wakenudge.widget

import android.os.SystemClock
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.WorldClockCity
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.repository.WorldClockRepository
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every widget drawn by Glance itself from the app's own data, with and without the wallpaper's colours. When drawing
 * fails Glance shows "Can't show content" instead and only logs why: the alarm list did that for every user with an alarm
 * and wallpaper colours on, because its switches do not take such colours.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class WidgetsDrawInstrumentedTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var alarms: AlarmRepository
    @Inject lateinit var worldClocks: WorldClockRepository
    @Inject lateinit var settings: SettingsRepository

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var alarmId = 0L
    private var dynamicBefore = true
    private var citiesBefore = emptyList<WorldClockCity>()

    @Before fun setUp() = runBlocking {
        hilt.inject()
        dynamicBefore = settings.current().dynamicColor
        citiesBefore = worldClocks.getCities()
        alarmId = alarms.save(Alarm(hour = 3, minute = 33, label = LABEL, enabled = false))
        worldClocks.replaceAll(listOf(WorldClockCity("Asia/Tokyo", CITY)))
    }

    @After fun tearDown() = runBlocking {
        alarms.delete(alarmId)
        worldClocks.replaceAll(citiesBefore)
        settings.update { it.copy(dynamicColor = dynamicBefore) }
        Unit
    }

    /** Draws [widget] and lays it out, until [ready]. */
    private fun draw(widget: GlanceAppWidget, ready: (View) -> Boolean = { true }): View {
        val size = DpSize(320.dp, 420.dp)
        val views = runBlocking { widget.compose(context, size = size) }
        val density = context.resources.displayMetrics.density
        val width = MeasureSpec.makeMeasureSpec((size.width.value * density).toInt(), MeasureSpec.EXACTLY)
        val height = MeasureSpec.makeMeasureSpec((size.height.value * density).toInt(), MeasureSpec.EXACTLY)
        lateinit var root: View
        var done = false
        instrumentation.runOnMainSync { root = FrameLayout(context).also { it.addView(views.apply(context, it)) } }
        val end = SystemClock.elapsedRealtime() + 5_000
        while (!done && SystemClock.elapsedRealtime() < end) {
            instrumentation.runOnMainSync {
                all(root).forEach(View::requestLayout)
                root.measure(width, height)
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                done = ready(root)
            }
            if (!done) Thread.sleep(50)
        }
        return root
    }

    private fun all(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(view: View) = all(view).filterIsInstance<TextView>().map { it.text.toString() }

    private fun check(widget: () -> GlanceAppWidget, expected: String?) {
        for (dynamic in listOf(true, false)) {
            runBlocking { settings.update { it.copy(dynamicColor = dynamic) } }
            val root = draw(widget()) { v -> expected == null || texts(v).any { expected in it } }
            val name = "${widget().javaClass.simpleName}, wallpaper colours $dynamic: ${texts(root)}"
            assertFalse(name, texts(root).any { it == context.getString(androidx.glance.appwidget.R.string.glance_error_layout_text_v2) })
            assertTrue(name, texts(root).isNotEmpty())
            if (expected != null) assertTrue(name, texts(root).any { expected in it })
        }
    }

    @Test fun nextAlarm() = check({ NextAlarmWidget() }, expected = null)

    @Test fun clock() = check({ ClockWidget() }, expected = null)

    @Test fun worldClock() = check({ WorldClockWidget() }, expected = CITY)

    @Test fun alarmListWithAnAlarm() {
        // Glance draws the rows here too (a row it cannot draw fails the whole widget), but only a launcher puts them in the
        // list, so what can be seen is the list with its title.
        check({ AlarmListWidget() }, expected = context.getString(R.string.widget_list_title))
        assertTrue("the list, not the \"no alarms\" text", all(draw(AlarmListWidget())).any { it is AbsListView })
    }

    private companion object {
        const val LABEL = "Drawn on a widget"
        const val CITY = "Drawn city"
    }
}
