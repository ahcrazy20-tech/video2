package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubDirector
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.DubScript
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrAQualityWiringTest {
    @Test fun dubScriptIncludesSpeakerNoteInContextWhenProvided() {
        val plan = DubPlan(
            lines = listOf(DubLine(1, 0L, DUB_SAMPLE_RATE * 3L, "أهلاً بيك يا أحمد")),
            frames = DUB_SAMPLE_RATE * 4L
        )
        val withSpeaker = DubScript.items(plan, listOf("Welcome Ahmed"), listOf("S1 male>male"))
        val user = DubScript.adaptUser(withSpeaker)
        assertTrue(user.contains("speaker: S1 male>male"))
        assertTrue(user.contains("source: Welcome Ahmed"))

        val withoutSpeaker = DubScript.items(plan, listOf("Welcome Ahmed"))
        assertFalse(DubScript.adaptUser(withoutSpeaker).contains("speaker:"))
    }

    @Test fun dubDirectorSystemIncludesBackgroundWhenProvided() {
        val plain = DubDirector.system("Egyptian Arabic")
        val withBg = DubDirector.system("Egyptian Arabic", "Tense hospital confrontation")
        assertFalse(plain.contains("hospital"))
        assertTrue(withBg.contains("Tense hospital confrontation"))
    }
}
