package com.riyadm.wakenudge.widget

import com.riyadm.wakenudge.domain.model.WorldClockCity
import com.riyadm.wakenudge.engine.MapPrefs
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldClockChoicesTest {
    private val prefs = MapPrefs()
    private val choices = WorldClockChoices { prefs }
    private val tokyo = WorldClockChoice.City("Asia/Tokyo", "Tokyo")

    @Test fun `each widget has its own choice, also after a restart`() {
        choices.set(1, tokyo)
        choices.set(2, WorldClockChoice.All)
        val again = WorldClockChoices { prefs }
        assertEquals(tokyo, again.get(1))
        assertEquals(WorldClockChoice.All, again.get(2))
        assertNull(again.get(3))
    }

    @Test fun `a new choice replaces the old one`() {
        choices.set(1, tokyo)
        choices.set(1, WorldClockChoice.All)
        assertEquals(WorldClockChoice.All, choices.get(1))
    }

    @Test fun `removing a widget forgets its choice and no other`() {
        choices.set(1, tokyo)
        choices.set(12, tokyo)
        choices.remove(listOf(1))
        assertNull(choices.get(1))
        assertEquals(tokyo, choices.get(12))
    }

    @Test fun `with the last widget everything goes`() {
        choices.set(1, tokyo)
        choices.rememberZones(setOf(ZoneId.of("Asia/Tokyo")))
        choices.clear()
        assertNull(choices.get(1))
        assertTrue(choices.lastZones().isEmpty())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun `something unreadable is no choice, not a crash`() {
        for (text in listOf("", "nonsense", "{}", """{"type":"other"}""", """{"type":"city"}""")) {
            prefs.edit().putString("widget_1", text).apply()
            assertNull(text, choices.get(1))
        }
    }

    @Test fun `a new name in the app is kept after the clock is deleted there`() {
        choices.set(1, tokyo)
        choices.followNames(1, listOf(WorldClockCity("Asia/Tokyo", "Kenji")))
        choices.followNames(1, emptyList())
        assertEquals(WorldClockChoice.City("Asia/Tokyo", "Kenji"), choices.get(1))
    }

    @Test fun `following names leaves the other choices alone`() {
        choices.set(1, WorldClockChoice.All)
        val cities = listOf(WorldClockCity("Asia/Tokyo", "Kenji"))
        choices.followNames(1, cities)
        choices.followNames(2, cities)
        assertEquals(WorldClockChoice.All, choices.get(1))
        assertNull(choices.get(2))
    }

    @Test fun `the zones on show are remembered, unknown ones dropped`() {
        assertTrue(choices.lastZones().isEmpty())
        val zones = setOf(ZoneId.of("Asia/Kathmandu"), ZoneId.of("America/New_York"))
        choices.rememberZones(zones)
        assertEquals(zones, WorldClockChoices { prefs }.lastZones())
        prefs.edit().putString("zones", "Mars/Olympus Asia/Tokyo").apply()
        assertEquals(setOf(ZoneId.of("Asia/Tokyo")), choices.lastZones())
        choices.rememberZones(emptySet())
        assertTrue(choices.lastZones().isEmpty())
    }
}
