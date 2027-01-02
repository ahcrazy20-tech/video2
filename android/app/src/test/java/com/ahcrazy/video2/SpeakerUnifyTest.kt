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

    @Test fun linesHeardAgainAtACutTakeTheNameOfTheirNeighbourNotANewSpeaker() {
        val cues = listOf(
            // part 0: a man (talks most) and a woman
            cue(0, 0.0, 300.0, "p0:Speaker_1", "male"), cue(1, 300.0, 400.0, "p0:Speaker_2", "female"),
            cue(2, 880.0, 895.0, "p0:Speaker_1", "male"),
            // heard again around the cut at 900 s: this request called the woman Speaker_1 and the man Speaker_2
            cue(3, 896.0, 899.0, "s0:Speaker_2", "male"), cue(4, 901.0, 903.0, "s0:Speaker_1", "female"),
            // part 1
            cue(5, 905.0, 1000.0, "p1:Speaker_1", "female"), cue(6, 1000.0, 1300.0, "p1:Speaker_2", "male"))
        val out = unifySpeakerLabels(cues)
        assertEquals(out[2].speaker, out[3].speaker)   // the man next to the cut
        assertEquals(out[5].speaker, out[4].speaker)   // the woman next to the cut
        assertEquals(setOf("male#1", "female#1"), out.map { it.speaker }.toSet())
    }

    @Test fun twoPeopleOfOneWindowNeverTakeTheSameName() {
        val cues = listOf(
            cue(0, 0.0, 100.0, "p0:Speaker_1", "male"), cue(1, 100.0, 120.0, "p0:Speaker_2", "male"),
            // both window lines lie next to the first man's line, but they are two different people
            cue(2, 121.0, 125.0, "g0:Speaker_1", "male"), cue(3, 125.0, 128.0, "g0:Speaker_2", "male"))
        val out = unifySpeakerLabels(cues)
        assertNotEquals(out[2].speaker, out[3].speaker)
    }

    @Test fun aWindowLabelWithoutAnyNeighbourOfItsVoiceKeepsItsOwnName() {
        val cues = listOf(cue(0, 0.0, 100.0, "p0:Speaker_1", "male"), cue(1, 101.0, 104.0, "g0:Speaker_1", "female"))
        val out = unifySpeakerLabels(cues)
        assertEquals("g0:Speaker_1", out[1].speaker)
    }

    @Test fun aThreeCharacterFilmKeepsThreeVoicesAcrossManyCuts() {
        val cast = listOf("male" to 1, "female" to 2, "male" to 3)
        val cues = ArrayList<SubCue>()
        var t = 0.0
        for (part in 0 until 4) {
            // each part names the three people differently
            cast.forEachIndexed { i, (voice, _) ->
                cues += cue(cues.size, t, t + 100.0 - i * 20, "p$part:Speaker_${(i + part) % 3 + 1}", voice); t += 100.0 - i * 20
            }
            // the cut after the part is heard again, with a third naming
            if (part < 3) cast.forEachIndexed { i, (voice, _) ->
                cues += cue(cues.size, t, t + 2.0, "s$part:Speaker_${(i + 2 * part + 1) % 3 + 1}", voice); t += 2.0
            }
        }
        val people = unifySpeakerLabels(cues).map { it.speaker }.toSet()
        assertEquals(setOf("male#1", "male#2", "female#1"), people)
    }

    @Test fun embeddingsKeepSpeakerIdentityEvenWhenTalkDurationFlipsBetweenParts() {
        val cues = listOf(
            // part 0: hero speaks 100 s, friend speaks 20 s
            cue(0, 0.0, 100.0, "p0:Speaker_1", "male"),
            cue(1, 100.0, 120.0, "p0:Speaker_2", "male"),
            // part 1: friend speaks 100 s, hero speaks only 15 s
            cue(2, 900.0, 1000.0, "p1:Speaker_1", "male"),
            cue(3, 1000.0, 1015.0, "p1:Speaker_2", "male")
        )
        val embeddings = mapOf(
            "p0:Speaker_1" to floatArrayOf(1f, 0f, 0f),
            "p0:Speaker_2" to floatArrayOf(0f, 1f, 0f),
            "p1:Speaker_1" to floatArrayOf(0.05f, 0.99f, 0f), // friend
            "p1:Speaker_2" to floatArrayOf(0.98f, 0.04f, 0f)  // hero
        )
        val out = unifySpeakerLabels(cues, embeddings)
        assertEquals(out[0].speaker, out[3].speaker) // hero matches hero
        assertEquals(out[1].speaker, out[2].speaker) // friend matches friend
        assertNotEquals(out[0].speaker, out[1].speaker)
    }
}
