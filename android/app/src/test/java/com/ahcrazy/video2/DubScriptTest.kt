package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.DubScript
import org.junit.Assert.*
import org.junit.Test

class DubScriptTest {
    private fun plan(vararg lines: Triple<Double, Double, String>) = DubPlan(
        lines.mapIndexed { i, (s, e, t) -> DubLine(i + 1, (s * DUB_SAMPLE_RATE).toLong(), (e * DUB_SAMPLE_RATE).toLong(), t) },
        (lines.last().second * DUB_SAMPLE_RATE).toLong())

    @Test fun songsAndSoundTagsAreNotAdapted() {
        val p = plan(Triple(0.0, 2.0, "♪ la la ♪"), Triple(2.0, 4.0, "[ضحك]"), Triple(4.0, 6.0, "مرحبا يا صديقي"))
        assertEquals(listOf(2), DubScript.items(p, listOf(null, null, "hello my friend")).map { it.index })
    }

    @Test fun adaptedLineIsKeptOnlyWhenItFitsAndKeepsTags() {
        val batch = listOf(DubScript.Item(0, "عندي 5 كتب", null, 20, null, null), DubScript.Item(1, "[ضحك] هذا جيد", null, 30, null, null),
            DubScript.Item(2, "جملة قصيرة", null, 12, null, null))
        val reply = "1. عندي خمسة كتب\n2. هذا كويس\n3. جملة طويلة جدا جدا جدا جدا جدا جدا جدا"
        val out = DubScript.acceptAdapted(batch, reply)
        assertEquals("عندي خمسة كتب", out[0])
        assertNull(out[1]) // lost the [ضحك] tag
        assertNull(out[2]) // far over its character limit
    }

    @Test fun garbledReplyChangesNothing() {
        val batch = listOf(DubScript.Item(0, "مرحبا", null, 20, null, null), DubScript.Item(1, "شكرا", null, 20, null, null))
        assertEquals(listOf(null, null), DubScript.acceptAdapted(batch, "1. أهلا"))
    }

    @Test fun verdictsParseAndUnreadableMeansFine() {
        assertEquals(listOf(false, true, false), DubScript.parseVerdicts("1. OK\n2. BAD\n3) ok", 3))
        assertEquals(listOf(false, false), DubScript.parseVerdicts("sorry", 2))
        assertEquals(listOf(false, false), DubScript.parseVerdicts(null, 2))
    }

    @Test fun referencesMatchByOverlappingTime() {
        val p = plan(Triple(0.0, 2.0, "أ"), Triple(5.0, 7.0, "ب"), Triple(20.0, 22.0, "ج"))
        val refs = DubScript.matchReferences(p, listOf(Triple(0.1, 1.9, "one"), Triple(5.2, 6.8, "two")))
        assertEquals(listOf("one", "two", null), refs)
    }

    @Test fun repairKeepsSensibleLengthOnly() {
        val req = listOf(Triple("src", "bad", 20), Triple("src2", "bad2", 10))
        assertEquals(listOf("سطر مصلح", null), DubScript.acceptRepair(req, "1. سطر مصلح\n2. سطر طويل جدا جدا جدا جدا جدا"))
    }

    @Test fun backgroundGoesIntoThePromptsOnlyWhenGiven() {
        assertFalse(DubScript.adaptSystem("Arabic", "").contains("Background"))
        val withBg = DubScript.adaptSystem("Arabic", "", "Video title: Listening tips\nTerms: tip = نصيحة")
        assertTrue(withBg.contains("Listening tips") && withBg.contains("نصيحة"))
        assertTrue(DubScript.repairSystem("Arabic", "", "Video title: X").contains("Video title: X"))
    }

    @Test fun measuredLimitAimsAtTheComfortableSpeed() {
        // Sped up 1.67x: the line must lose about a quarter to need only the gentle 1.22x.
        assertEquals(43, com.ahcrazy.video2.core.dubbing.DubFit.measuredLimit("x".repeat(60), 1.67f))
        // Never asks for the same length or for nothing.
        assertEquals(59, com.ahcrazy.video2.core.dubbing.DubFit.measuredLimit("x".repeat(60), 1.0f))
        assertEquals(4, com.ahcrazy.video2.core.dubbing.DubFit.measuredLimit("x".repeat(5), 9f))
    }

    @Test fun refusedRewritesSayWhyAndAreAskedAgainWithTheReason() {
        val p = plan(Triple(0.0, 2.0, "مرحبا [ضحك] بك"), Triple(2.0, 4.0, "كيف حالك اليوم يا صديقي العزيز"), Triple(4.0, 6.0, "اهلا بيك"))
        val items = DubScript.items(p, listOf("hello", "how are you", "welcome"))
        val reply = "1. مرحبا بك\n2. " + "كلمة ".repeat(40) + "\n3. اهلا بيك"
        val judged = DubScript.judgeAdapted(items, reply)
        assertEquals("tags", judged[0].second?.reason)
        assertEquals("too long", judged[1].second?.reason)
        assertEquals("unchanged", judged[2].second?.reason)
        val retry = DubScript.retryUser(items.take(2), listOf(judged[0].second!!, judged[1].second!!))
        assertTrue(retry.contains("sound tags") && retry.contains("the limit is ${items[1].maxChars}"))
        assertTrue(retry.contains("source: how are you"))
        // A model that echoes the source or the hint back does not leak it into the spoken line.
        val echoed = DubScript.judgeAdapted(items.take(1), "1. [max 20] مرحبا [ضحك] يا بيك   (source: hello | before: x)")
        assertEquals("مرحبا [ضحك] يا بيك", echoed[0].first)
    }

    @Test fun localChecksFlagLeftOverEnglishAndUnusedGlossaryTermsOnly() {
        val glossary = listOf("Netflix" to "نتفليكس", "tip" to "نصيحة")
        // English word that is not in the source: flagged. The same word kept from the source (a name): fine.
        assertTrue(DubScript.localFlag("اسمع الـ listening كويس", "Listen well", emptyList()))
        assertFalse(DubScript.localFlag("شوفه على Netflix دلوقتي", "Watch it on Netflix now", emptyList()))
        // Sound tags and short Latin bits are not counted.
        assertFalse(DubScript.localFlag("[Music] اسمع كويس يا OK", "Listen well", emptyList()))
        // A glossary term in the source must show up as the viewer wrote it.
        assertTrue(DubScript.localFlag("خد معلومة صغيرة", "Take this tip", glossary))
        assertFalse(DubScript.localFlag("خد نصيحة صغيرة", "Take this tip", glossary))
        // Without a source line nothing is judged.
        assertFalse(DubScript.localFlag("اسمع الـ listening", null, glossary))
    }
}
