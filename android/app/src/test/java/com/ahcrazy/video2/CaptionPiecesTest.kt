package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionPiecesTest {
    private val long = "when you speak. When these suggestions came through, I thought they were such a fantastic idea for this " +
        "channel because I know how much the vocabulary that you use can have such a profound impact on your overall message " +
        "and on your overall communication."

    @Test fun shortTextStaysWhole() {
        assertEquals(listOf("hello there"), SrtCodec.pieces("hello  there"))
    }

    @Test fun longTextSplitsWithoutLosingWordsOrCuttingThem() {
        val parts = SrtCodec.pieces(long, 84)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 84 })
        assertEquals(long.split(" "), parts.joinToString(" ").split(" "))
        assertTrue(parts.first().endsWith("came through,"))
    }

    @Test fun arabicCommaIsABreakPoint() {
        val ar = "حسيتها فكرة عبقرية جداً للقناة دي، لأني عارفة أد إيه الكلمات اللي بتستخدمها ممكن تأثر جامد على رسالتك وعلى تواصلك عموماً"
        val parts = SrtCodec.pieces(ar, 60)
        assertTrue(parts.first().endsWith("،"))
    }

    @Test fun pieceFollowsPlaybackTime() {
        val parts = SrtCodec.pieces(long, 84)
        assertEquals(parts.first(), SrtCodec.pieceAt(long, 10.0, 30.0, 10.0, 84))
        assertEquals(parts.last(), SrtCodec.pieceAt(long, 10.0, 30.0, 30.0, 84))
        val cues = listOf(SubCue(0, 10.0, 30.0, long, "ترجمة قصيرة"))
        assertEquals("ترجمة قصيرة", SrtCodec.cueAt(cues, 20.0, translated = true))
        assertEquals(null, SrtCodec.cueAt(cues, 40.0))
    }

    @Test fun splitLongKeepsTimelineContinuous() {
        val out = SrtCodec.splitLong(listOf(SubCue(0, 0.0, 4.0, "short"), SubCue(1, 5.0, 25.0, long)))
        assertEquals("short", out[0].original)
        assertTrue(out.size > 2)
        assertEquals(5.0, out[1].startSec, 1e-9)
        assertEquals(25.0, out.last().endSec, 1e-9)
        out.zipWithNext().drop(1).forEach { (a, b) -> assertEquals(a.endSec, b.startSec, 1e-9) }
        assertEquals(out.indices.toList(), out.map { it.index })
    }
}
