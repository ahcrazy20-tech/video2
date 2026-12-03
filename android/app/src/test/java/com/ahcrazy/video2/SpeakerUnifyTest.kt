package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.unifySpeakerLabels
import com.ahcrazy.video2.core.model.SubCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SpeakerUnifyTest {
    private fun cue(i: Int, s: Double, e: Double, speaker: String, voice: String) =
        SubCue(i, s, e, "x", speaker = speaker, voice = voice)

    @Test fun theSameMainSpeakersGetTheSameLabelInEveryPart() {
        val cues = listOf(
            // part 0: Speaker_1 is the woman, Speaker_2 the man (man talks most)
            cue(0, 0.0, 30.0, "p0:Speaker_2", "male"), cue(1, 30.0, 40.0, "p0:Speaker_1", "female"),
            // part 1: the model numbered them the other way round
            cue(2, 900.0, 910.0, "p1:Speaker_1", "male"), cue(3, 910.0, 920.0, "p1:Speaker_2", "female"),
            cue(4, 920.0, 960.0, "p1:Speaker_1", "male"))
        val out = unifySpeakerLabels(cues)
        assertEquals(out[0].speaker, out[2].speaker)
        assertEquals(out[1].speaker, out[3].speaker)
        assertNotEquals(out[0].speaker, out[1].speaker)
    }

    @Test fun textGuessedAndUnlabelledCuesAreLeftAlone() {
        val cues = listOf(cue(0, 0.0, 1.0, "t:1", "male"), cue(1, 1.0, 2.0, "", ""))
        assertEquals(cues, unifySpeakerLabels(cues))
    }

    @Test fun twoMenInOnePartStayApart() {
        val cues = listOf(cue(0, 0.0, 20.0, "p0:Speaker_1", "male"), cue(1, 20.0, 25.0, "p0:Speaker_2", "male"))
        val out = unifySpeakerLabels(cues)
        assertNotEquals(out[0].speaker, out[1].speaker)
    }
}
