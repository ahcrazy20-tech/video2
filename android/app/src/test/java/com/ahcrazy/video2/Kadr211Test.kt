package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.*
import com.ahcrazy.video2.core.model.*
import com.ahcrazy.video2.core.util.MagicQuery
import com.ahcrazy.video2.core.util.TranslationReview
import com.ahcrazy.video2.data.MagicResult
import com.ahcrazy.video2.data.rankMagic
import com.ahcrazy.video2.data.dubbing.endsWithQuestion
import com.ahcrazy.video2.ui.browser.mergedKind
import com.ahcrazy.video2.ui.player.SpeechIndex
import org.junit.Assert.*
import org.junit.Test

class Kadr211Test {
    private fun row(id: Int, title: String, duration: Double? = null) =
        MagicResult("$id", title, "archive", "https://archive.org/details/$id", durationSec = duration, views = id.toLong())

    @Test fun arabicSearchAndHostScope() {
        val q = MagicQuery.parse("\"أحمد علي\" موقع:archive.org استبعد:اعلان")
        assertFalse(q.isEmpty)
        val clip = row(1, "أَحْمَد عـلي")
        val rows = listOf(clip, clip, row(2, "إعلان احمد علي"), clip.copy(pageUrl = "https://notarchive.org/a"))
        assertEquals(listOf(clip), rankMagic(rows, q))
    }

    @Test fun targetDurationAndExplicitSort() {
        val rows = listOf(row(1,"clip", 60.0), row(2,"clip", 90.0), row(3,"clip"))
        assertEquals("1", rankMagic(rows, MagicQuery.parse("clip مدة:١")).first().id)
        assertEquals("2", rankMagic(rows, MagicQuery.parse("clip sort:duration")).first().id)
        assertEquals("3", rankMagic(rows, MagicQuery.parse("clip ترتيب:مشاهدات")).first().id)
    }

    @Test fun longFilmAndLargeSearch() {
        val index = SpeechIndex(List(20000) { it * 500L..(it * 500L + 250) })
        for (i in 0 until 200000) {
            val ms = i * 50L
            if ((ms in index) != (ms % 500 < 250)) fail("boundary $ms")
        }
        val rows = List(10000) { row(it % 2000, "فيديو $it") }
        val ranked = rankMagic(rows, MagicQuery.parse("فيديو sort:views"))
        assertEquals(2000, ranked.size)
        assertEquals("1999", ranked.first().id)
    }

    @Test fun dialectAndContextKeepSkippedTextOut() {
        val lines = List(6) { SubCue(it, it.toDouble(), it + .5, "src$it", if (it == 1) "" else "dst$it") }
        val note = TranslationReview.guidance("Egyptian", lines, 2, 2)
        assertTrue(note.contains("Egyptian") && note.contains("src0") && note.contains("dst4"))
        assertFalse(note.contains("src1") || note.contains("src3"))
    }

    @Test fun twoCharactersCanSwapButManualChoiceStays() {
        val reg = GeminiRegister.MASCULINE
        val voices = presetsFor(reg, GeminiTrait.WARM)
        val a = GeminiCharacter(1, reg, voices[0], trait = GeminiTrait.WARM)
        val b = GeminiCharacter(2, reg, voices[1], trait = GeminiTrait.MATURE)
        val cast = GeminiDirection(listOf(a,b), emptyMap(), emptyMap())
        val learned = mapOf((reg to a.trait) to b.preset.name, (reg to b.trait) to a.preset.name)
        assertEquals(listOf(b.preset,a.preset), cast.withSeriesVoices(learned).cast.map { it.preset })
        val pinned = cast.copy(cast = listOf(a.copy(overridden = true),b))
        assertEquals(pinned, pinned.withSeriesVoices(learned))
        assertTrue("إنت فين؟»".endsWithQuestion())
        assertFalse("تمام.".endsWithQuestion())
    }

    @Test fun weakMimeDoesNotReplaceVerifiedKind() {
        val verified = DetectedMedia("https://example.org/a", "A", MediaKind.HLS, probed = true)
        val guess = verified.copy(probed = false, mime = "video/mp4", kind = MediaKind.MP4)
        assertEquals(MediaKind.HLS, mergedKind(verified, guess))
        assertEquals(MediaKind.MP4, mergedKind(verified, guess.copy(probed = true)))
    }
}
