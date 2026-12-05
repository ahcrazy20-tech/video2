package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.Pronunciation
import com.ahcrazy.video2.core.util.GlossaryEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class PronunciationTest {
    private val list = listOf(GlossaryEntry("Hogwarts", "هوجوورتس"), GlossaryEntry("York", "يورك"), GlossaryEntry("New York", "نيو يورك"))

    @Test fun replacesWholeWordsIgnoringCase() {
        assertEquals("رايح هوجوورتس بكرة", Pronunciation.applyTo("رايح hogwarts بكرة", list))
    }

    @Test fun doesNotTouchInsideOtherWords() {
        assertEquals("Yorkshire", Pronunciation.applyTo("Yorkshire", list))
    }

    @Test fun longerTermWins() {
        assertEquals("في نيو يورك", Pronunciation.applyTo("في New York", list))
    }

    @Test fun loadedListAppliesAndEmptyListChangesNothing() {
        Pronunciation.load("Bob = بوب")
        assertEquals("يا بوب!", Pronunciation.apply("يا Bob!"))
        Pronunciation.load("")
        assertEquals("يا Bob!", Pronunciation.apply("يا Bob!"))
    }
}
