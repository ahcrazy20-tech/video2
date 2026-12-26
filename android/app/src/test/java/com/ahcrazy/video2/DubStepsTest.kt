package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.DubRenderReport
import com.ahcrazy.video2.data.dubbing.DubSteps
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The dubbing sheet and the headless dub (night queue, autopilot, upgrade) were two copies of one flow, and one of them drifted
 * (the night dub spoke the unreworded translation). They now share [DubSteps]; these tests pin the shared render/repair step and
 * fail if a second copy of a shared step appears in the app again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DubStepsTest {
    private fun report(unspoken: List<Int> = emptyList()) = DubRenderReport(fittedInGap = 0, skipped = emptyList(), unspoken = unspoken)

    @Test fun aCompleteRenderIsNotRepeated() = runBlocking<Unit> {
        var renders = 0
        val out = DubSteps.renderWithRepair(repair = true, waitMs = 1) { renders++; report() }
        assertEquals(1, renders)
        assertTrue(out.unspoken.isEmpty())
    }

    @Test fun unspokenLinesGetOneMorePassAndItsReportWins() = runBlocking<Unit> {
        var renders = 0
        var told = -1
        val out = DubSteps.renderWithRepair(repair = true, onWaiting = { told = it }, waitMs = 1) {
            renders++
            if (renders == 1) report(listOf(3, 7)) else report(listOf(7))
        }
        assertEquals(2, renders)
        assertEquals(2, told)
        assertEquals(listOf(7), out.unspoken)
    }

    @Test fun aFailedSecondPassKeepsTheFirstReport() = runBlocking<Unit> {
        var renders = 0
        val out = DubSteps.renderWithRepair(repair = true, waitMs = 1) {
            renders++
            if (renders == 1) report(listOf(3)) else throw IllegalStateException("network")
        }
        assertEquals(listOf(3), out.unspoken)
    }

    @Test fun noRepairPassWhenTheDubIsNotAGeminiOne() = runBlocking<Unit> {
        var renders = 0
        DubSteps.renderWithRepair(repair = false, waitMs = 1) { renders++; report(listOf(1)) }
        assertEquals(1, renders)
    }

    /** Each shared step may be called from the sheet and the headless dub, but written out only once. */
    @Test fun theSharedStepsHaveOneImplementation() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val sources = root.walkTopDown().filter { it.extension == "kt" }.map { it.name to it.readText() }.toList()
        fun usedIn(token: String) = sources.filter { token in it.second }.map { it.first }
        assertEquals(listOf("DubSteps.kt"), usedIn("DubScriptPass.apply("))
        assertEquals(listOf("DubSteps.kt"), usedIn(".prefetchSpeech("))
        assertTrue(usedIn("DubSteps.wording(").containsAll(listOf("DubbingSheet.kt", "HeadlessDub.kt")))
        assertTrue(usedIn("DubSteps.prefetch(").containsAll(listOf("DubbingSheet.kt", "HeadlessDub.kt")))
        assertTrue(usedIn("DubSteps.renderWithRepair(").containsAll(listOf("DubbingSheet.kt", "HeadlessDub.kt")))
    }

    /** The sheet runs the dub on the main thread; listing, cutting and saving the voices there stalled the screen between frames. */
    @Test fun theVoicePrefetchHopsOffTheMainThreadAndNeverReadsAudioToCheckForIt() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val dir = File(root, "com/ahcrazy/video2/data/dubbing")
        assertTrue("withContext(Dispatchers.IO) { prefetchLanes(" in File(dir, "DubSteps.kt").readText())
        val session = File(dir, "GeminiDubSession.kt").readText()
        val listing = session.substringAfter("internal suspend fun prefetchSpeech(").substringBefore("val batched")
        assertTrue("store.has(take)" in listing)
        assertTrue("takeOrNull" !in listing)
    }
}
