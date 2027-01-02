package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.Fbank
import com.ahcrazy.video2.core.dubbing.SpeakerCluster
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class SpeakerDiarizationTest {
    private fun tone(): ShortArray = ShortArray(1600) { n ->
        (3000 * sin(2 * PI * 440 * n / 16000) + 1500 * sin(2 * PI * 1500 * n / 16000 + 0.3) + 200 * sin(2 * PI * 97 * n / 16000)).roundToInt().toShort()
    }

    @Test fun fbankMatchesThePythonReference() {
        val f = Fbank.compute(tone())
        assertEquals(8, f.size)
        // Values produced by the numpy reference of the same recipe (ref.py), float precision.
        val first = floatArrayOf(-0.433f, -0.2428f, -0.0956f, -0.0098f, 0.0625f, -0.6654f)
        first.forEachIndexed { i, v -> assertEquals("row0[$i]", v.toDouble(), f[0][i].toDouble(), 0.01) }
        val picks = intArrayOf(0, 10, 20, 40, 79)
        val want = floatArrayOf(0.4548f, 1.3421f, 0.0085f, -0.0404f, -0.4284f)
        picks.forEachIndexed { k, m -> assertEquals("row3[$m]", want[k].toDouble(), f[3][m].toDouble(), 0.01) }
        assertEquals(112.719, f.sumOf { r -> r.sumOf { abs(it.toDouble()) } }, 0.5)
    }

    @Test fun tooShortAudioGivesNoFrames() { assertEquals(0, Fbank.compute(ShortArray(399)).size) }

    private fun v(vararg x: Float) = floatArrayOf(*x)

    @Test fun twoVoicesAreSeparatedAndNumberedByFirstAppearance() {
        val a = v(1f, 0.1f, 0f); val b = v(0f, 1f, 0.1f)
        val who = SpeakerCluster.assign(listOf(b, a, b, a, a, b), List(6) { 3.0 })
        assertArrayEquals(intArrayOf(0, 1, 0, 1, 1, 0), who)
    }

    @Test fun shortClipsFollowTheLineBeforeThem() {
        val a = v(1f, 0f); val b = v(0f, 1f)
        val who = SpeakerCluster.assign(listOf(null, a, null, b, b, null), List(6) { 2.0 })
        assertArrayEquals(intArrayOf(0, 0, 0, 1, 1, 1), who)
    }

    @Test fun oneStrayClipJoinsTheNearestSpeaker() {
        val a = v(1f, 0f, 0f); val b = v(0f, 1f, 0f); val stray = v(0.5f, 0.45f, 0.75f)
        val list = listOf(a, a, a, b, b, b, stray)
        val who = SpeakerCluster.assign(list, List(7) { 3.0 })
        assertTrue(who.max() <= 1)
    }

    @Test fun noEmbeddingsGivesNothing() { assertTrue(SpeakerCluster.assign(listOf(null, null), listOf(1.0, 1.0)).all { it == -1 }) }

    @Test fun knownGendersAreNeverMergedEvenWhenSimilar() {
        val a = v(0.9f, 0.43f); val b = v(0.88f, 0.47f)
        val who = SpeakerCluster.assign(listOf(a, a, b, b), List(4) { 3.0 }, genders = listOf("male", "male", "female", "female"))
        assertEquals(0, who[0])
        assertEquals(0, who[1])
        assertEquals(1, who[2])
        assertEquals(1, who[3])
    }

    @Test fun shortReplyAfterQuestionSwitchesToOtherNearbySpeaker() {
        val a = v(1f, 0f); val b = v(0f, 1f)
        val who = SpeakerCluster.assign(
            embeddings = listOf(a, b, a, null),
            weights = listOf(3.0, 3.0, 3.0, 0.5),
            texts = listOf("Hello", "Hi there", "Are you coming?", "Yes"),
            starts = listOf(0.0, 3.0, 6.0, 9.5),
            ends = listOf(2.5, 5.5, 8.8, 10.0)
        )
        assertArrayEquals(intArrayOf(0, 1, 0, 1), who)
    }

    @Test fun centroidComputesWeightedNormalizedAverage() {
        val c = SpeakerCluster.centroid(listOf(v(1f, 0f), null, v(0f, 1f)), listOf(3.0, 1.0, 4.0))!!
        assertEquals(0.6f, c[0], 0.01f)
        assertEquals(0.8f, c[1], 0.01f)
    }
}
