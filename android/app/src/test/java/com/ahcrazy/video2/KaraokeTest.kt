package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.Karaoke
import org.junit.Assert.assertEquals
import org.junit.Test

class KaraokeTest {
    @Test fun firstWordLightsAtTheStart() = assertEquals(1, Karaoke.litWords("one two three", 10.0, 13.0, 10.0))

    @Test fun allWordsAreLitAtTheEnd() = assertEquals(3, Karaoke.litWords("one two three", 10.0, 13.0, 13.0))

    @Test fun longerWordsTakeMoreTime() {
        // "a" is 2/ (2+7+2) of the time; halfway the long middle word has started but not the last one.
        assertEquals(2, Karaoke.litWords("a abcdefg b", 0.0, 11.0, 5.0))
    }

    @Test fun emptyTextHasNothingLit() = assertEquals(0, Karaoke.litWords("", 0.0, 1.0, 0.5))
}
