package com.ahcrazy.video2

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.dubbing.DubFast
import com.ahcrazy.video2.data.dubbing.DubScriptPass
import com.ahcrazy.video2.data.dubbing.DubShorten
import com.ahcrazy.video2.data.dubbing.DubSource
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * The script pass (rewrite + meaning check) and the shortening pass had no test at all. They run here with a fake model and a
 * real cache folder: what is saved, what is asked again, what the log says when the models do not answer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DubWordingStepsTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    /** A model call that counts how often it was asked. */
    private class Model(private val reply: (String, String) -> String?) {
        var calls = 0
        suspend fun ask(system: String, user: String): String? { calls++; return reply(system, user) }
    }

    /** A model that never answers (all keys resting, no internet). */
    private val silent: (String, String) -> String? = { _, _ -> null }

    private fun sec(s: Double) = (s * DUB_SAMPLE_RATE).toLong()

    private fun plan(count: Int, slot: Double = 3.0, text: (Int) -> String) =
        DubPlan((0 until count).map { i -> DubLine(i + 1, sec(i * slot), sec(i * slot + slot - 0.2), text(i)) }, sec(count * slot))

    private fun source(plan: DubPlan): DubSource {
        val file = File(ctx.cacheDir, "wording-${UUID.randomUUID()}.srt").apply { writeText("x") }
        return DubSource(plan, "ar", true, file, file.length(), file.lastModified())
    }

    private val numbered = Regex("""^(\d+)\. (?:\[max (\d+)] )?(.*?)(?:   \(.*|   <<.*)?$""")

    /** Answers a rewrite request the way a model that did the job would: one word changed in every numbered line. */
    private fun rewriteAll(user: String): String = user.lines().mapNotNull { line ->
        val m = numbered.find(line) ?: return@mapNotNull null
        "${m.groupValues[1]}. ${m.groupValues[3].replace("مرحبا", "اهلا")}"
    }.joinToString("\n")

    /** Answers a shortening request: every line cut to its [max N] limit. */
    private fun cutAll(user: String): String = user.lines().mapNotNull { line ->
        val m = numbered.find(line) ?: return@mapNotNull null
        val max = m.groupValues[2].toIntOrNull() ?: m.groupValues[3].length
        "${m.groupValues[1]}. ${m.groupValues[3].take(max)}"
    }.joinToString("\n")

    private fun srt(count: Int, text: (Int) -> String) = (0 until count).joinToString("\n\n") { i ->
        "${i + 1}\n00:00:%02d,000 --> 00:00:%02d,500\n${text(i)}".format(i * 3, i * 3 + 2)
    }

    private suspend fun script(model: Model, id: String, src: DubSource, adapt: Boolean = true, check: Boolean = true,
                               track: File? = null, cacheOnly: Boolean = false): DubPlan =
        DubScriptPass.applyWith(ctx, { s, u -> model.ask(s, u) }, false, id, src, src.plan, track, adapt, check, cacheOnly)

    private suspend fun shorten(model: Model, id: String, src: DubSource): DubPlan =
        DubShorten.applyWith(ctx, { s, u -> model.ask(s, u) }, id, src, src.plan)

    // ---- script pass --------------------------------------------------------------------------------------------

    @Test fun rewrittenWordingIsSavedAndNeverAskedAgain() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(5) { "مرحبا يا صديقي رقم $it" })
        val first = Model { _, user -> rewriteAll(user) }
        val out = script(first, id, src)
        assertTrue(out.lines.all { it.text.startsWith("اهلا") })
        assertEquals(1, first.calls)
        // The next try (a resume, a night run) must speak exactly the same words without asking anybody.
        val second = Model(silent)
        assertEquals(out.lines.map { it.text }, script(second, id, src).lines.map { it.text })
        assertEquals(0, second.calls)
    }

    @Test fun batchesOfAHealthyModelAreAskedSideBySideAndAllSaved() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(200) { "مرحبا يا صديقي رقم $it" }) // five batches of 40
        val active = java.util.concurrent.atomic.AtomicInteger(); val peak = java.util.concurrent.atomic.AtomicInteger(); val calls = java.util.concurrent.atomic.AtomicInteger()
        val out = DubScriptPass.applyWith(ctx, { _, user ->
            calls.incrementAndGet()
            peak.updateAndGet { p -> maxOf(p, active.incrementAndGet()) }
            kotlinx.coroutines.delay(80)
            active.decrementAndGet()
            rewriteAll(user)
        }, false, id, src, src.plan, null, true, false)
        assertTrue(out.lines.all { it.text.startsWith("اهلا") })
        assertEquals(5, calls.get())
        // The first batch goes alone; once it was answered the next ones are asked together.
        assertTrue("peak ${peak.get()}", peak.get() >= 2)
        val second = Model(silent)
        assertEquals(out.lines.map { it.text }, script(second, id, src, check = false).lines.map { it.text })
        assertEquals(0, second.calls)
    }

    @Test fun aBatchTooBigForTheProvidersIsAskedAgainAsTwoHalves() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(40) { "مرحبا يا صديقي رقم $it" })
        // Like Groq's small minute budget: nothing answers a request with more than 20 lines.
        val model = Model { _, user -> if (user.lines().count { numbered.containsMatchIn(it) } > 20) null else rewriteAll(user) }
        val out = DubScriptPass.applyWith(ctx, { s, u -> model.ask(s, u) }, false, id, src, src.plan, null, adapt = true, check = false, tooBig = { true })
        assertEquals(3, model.calls) // the whole batch, then its two halves
        assertTrue(out.lines.all { it.text.startsWith("اهلا") })
    }

    @Test fun aBatchNobodyAnsweredForAnotherReasonIsNotSplit() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(40) { "مرحبا يا صديقي رقم $it" })
        val model = Model(silent)
        DubScriptPass.applyWith(ctx, { s, u -> model.ask(s, u) }, false, id, src, src.plan, null, adapt = true, check = false)
        assertEquals(1, model.calls)
    }

    @Test fun aBatchNobodyAnsweredIsNotSavedAsUnchanged() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(5) { "مرحبا يا صديقي رقم $it" })
        val dead = Model(silent)
        assertEquals(src.plan.lines.map { it.text }, script(dead, id, src).lines.map { it.text })
        val later = Model { _, user -> rewriteAll(user) }
        assertTrue(script(later, id, src).lines.all { it.text.startsWith("اهلا") })
        assertEquals(1, later.calls)
    }

    @Test fun twoUnansweredBatchesStopTheRunAndTheLogSaysSo() = runBlocking<Unit> {
        DiagLog.init(ctx); DiagLog.clear()
        val id = UUID.randomUUID().toString()
        val src = source(plan(100) { "مرحبا يا صديقي رقم $it" })
        val dead = Model(silent)
        script(dead, id, src)
        assertEquals(2, dead.calls) // 100 lines are 3 batches; the third is not even tried
        val log = DiagLog.recent(200)
        assertTrue(log, log.contains("100 of 100 lines not reworded this time"))
        assertTrue(log, log.contains("stopped asking"))
    }

    @Test fun aRewriteIsKeptWhenOnlyItsMeaningCheckGotNoAnswer() = runBlocking<Unit> {
        DiagLog.init(ctx); DiagLog.clear()
        val id = UUID.randomUUID().toString()
        val src = source(plan(3) { "مرحبا يا صديقي رقم $it" })
        val track = File(ctx.cacheDir, "orig-${UUID.randomUUID()}.srt").apply { writeText(srt(3) { "Hello my friend $it" }) }
        val model = Model { system, user -> if (system.startsWith("You are the script writer")) rewriteAll(user) else null }
        val out = script(model, id, src, track = track)
        assertTrue(out.lines.all { it.text.startsWith("اهلا") })
        assertTrue(DiagLog.recent(100), DiagLog.recent(100).contains("not meaning-checked"))
        // Saved: the next try does not ask for a second, different rewrite of lines that may already be spoken.
        val again = Model(silent)
        assertEquals(out.lines.map { it.text }, script(again, id, src, track = track).lines.map { it.text })
        assertEquals(0, again.calls)
    }

    @Test fun theMeaningCheckIsAskedOfTheJudgeModelAndTheRewriteOfTheWriter() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(3) { "مرحبا يا صديقي رقم $it" })
        val track = File(ctx.cacheDir, "orig-${UUID.randomUUID()}.srt").apply { writeText(srt(3) { "Hello my friend $it" }) }
        val writer = Model { _, user -> rewriteAll(user) }
        val judge = Model { _, user -> user.lines().filter { it.contains("SOURCE:") }.indices.joinToString("\n") { "${it + 1}. OK" } }
        val out = DubScriptPass.applyWith(ctx, { s, u -> writer.ask(s, u) }, false, id, src, src.plan, track, adapt = true, check = true,
            judgeModel = { s, u -> judge.ask(s, u) })
        assertTrue(out.lines.all { it.text.startsWith("اهلا") })
        assertEquals(1, writer.calls) // the rewrite only
        assertEquals(1, judge.calls)  // the meaning check only, by the other model
    }

    @Test fun aRewriteNobodyAnsweredIsNotMeaningCheckedEither() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(3) { "مرحبا يا صديقي رقم $it" })
        val track = File(ctx.cacheDir, "orig-${UUID.randomUUID()}.srt").apply { writeText(srt(3) { "Hello my friend $it" }) }
        val dead = Model(silent)
        script(dead, id, src, track = track)
        assertEquals(1, dead.calls) // only the rewrite was asked: a check of an unsaved batch would be wasted
    }

    @Test fun savedWordingSurvivesTurningTheMeaningCheckOffAndOn() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(4) { "مرحبا يا صديقي رقم $it" })
        val first = script(Model { _, user -> rewriteAll(user) }, id, src, adapt = true, check = true)
        val noCheck = Model(silent)
        assertEquals(first.lines.map { it.text }, script(noCheck, id, src, adapt = true, check = false).lines.map { it.text })
        val onlyCheck = Model(silent)
        assertEquals(first.lines.map { it.text }, script(onlyCheck, id, src, adapt = false, check = true).lines.map { it.text })
        assertEquals(0, noCheck.calls + onlyCheck.calls)
    }

    @Test fun wordingSavedUnderTheOldSwitchNamesIsFoundAndCopied() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(3) { "مرحبا يا صديقي رقم $it" })
        val old = DubScriptPass.cacheFile(ctx, id, src, src.plan, "true|true")
        val json = JSONObject()
        src.plan.lines.forEachIndexed { i, l -> json.put(i.toString(), JSONObject().put("from", l.text).put("to", l.text.replace("مرحبا", "اهلا"))) }
        old.writeText(json.toString())
        val model = Model(silent)
        val out = script(model, id, src)
        assertTrue(out.lines.all { it.text.startsWith("اهلا") })
        assertEquals(0, model.calls)
        assertTrue(DubScriptPass.cacheFile(ctx, id, src, src.plan).isFile)
    }

    @Test fun offlineRunOnlyAppliesWhatWasSaved() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(3) { "مرحبا يا صديقي رقم $it" })
        val model = Model { _, user -> rewriteAll(user) }
        assertEquals(src.plan.lines.map { it.text }, script(model, id, src, cacheOnly = true).lines.map { it.text })
        assertEquals(0, model.calls)
    }

    // ---- shortening ---------------------------------------------------------------------------------------------

    private val longLine = "هذه جملة طويلة جدا تحتاج وقتا أطول من ثانية واحدة"
    /** The same kind of line, but with a "no" that a blind cut to the length limit drops. */
    private val longRefusal = "هذه جملة طويلة جدا لا تتسع في ثانية واحدة أبدا"

    @Test fun shortenedWordingIsSavedAndNeverAskedAgain() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(3, slot = 1.2) { "$longLine $it" })
        val first = Model { _, user -> cutAll(user) }
        val out = shorten(first, id, src)
        assertTrue(out.lines.all { it.text.length < longLine.length })
        assertEquals(1, first.calls)
        val second = Model(silent)
        assertEquals(out.lines.map { it.text }, shorten(second, id, src).lines.map { it.text })
        assertEquals(0, second.calls)
    }

    @Test fun aShorteningThatDropsTheNegationIsRefused() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val src = source(plan(3, slot = 1.2) { "$longRefusal $it" })
        val out = shorten(Model { _, user -> cutAll(user) }, id, src)
        assertEquals(src.plan.lines.map { it.text }, out.lines.map { it.text }) // "لا ... أبدا" was cut away: the line stays as translated
    }

    @Test fun twoUnansweredShorteningBatchesStopTheRunAndTheLogSaysSo() = runBlocking<Unit> {
        DiagLog.init(ctx); DiagLog.clear()
        val id = UUID.randomUUID().toString()
        val src = source(plan(60, slot = 1.2) { "$longLine $it" })
        val dead = Model(silent)
        shorten(dead, id, src)
        assertEquals(2, dead.calls) // 60 long lines are 3 batches of 25 at most
        val log = DiagLog.recent(200)
        assertTrue(log, log.contains("not shortened this time"))
        assertTrue(log, log.contains("stopped asking"))
    }

    @Test fun aLineTheRenderRushedIsShortenedOnceAndKept() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val roomy = "س".repeat(30)
        val src = source(plan(2, slot = 10.0) { roomy })
        DubFast.save(ctx, id, src.plan, mapOf(1 to 1.6f)) // line number 1 was sped up 1.6x
        val first = Model { _, user -> cutAll(user) }
        val out = shorten(first, id, src)
        assertEquals(22, out.lines[0].text.length) // 30 * 1.22 / 1.6
        assertEquals(roomy, out.lines[1].text)
        val second = Model(silent)
        assertEquals(out.lines.map { it.text }, shorten(second, id, src).lines.map { it.text })
        assertEquals(0, second.calls)
    }

    // ---- the night dub ------------------------------------------------------------------------------------------

    /**
     * The headless dub (night queue, series autopilot, upgrade) used to build its voice session on the plain translation and only
     * use the reworded plan for the captions, so those dubs spoke the unreworded text. The session must be built on the reworded plan.
     */
    @Test fun headlessDubBuildsItsSessionOnTheRewordedPlan() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val text = File(root, "com/ahcrazy/video2/data/dubbing/HeadlessDub.kt").readText()
        val reworded = text.indexOf("val captions = ")
        assertTrue("HeadlessDub must reword the plan", reworded > 0)
        for (call in listOf("restoreGeminiDub(", "analyzeGeminiDub(", "SpeakerDiarizer.ensureNotes(")) {
            val at = text.indexOf(call)
            assertTrue("$call missing", at > 0)
            assertTrue("$call must come after the wording steps", at > reworded)
            val args = text.substring(at, text.indexOf('\n', at))
            assertTrue("$call must use the reworded source: $args", "captions" in args && "source" !in args.replace("captions", ""))
        }
    }
}
