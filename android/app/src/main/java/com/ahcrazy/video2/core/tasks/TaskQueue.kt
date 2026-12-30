package com.ahcrazy.video2.core.tasks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A bounded, cancellation-safe in-process queue. Never interrupts active work or holds a lock across suspension.
 * User tasks go first, but after three user admissions an older waiting background task gets a turn.
 */
internal class TaskQueue(private val capacity: Int) {
    init { require(capacity > 0) }
    private class Entry(val id: String, val background: Boolean, val ready: CompletableDeferred<Unit> = CompletableDeferred())
    private val active = linkedSetOf<Entry>()
    private val pending = mutableListOf<Entry>()
    private var userStreak = 0
    private val _waiting = MutableStateFlow<List<String>>(emptyList())
    val waiting = _waiting.asStateFlow()

    private fun dispatch(): List<Entry> {
        val admitted = mutableListOf<Entry>()
        while (active.size < capacity && pending.isNotEmpty()) {
            val user = pending.indexOfFirst { !it.background }
            val auto = pending.indexOfFirst { it.background }
            val index = if (user >= 0 && (auto < 0 || userStreak < 3)) user else auto
            val next = pending.removeAt(index)
            userStreak = if (next.background || auto < 0) 0 else userStreak + 1
            active += next
            admitted += next
        }
        _waiting.value = pending.map { it.id }
        return admitted
    }

    suspend fun <T> run(id: String, background: Boolean = false, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val entry = Entry(id, background)
        try {
            synchronized(this) {
                check((active.asSequence() + pending.asSequence()).none { it.id == id }) { "Task already queued: $id" }
                pending += entry
                dispatch()
            }.forEach { it.ready.complete(Unit) }
            entry.ready.await()
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            synchronized(this) {
                pending.remove(entry)
                active.remove(entry)
                dispatch()
            }.forEach { it.ready.complete(Unit) }
        }
    }
}
