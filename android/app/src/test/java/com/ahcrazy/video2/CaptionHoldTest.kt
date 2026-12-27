package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.CaptionHold
import com.ahcrazy.video2.core.util.SrtCodec
import org.junit.Assert.*
import org.junit.Test

class CaptionHoldTest {
    private val sixty = "ده سطر طويل شوية في الترجمة بيحتاج وقت عشان يتقري كويس يا جماعة"

    @Test fun aLongLineOnAShortCueIsKeptLonger() {
        val extra = CaptionHold.extraSec(sixty, 1.5)
        assertTrue(extra > 1.0 && extra <= CaptionHold.MAX_EXTRA_SEC)
    }

    @Test fun aCueThatWasLongEnoughIsNotExtended() = assertEquals(0.0, CaptionHold.extraSec("أيوه", 3.0), 0.0)

    @Test fun aShortFlashIsKeptForAtLeastASecond() = assertEquals(0.7, CaptionHold.extraSec("أيوه", 0.3), 1e-9)

    @Test fun theExtraTimeIsCapped() = assertEquals(CaptionHold.MAX_EXTRA_SEC, CaptionHold.extraSec("x".repeat(300), 1.0), 0.0)

    @Test fun nothingIsHeldForABlankLine() = assertEquals(0.0, CaptionHold.extraSec("   ", 0.2), 0.0)

    @Test fun theNextCueIsNeverCovered() {
        assertEquals(10.9, CaptionHold.holdUntil(sixty, 9.0, 10.0, 10.98), 1e-9)
        assertEquals(10.0, CaptionHold.holdUntil(sixty, 9.0, 10.0, 10.0), 1e-9)
    }

    private val cues = listOf(SubCue(0, 9.0, 10.0, "short original", sixty), SubCue(1, 20.0, 23.0, "later", "لاحقاً"))

    @Test fun theCaptionStaysAfterItsCueEndsWhenHoldIsOn() {
        assertEquals(sixty, SrtCodec.cueAt(cues, 11.0, translated = true, hold = true))
        assertNull(SrtCodec.cueAt(cues, 11.0, translated = true))
    }

    @Test fun theCaptionGoesAfterTheExtraTime() =
        assertNull(SrtCodec.cueAt(cues, 10.0 + CaptionHold.MAX_EXTRA_SEC + 0.1, translated = true, hold = true))

    @Test fun beforeTheFirstCueThereIsNothing() = assertNull(SrtCodec.cueAt(cues, 5.0, translated = true, hold = true))

    @Test fun aCueThatIsPlayingWinsOverAHeldOne() {
        val overlapping = listOf(SubCue(0, 9.0, 10.0, "a", sixty), SubCue(1, 10.5, 12.0, "b", "التالي"))
        assertEquals("التالي", SrtCodec.cueAt(overlapping, 11.0, translated = true, hold = true))
        assertNull(SrtCodec.cueAt(overlapping, 10.45, translated = true, hold = true))
    }

    @Test fun aHeldLongCueShowsItsLastPiece() {
        val long = (1..30).joinToString(" ") { "كلمة$it" }
        val one = listOf(SubCue(0, 0.0, 1.0, "x", long))
        val pieces = SrtCodec.pieces(long)
        assertTrue(pieces.size > 1)
        assertEquals(pieces.last(), SrtCodec.cueAt(one, 2.0, translated = true, hold = true))
    }

    @Test fun anEmptyTranslationHoldsNothing() =
        assertNull(SrtCodec.cueAt(listOf(SubCue(0, 0.0, 1.0, "x", "")), 1.5, translated = true, hold = true))
}
