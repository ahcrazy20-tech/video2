package com.ahcrazy.video2

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubScript
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.TimedDubWav
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.data.dubbing.renderDub
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Runs on a real Android (an emulator in CI), not on the JVM: what Robolectric cannot show. The app must start and stay up,
 * and the dub renderer (SonicAudioProcessor, file I/O) must produce a finished track for a short scene with a fake voice.
 */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @Test fun repeatedActivityRecreationWhileSampling() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val monitor = com.ahcrazy.video2.data.DeviceSession
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            monitor.start(ctx)
            try {
                repeat(5) {
                    scenario.recreate()
                    Thread.sleep(1500)
                    assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
                }
                // Keep the activity running while simulating a long timeline and rotating search results.
                val timeline = com.ahcrazy.video2.ui.player.SpeechIndex(List(14400) { it * 500L..it * 500L + 250L })
                val rows = List(100) { com.ahcrazy.video2.data.MagicResult("$it", "مثال $it", "archive",
                    "https://archive.org/details/$it", views = it.toLong()) }
                val query = com.ahcrazy.video2.core.util.MagicQuery.parse("مثال sort:views")
                val start = android.os.SystemClock.elapsedRealtime()
                var rounds = 0
                while (android.os.SystemClock.elapsedRealtime() - start < 120000L) {
                    assertEquals("99", com.ahcrazy.video2.data.rankMagic(rows, query).first().id)
                    for (i in 0 until 14400) {
                        val t = i * 500L
                        if (t !in timeline || t + 250L in timeline) throw AssertionError("Speech boundary $i")
                    }
                    rounds++
                    Thread.sleep(500)
                }
                assertTrue(rounds > 10)
                assertTrue(monitor.state.value.samples >= 20)
                assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
                InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                    putString("stream", "Kadr endurance rounds=$rounds ${monitor.state.value}\n")
                })
                assertTrue(monitor.state.value.peakMb > 0L)
                println("Kadr device test " + monitor.state.value)
            } finally { monitor.stop() }
        }
    }

    @Test fun appStartsAndStaysUp() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(8_000)
            assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
        }
    }

    @Test fun dubRenderFinishesAShortSceneOnADevice() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.resolve("smoke-dub").apply { deleteRecursively(); mkdirs() }
        val cues = listOf(SubCue(0, 0.5, 2.5, "first line"), SubCue(1, 3.0, 5.0, "second line"), SubCue(2, 5.2, 6.5, "third line"))
        val plan = planDub(cues, 8.0)
        val out = File(dir, "dub.wav")
        var spoken = 0
        val report = runBlocking {
            renderDub(plan, out, File(dir, "cue.wav"), { _, file ->
                spoken++
                // 1.5 s of tone: longer than the first slot allows at natural pace, so the speed-up path runs too.
                val tone = ShortArray(DUB_SAMPLE_RATE * 3 / 2) { i -> (9_000 * Math.sin(2 * Math.PI * 220 * i / DUB_SAMPLE_RATE)).toInt().toShort() }
                RandomAccessFile(file, "rw").use { s -> TimedDubWav(s, tone.size.toLong()).apply { add(0L, tone); finish() } }
                SpeechPcmHint.HEADER
            })
        }
        assertEquals(3, spoken)
        assertTrue(report.skipped.isEmpty() && report.unspoken.isEmpty())
        assertTrue("dub track should be about 8 s of 16-bit mono", out.length() > 8L * DUB_SAMPLE_RATE * 2 - 4_000)
        dir.deleteRecursively()
    }

    /**
     * The text steps of a dub (script rewrite, meaning check) use regexes, and Android's engine rejects patterns the desktop JVM
     * accepts (build 468 crashed on a bare `}` while DubScript loaded). Running them here makes the emulator the judge.
     */
    @Test fun dubTextStepsRunOnADevice() {
        assertEquals("Hello x", SubtitleText.stripMarkup("<i>Hello</i> {\\an8}x"))
        val plan = planDub(listOf(SubCue(0, 0.5, 3.0, "He said <b>hello</b>."), SubCue(1, 3.5, 6.0, "[music]"), SubCue(2, 6.5, 9.0, "Second line here.")), 10.0)
        val items = DubScript.items(plan, listOf("Il a dit bonjour.", null, "Deuxième ligne."))
        assertTrue(items.isNotEmpty())
        val prompt = DubScript.adaptUser(items)
        assertTrue(prompt.startsWith("1. [max "))
        val rewritten = DubScript.acceptAdapted(items, items.indices.joinToString("\n") { "${it + 1}. [max 40] " + items[it].text.replace("hello", "hi") })
        assertEquals(items.size, rewritten.size)
        assertEquals(listOf(true, false), DubScript.parseVerdicts("1. BAD\n2. OK", 2))
    }
}
