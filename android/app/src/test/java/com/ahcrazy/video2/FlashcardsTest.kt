package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.Flashcards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashcardsTest {
    private val day = 24L * 60 * 60 * 1000

    @Test fun sameLineIsNotAddedTwiceAndBlankIsIgnored() {
        val one = Flashcards.add(emptyList(), "Hello there", "أهلاً", "Show")
        assertEquals(1, Flashcards.add(one, " hello there ", "أهلاً", "Show").size)
        assertEquals(1, Flashcards.add(one, "", "x", "Show").size)
    }

    @Test fun rightAnswerMovesUpAndWrongGoesBackToToday() {
        val card = Flashcards.add(emptyList(), "a", "b", "s").first()
        val up = Flashcards.answer(card, true, 1_000L)
        assertEquals(1, up.box)
        assertEquals(1_000L + day, up.dueMs)
        val up2 = Flashcards.answer(up, true, 1_000L)
        assertEquals(1_000L + 2 * day, up2.dueMs)
        val down = Flashcards.answer(up2, false, 5_000L)
        assertEquals(0, down.box)
        assertEquals(5_000L, down.dueMs)
    }

    @Test fun onlyDueCardsAreReturned() {
        val cards = Flashcards.add(Flashcards.add(emptyList(), "a", "b", "s"), "c", "d", "s")
        val later = Flashcards.answer(cards[0], true, 0L)
        val due = Flashcards.due(listOf(later, cards[1]), 100L)
        assertEquals(listOf(cards[1].id), due.map { it.id })
        assertTrue(Flashcards.due(listOf(later), 100L).isEmpty())
    }
}
