package com.riyadm.wakenudge.ui.ring

import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.policy.RingPolicy

/** What the ring screen shows: the alarm itself, or one of its chains of missions. */
internal enum class RingMode {
    Home,
    DismissMissions,
    SnoozeMissions,
    WayOut,
    ;

    companion object {
        /**
         * The mode the screen shows for [session] when it remembers [wanted]: a chain is shown only for a ring that has
         * it, and anything else falls back to the alarm itself, with its own slide, hold or missions. So a mode can never
         * be carried over to a ring it does not fit, and an empty chain is never on screen. Pure, so it is tested on the JVM.
         */
        fun shown(wanted: RingMode, session: RingSession): RingMode {
            val fits = session.phase == RingPhase.RINGING && when (wanted) {
                Home -> true
                DismissMissions -> session.hasMissions
                SnoozeMissions -> session.canSnooze && session.alarm.snoozeMissions.isNotEmpty()
                WayOut -> RingPolicy.wayOut(session) is com.riyadm.wakenudge.engine.policy.WayOut.Chain
            }
            return if (fits) wanted else Home
        }
    }
}
