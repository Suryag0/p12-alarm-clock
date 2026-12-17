package com.riyadm.wakenudge.missions

/** When a chain of missions is finished. Pure, so it is tested on the JVM. */
object MissionChain {
    /**
     * Whether [completed] of [total] missions finish the chain. A chain of none is never finished: nothing was asked for,
     * so nothing was done, and calling that "all done" would end a ring for free.
     */
    fun finished(completed: Int, total: Int): Boolean = total > 0 && completed >= total
}
