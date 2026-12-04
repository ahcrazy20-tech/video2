package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.LearnedEdits
import com.ahcrazy.video2.core.util.LearnedEditsStore
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LearnedEditsTest {
    @Test fun singleWordFixIsLearned() =
        assertEquals(LearnedEdits.Fix("باشا", "فندم"), LearnedEdits.diff("أهلا يا باشا، اتفضل", "أهلا يا فندم، اتفضل"))

    @Test fun punctuationAroundIsIgnored() =
        assertEquals(LearnedEdits.Fix("عربية", "سيارة"), LearnedEdits.diff("دي عربية.", "دي سيارة."))

    @Test fun rewritesAndNoChangesAreNotLearned() {
        assertNull(LearnedEdits.diff("a b c d e f", "x y z w q r"))
        assertNull(LearnedEdits.diff("نفس الكلام", "نفس الكلام"))
        assertNull(LearnedEdits.diff("", "حاجة"))
    }

    @Test fun storeKeepsNewestAndWritesNotes() {
        val f = File.createTempFile("learned", ".txt")
        try {
            val s = LearnedEditsStore(f, maxFixes = 2)
            assertEquals("", s.notes())
            s.learn(LearnedEdits.Fix("a", "b")); s.learn(LearnedEdits.Fix("c", "d")); s.learn(LearnedEdits.Fix("e", "f"))
            val notes = s.notes()
            assertFalse(notes.contains("\"a\""))
            assertTrue(notes.contains("\"c\" -> \"d\"") && notes.contains("\"e\" -> \"f\""))
        } finally { f.delete() }
    }
}
