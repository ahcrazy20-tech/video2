package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SubtitleText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleTextTests {
    @Test fun extraTextDoesNotShiftLines() {
        val reply = "Here is the translation:\n\n1. أهلا\n2) 2024 كانت سنة حلوة\nHope this helps!"
        assertEquals(listOf("أهلا", "2024 كانت سنة حلوة"), SubtitleText.parseNumbered(reply, 2))
    }

    @Test fun arabicDigitNumbersAreAccepted() {
        assertEquals(listOf("أ", "ب"), SubtitleText.parseNumbered("١. أ\n٢. ب", 2))
    }

    @Test fun incompleteOrDuplicatedRepliesAreRejected() {
        assertNull(SubtitleText.parseNumbered("1. a\n3. c", 3))
        assertNull(SubtitleText.parseNumbered("1. a\n1. b", 2))
        assertNull(SubtitleText.parseNumbered("a\nb", 2))
        assertNull(SubtitleText.parseNumbered("1. a\n2. b\n3. c", 2))
    }

    @Test fun aTranslationWrappedOntoASecondLineIsJoinedNotLost() {
        val reply = "1. أهلا يا أحمد، إزيك\nوإزي الأولاد\n2. تمام"
        assertEquals(listOf("أهلا يا أحمد، إزيك وإزي الأولاد", "تمام"), SubtitleText.parseNumbered(reply, 2))
    }

    @Test fun aNoteAfterTheLastLineIsStillIgnored() {
        assertEquals(listOf("a", "b"), SubtitleText.parseNumbered("Sure!\n1. a\n2. b\nNote: I kept the names.", 2))
    }

    @Test fun aNoteBetweenLinesIsNotMistakenForTheRestOfALine() {
        assertEquals(listOf("a", "b"), SubtitleText.parseNumbered("1. a\n(Note: 'bank' means riverbank)\n2. b", 2))
        assertEquals(listOf("a", "b"), SubtitleText.parseNumbered("1. a\nملاحظة: الاسم ثابت\n2. b", 2))
    }

    @Test fun directionMarksAndArabicCommaNextToTheNumberAreAccepted() {
        val rlm = "\u200F"
        assertEquals(listOf("أ", "ب", "ج"), SubtitleText.parseNumbered("${rlm}1. أ\n2${rlm}. ب\n3،  ج", 3))
        assertEquals(listOf("أ", "ب"), SubtitleText.parseNumbered("1، أ\n2 – ب", 2))
        // direction marks inside the text itself are left alone
        assertEquals(listOf("نعم${rlm}!"), SubtitleText.parseNumbered("1. نعم${rlm}!", 1))
    }

    @Test fun numberingThatStartsAtZeroIsShifted() {
        assertEquals(listOf("a", "b", "c"), SubtitleText.parseNumbered("0. a\n1. b\n2. c", 3))
        // a real gap is still refused
        assertNull(SubtitleText.parseNumbered("0. a\n2. c", 3))
        assertNull(SubtitleText.parseNumbered("0. a\n1. b\n2. c\n3. d", 3))
    }

    @Test fun aBareNumberKeepsTheOriginalLineWhenAskedTo() {
        assertEquals(listOf("hello", "♪", "bye"), SubtitleText.parseNumbered("1. hello\n2.\n3. bye", 3, keep = listOf("x", "♪", "y")))
        assertEquals(listOf("hello", "", "bye"), SubtitleText.parseNumbered("1. hello\n2.\n3. bye", 3))
    }

    @Test fun textAfterTheNumberIsNotTouched() {
        assertEquals(listOf("٣٠ شخصا", "1.5 مليون"), SubtitleText.parseNumbered("1. ٣٠ شخصا\n٢. 1.5 مليون", 2))
        // a wrapped line that starts with digits is joined with them unchanged
        assertEquals(listOf("دفعوا ٣٠ جنيه", "تمام"), SubtitleText.parseNumbered("1. دفعوا\n٣٠ جنيه\n2. تمام", 2))
    }

    @Test fun markupIsStrippedButSoundTagsStay() {
        assertEquals("مش ممكن [باب]", SubtitleText.stripMarkup("{\\an8}<i>مش ممكن</i> [باب]"))
        assertEquals("Hello <laugh> there", SubtitleText.stripMarkup("<font color=\"#ffff00\">Hello</font> <laugh> there"))
        assertEquals("a b", SubtitleText.stripMarkup("a\\Nb"))
        assertEquals("<sigh> ok", SubtitleText.stripMarkup("<sigh> ok"))
    }

    @Test fun singleLineMayComeWithoutNumber() {
        assertEquals(listOf("أهلا"), SubtitleText.parseNumbered("أهلا", 1))
    }

    @Test fun multiLineCueIsSentAsOneLine() {
        assertEquals("1. a b\n2. c", SubtitleText.numbered(listOf("a\nb", "c")))
    }

    @Test fun searchIgnoresArabicVariants() {
        val cues = listOf(SubCue(0, 1.0, 2.0, "Hello", "أَهْلاً بالمدرسة"))
        assertEquals(1, SubtitleText.search(cues, "اهلا").size)
        assertEquals(1, SubtitleText.search(cues, "المدرسه").size)
        assertEquals(1, SubtitleText.search(cues, "HELLO").size)
        assertEquals(0, SubtitleText.search(cues, "h").size)
    }

    @Test fun chunksKeepEveryCueWithinTheLimit() {
        val cues = (0 until 10).map { SubCue(it, it * 70.0, it * 70.0 + 2, "line $it") }
        val chunks = SubtitleText.transcriptChunks(cues, 40)
        assertEquals(10, chunks.sumOf { c -> c.lines().count { it.isNotBlank() } })
        assertEquals(true, chunks.all { it.length <= 40 })
    }

    @Test fun timestampsRoundTrip() {
        assertEquals("1:01:05", SubtitleText.stamp(3665.0))
        assertEquals(listOf(65.0, 3665.0, 4500.0),
            SubtitleText.timestamps("[01:05] a [1:01:05] b [75:00] c [01:05]"))
    }

    @Test fun playlistSegmentsRefusesEncrypted() {
        assertEquals(listOf("a.ts"), SubtitleText.playlistSegments("#EXTM3U\n#EXTINF:10,\na.ts\n"))
        assertNull(SubtitleText.playlistSegments("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\na.ts"))
    }
}
