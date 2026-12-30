package com.ahcrazy.video2

import com.ahcrazy.video2.core.tasks.TaskQueue
import com.ahcrazy.video2.core.tasks.GeminiRequestGate
import com.ahcrazy.video2.data.sameCloudRequest
import com.ahcrazy.video2.core.model.TranslationJob
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TaskQueueTest {
    @Test fun foregroundIsPreferredButBackgroundCannotStarve() = runBlocking {
        val queue = TaskQueue(1)
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { queue.run("initial") { release.await() } }
        val auto = launch(start = CoroutineStart.UNDISPATCHED) { queue.run("auto", true) { order += "auto" } }
        val users = (1..5).map { n ->
            launch(start = CoroutineStart.UNDISPATCHED) { queue.run("u$n") { order += "u$n" } }
        }
        assertEquals(6, queue.waiting.value.size)
        release.complete(Unit)
        (users + auto + first).joinAll()
        assertEquals(listOf("u1", "u2", "u3", "auto", "u4", "u5"), order)
        assertTrue(queue.waiting.value.isEmpty())
    }

    @Test fun capacityCancellationFailureAndDuplicateDoNotLeakSlots() = runBlocking {
        val queue = TaskQueue(2)
        val hold = CompletableDeferred<Unit>()
        val running = (1..2).map { n -> launch(start = CoroutineStart.UNDISPATCHED) {
            queue.run("r$n") { hold.await() }
        } }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { queue.run("cancel") { fail("cancelled wait entered") } }
        assertEquals(listOf("cancel"), queue.waiting.value)
        cancelled.cancelAndJoin()
        assertTrue(queue.waiting.value.isEmpty())
        try {
            queue.run("r1") { fail("duplicate entered") }
            fail("duplicate accepted")
        } catch (_: IllegalStateException) { }
        val next = async(start = CoroutineStart.UNDISPATCHED) { queue.run("next") { "ran" } }
        running[0].cancelAndJoin()
        assertEquals("ran", withTimeout(2_000) { next.await() })
        hold.complete(Unit); running.joinAll()
        try { queue.run("failure") { throw IllegalArgumentException("test") } } catch (_: IllegalArgumentException) { }
        assertEquals(42, queue.run("failure") { 42 })
    }

    @Test fun sharedGateReservesTextCapacityAndPacesProjectPeers() {
        var clock = 1_000L
        val gate = GeminiRequestGate(3, 2) { clock }
        val first = gate.tryEnter(setOf("k1", "k2"), "model", true, 5_000)!!
        assertNull(gate.tryEnter(setOf("k2"), "model", false, 5_000))
        val second = gate.tryEnter(setOf("k3"), "model", true, 5_000)!!
        assertNull(gate.tryEnter(setOf("k4"), "model", true, 5_000))
        val text = gate.tryEnter(setOf("k4"), "model", false, 5_000)!!
        assertNull(gate.tryEnter(setOf("k5"), "model", false, 5_000))
        gate.leave(first, coolMs = 60_000)
        gate.leave(second); gate.leave(text)
        clock += 5_000
        assertNull(gate.tryEnter(setOf("k2"), "model", false, 0))
        val otherModel = gate.tryEnter(setOf("k2"), "different", false, 0)!!
        gate.leave(otherModel)
        clock += 55_000
        assertNotNull(gate.tryEnter(setOf("k1", "k2"), "model", false, 0))
    }

    @Test fun differentTranslationSettingsAreNotDuplicates() {
        val job = TranslationJob("a", "video", "Title")
        assertTrue(job.sameCloudRequest(job.copy(id = "b")))
        assertFalse(job.sameCloudRequest(job.copy(targetLang = "fr")))
        assertFalse(job.sameCloudRequest(job.copy(arabicStyle = "egyptian")))
        assertFalse(job.sameCloudRequest(job.copy(sttProvider = "local")))
    }
}
