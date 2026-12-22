package com.ahcrazy.video2.core

import com.ahcrazy.video2.core.util.NextEpisode
import org.junit.Assert.assertTrue
import org.junit.Test

class NextEpisodeTest {
    @Test fun numbersAreComparedAsNumbers() {
        assertTrue(NextEpisode.compareTitles("Show episode 2", "Show episode 10") < 0)
        assertTrue(NextEpisode.compareTitles("Show episode 09", "Show episode 10") < 0)
        assertTrue(NextEpisode.compareTitles("B", "a") > 0)
    }
}
