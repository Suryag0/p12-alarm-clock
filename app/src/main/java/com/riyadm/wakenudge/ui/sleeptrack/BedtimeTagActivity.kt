package com.riyadm.wakenudge.ui.sleeptrack

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.riyadm.wakenudge.MainActivity
import com.riyadm.wakenudge.domain.sleep.BedtimeTagFormat
import com.riyadm.wakenudge.engine.RingSessionStore
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagInbox
import com.riyadm.wakenudge.engine.sleeptrack.BedtimeTagStore
import com.riyadm.wakenudge.engine.sleeptrack.tagRecords
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Where Android sends a touched bedtime tag. It shows nothing: it checks the token and hands over to Track my sleep, which
 * decides what happens ([com.riyadm.wakenudge.domain.sleep.BedtimeTagPolicy]). Exported, so any app can start it with
 * anything; without this phone's token all that does is open that screen, as opening the app would.
 *
 * While an alarm is on it ends without opening anything, so the ring screen is not covered.
 */
@AndroidEntryPoint
class BedtimeTagActivity : ComponentActivity() {
    @Inject lateinit var rings: RingSessionStore
    @Inject lateinit var store: BedtimeTagStore
    @Inject lateinit var inbox: BedtimeTagInbox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && rings.current == null && !rings.isUiVisible.value) handOver()
        // Always here: a window without a display must be finished before it resumes.
        finish()
    }

    private fun handOver() {
        val onTag = BedtimeTagFormat(packageName).tokenIn(intent.tagRecords())
        inbox.post(tokenMatches = store.token.value?.matches(onTag) == true)
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW_SLEEP_TRACKING)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        }
    }
}
