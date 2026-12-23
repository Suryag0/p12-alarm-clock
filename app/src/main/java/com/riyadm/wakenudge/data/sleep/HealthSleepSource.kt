package com.riyadm.wakenudge.data.sleep

import com.riyadm.wakenudge.domain.sleep.HealthSession

enum class HealthAvailability {
    /** This phone has no Health Connect that this app could use. */
    UNAVAILABLE,
    /** It is there, but too old. */
    UPDATE_NEEDED,
    AVAILABLE,
}

data class HealthPage(val sessions: List<HealthSession>, val nextPage: String?)

/**
 * Sleep other apps wrote to Health Connect, read-only. The one implementation that touches Health Connect is
 * [HealthConnectSource]; everything above this interface runs in unit tests with a fake.
 */
interface HealthSleepSource {
    /** This app's own package, whose records are never read back. */
    val ownPackage: String

    fun availability(): HealthAvailability

    /** Whether the user lets this app read sleep right now. */
    suspend fun canRead(): Boolean

    /** One page of the sessions that start in [fromMs, toMs); [page] is null for the first one. */
    suspend fun read(fromMs: Long, toMs: Long, page: String?): HealthPage

    /** The name of the app that wrote a session, or null when Android does not show it to this app. */
    fun appLabel(packageName: String): String?
}
