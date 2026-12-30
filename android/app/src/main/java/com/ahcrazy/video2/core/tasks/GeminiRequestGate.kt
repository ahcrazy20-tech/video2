package com.ahcrazy.video2.core.tasks

/** Shared admission for actual Gemini HTTP requests across all text, transcription and dub sessions.
 * Project peers come from the usage ledger (slot labels only, not credentials). Limits are device-side
 * concurrency and minimum spacing, not a claim about the provider's quota.
 */
internal class GeminiRequestGate(
    private val capacity: Int = 16,
    private val voiceCapacity: Int = 12,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    init { require(capacity > 0 && voiceCapacity in 1..capacity) }
    internal class Ticket(val peers: Set<String>, val model: String, val voice: Boolean)
    private val active = mutableSetOf<Ticket>()
    private val next = mutableMapOf<Pair<String, String>, Long>()

    @Synchronized fun tryEnter(peers: Set<String>, model: String, voice: Boolean, spacingMs: Long): Ticket? {
        val time = now()
        next.entries.removeAll { it.value <= time }
        if (active.size >= capacity || (voice && active.count { it.voice } >= voiceCapacity)) return null
        if (active.any { it.model == model && it.peers.any(peers::contains) }) return null
        if (peers.any { (next[it to model] ?: Long.MIN_VALUE) > time }) return null
        val ticket = Ticket(peers.toSet(), model, voice)
        active += ticket
        ticket.peers.forEach { next[it to model] = time + spacingMs.coerceAtLeast(0) }
        return ticket
    }

    /** Cool a shared lane after an explicit short rate limit, before opening it to a different session. */
    @Synchronized fun leave(ticket: Ticket, coolMs: Long = 0) {
        if (!active.remove(ticket)) return
        if (coolMs > 0) {
            val until = now() + coolMs.coerceAtMost(180_000L)
            ticket.peers.forEach { peer ->
                val key = peer to ticket.model
                next[key] = maxOf(next[key] ?: Long.MIN_VALUE, until)
            }
        }
    }
}

internal object GeminiRequests {
    val shared = GeminiRequestGate()
}
