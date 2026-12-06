package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.DUB_STALE_MS
import com.ahcrazy.video2.data.dubbing.DubRunState
import com.ahcrazy.video2.data.dubbing.WatchdogAction
import com.ahcrazy.video2.data.dubbing.watchdogAction
import org.junit.Assert.assertEquals
import org.junit.Test

class DubWatchdogTest {
    private val now = 10_000_000L
    private val stale = now - DUB_STALE_MS - 1
    private val fresh = now - 1_000

    @Test fun aliveDubJustRearms() = assertEquals(WatchdogAction.REARM, watchdogAction(true, DubRunState.RUNNING, 0, stale, now))

    @Test fun cutOffDubIsReported() = assertEquals(WatchdogAction.NOTIFY, watchdogAction(false, DubRunState.RUNNING, 0, stale, now))

    @Test fun recentlyWrittenStateIsLeftAlone() = assertEquals(WatchdogAction.NOTHING, watchdogAction(false, DubRunState.RUNNING, 0, fresh, now))

    @Test fun waitingForTheQuotaIsTheRemindersJob() {
        assertEquals(WatchdogAction.NOTHING, watchdogAction(false, DubRunState.WAITING, now + 3_600_000, stale, now))
        assertEquals(WatchdogAction.NOTIFY, watchdogAction(false, DubRunState.WAITING, now - 1, stale, now))
    }

    @Test fun finishedOrStoppedDubsAreIgnored() {
        assertEquals(WatchdogAction.NOTHING, watchdogAction(false, DubRunState.DONE, 0, stale, now))
        assertEquals(WatchdogAction.NOTHING, watchdogAction(false, DubRunState.PAUSED, 0, stale, now))
        assertEquals(WatchdogAction.NOTHING, watchdogAction(false, null, 0, 0, now))
    }
}
