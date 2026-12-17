package com.riyadm.wakenudge.ui.ring

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.domain.model.MissionConfig
import com.riyadm.wakenudge.domain.model.MissionType
import com.riyadm.wakenudge.domain.model.SnoozeSettings
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import org.junit.Assert.assertEquals
import org.junit.Test

/** The ring screen never shows a chain of missions that the ring in front of it does not have. */
class RingModeTest {
    private val math = listOf(MissionConfig(MissionType.MATH))
    private val strict = AntiOversleepSettings(emergencyStopEnabled = false, wayOutCount = 10)

    private fun session(alarm: Alarm = Alarm(id = 1), kind: RingKind = RingKind.PRIMARY, phase: RingPhase = RingPhase.RINGING, snoozeCount: Int = 0, resumes: Int = 0) =
        RingSession(alarm, kind, phase, eventId = 5, scheduledAt = 0, startedAt = 0, snoozeCount = snoozeCount, resumes = resumes, timerId = if (kind == RingKind.TIMER) 2 else 0)

    @Test fun `the alarm itself is always shown as asked`() {
        for (s in listOf(session(), session(Alarm(id = 1, missions = math)), session(kind = RingKind.TIMER), session(phase = RingPhase.SUNRISE))) {
            assertEquals(RingMode.Home, RingMode.shown(RingMode.Home, s))
        }
    }

    @Test fun `the missions to dismiss are shown only for a ring that has some`() {
        assertEquals(RingMode.DismissMissions, RingMode.shown(RingMode.DismissMissions, session(Alarm(id = 1, missions = math))))
        assertEquals("a plain alarm", RingMode.Home, RingMode.shown(RingMode.DismissMissions, session()))
        assertEquals("a timer", RingMode.Home, RingMode.shown(RingMode.DismissMissions, session(Alarm(id = -1001, missions = math), kind = RingKind.TIMER)))
        assertEquals("only missions to snooze", RingMode.Home, RingMode.shown(RingMode.DismissMissions, session(Alarm(id = 1, snoozeMissions = math))))
        assertEquals("the silent sunrise", RingMode.Home, RingMode.shown(RingMode.DismissMissions, session(Alarm(id = 1, missions = math), phase = RingPhase.SUNRISE)))
    }

    @Test fun `the missions to snooze are shown only for a ring that has some and can still be snoozed`() {
        val alarm = Alarm(id = 1, snoozeMissions = math, snooze = SnoozeSettings(maxCount = 2))
        assertEquals(RingMode.SnoozeMissions, RingMode.shown(RingMode.SnoozeMissions, session(alarm)))
        assertEquals("a plain alarm", RingMode.Home, RingMode.shown(RingMode.SnoozeMissions, session()))
        assertEquals("only missions to dismiss", RingMode.Home, RingMode.shown(RingMode.SnoozeMissions, session(Alarm(id = 1, missions = math))))
        assertEquals("snoozes used up", RingMode.Home, RingMode.shown(RingMode.SnoozeMissions, session(alarm, snoozeCount = 2)))
        assertEquals("back after a restart", RingMode.Home, RingMode.shown(RingMode.SnoozeMissions, session(alarm, resumes = 1)))
        assertEquals("a timer", RingMode.Home, RingMode.shown(RingMode.SnoozeMissions, session(alarm.copy(id = -1001), kind = RingKind.TIMER)))
    }

    @Test fun `the way-out chain is shown only for a ring whose way out is a chain`() {
        val chain = Alarm(id = 1, missions = math, antiOversleep = strict)
        assertEquals(RingMode.WayOut, RingMode.shown(RingMode.WayOut, session(chain)))
        assertEquals("a way out by holding", RingMode.Home, RingMode.shown(RingMode.WayOut, session(Alarm(id = 1, missions = math))))
        assertEquals("no mission, so no way out", RingMode.Home, RingMode.shown(RingMode.WayOut, session(Alarm(id = 1, antiOversleep = strict))))
        assertEquals("the way out removed", RingMode.Home, RingMode.shown(RingMode.WayOut, session(chain.copy(antiOversleep = strict.copy(wayOutRemoved = true)))))
        assertEquals("a timer", RingMode.Home, RingMode.shown(RingMode.WayOut, session(chain.copy(id = -1001), kind = RingKind.TIMER)))
    }
}
