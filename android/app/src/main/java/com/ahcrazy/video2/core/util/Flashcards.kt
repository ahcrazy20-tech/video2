package com.ahcrazy.video2.core.util

/** A line from a video saved for review: what was said, what it means, and when it is due again. */
data class Flashcard(
    val id: String, val front: String, val back: String, val source: String,
    val box: Int = 0, val dueMs: Long = 0L,
)

/**
 * Leitner boxes: a right answer moves the card one box up (it comes back later), a wrong one sends it to box 0 (today).
 * Pure functions so the schedule can be tested without a phone.
 */
object Flashcards {
    private const val DAY = 24L * 60 * 60 * 1000
    private val intervalsDays = longArrayOf(0, 1, 2, 4, 8, 16, 32)
    const val MAX_BOX = 6
    const val MAX_CARDS = 500

    fun idFor(front: String, back: String): String = (front.trim().lowercase() + "\u0000" + back.trim().lowercase()).hashCode().toString(16)

    /** Adds a card unless the same line is already there; the oldest cards go first above [MAX_CARDS]. */
    fun add(cards: List<Flashcard>, front: String, back: String, source: String): List<Flashcard> {
        val f = front.trim()
        val b = back.trim()
        if (f.isEmpty() || b.isEmpty()) return cards
        val id = idFor(f, b)
        if (cards.any { it.id == id }) return cards
        return (cards + Flashcard(id, f.take(300), b.take(300), source.take(80))).takeLast(MAX_CARDS)
    }

    fun answer(card: Flashcard, correct: Boolean, nowMs: Long): Flashcard {
        val box = if (correct) (card.box + 1).coerceAtMost(MAX_BOX) else 0
        return card.copy(box = box, dueMs = nowMs + intervalsDays[box] * DAY)
    }

    /** Cards due now, the ones waiting longest first. */
    fun due(cards: List<Flashcard>, nowMs: Long): List<Flashcard> = cards.filter { it.dueMs <= nowMs }.sortedBy { it.dueMs }
}
