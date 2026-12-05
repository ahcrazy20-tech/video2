package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.isSungOrSoundCaption
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SungLineSkipTest {
    @Test fun sungLinesAreSkipped() {
        assertTrue(isSungOrSoundCaption("♪ Happy birthday to you"))
        assertTrue(isSungOrSoundCaption("لا لا لا ♪"))
        assertTrue(isSungOrSoundCaption("<i>♪ music ♪</i>"))
    }

    @Test fun soundCaptionsAreSkipped() {
        assertTrue(isSungOrSoundCaption("[music]"))
        assertTrue(isSungOrSoundCaption("[door slams]"))
    }

    @Test fun speechAndKnownReactionsAreKept() {
        assertFalse(isSungOrSoundCaption("إزيك يا أحمد؟"))
        assertFalse(isSungOrSoundCaption("[ضحك]"))
        assertFalse(isSungOrSoundCaption("He said [hello] to me"))
        assertFalse(isSungOrSoundCaption(""))
    }
}
