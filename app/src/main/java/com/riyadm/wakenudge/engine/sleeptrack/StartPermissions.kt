package com.riyadm.wakenudge.engine.sleeptrack

import android.Manifest
import android.os.Build

/** What to ask for before a night can start, for the Start button and the bedtime tag alike. */
object StartPermissions {
    fun missing(sdk: Int, recordSnoring: Boolean, granted: (String) -> Boolean): List<String> = buildList {
        // The health service type needs the physical-activity permission from Android 14.
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (recordSnoring) add(Manifest.permission.RECORD_AUDIO)
        // Optional: without it the tracking notification (with its microphone notice and I'm up) is hidden.
        if (sdk >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.filterNot(granted)
}
