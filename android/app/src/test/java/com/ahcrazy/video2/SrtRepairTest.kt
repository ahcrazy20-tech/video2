package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import org.junit.Assert.assertEquals
import org.junit.Test

/** Imported and hand-made subtitle files: odd time shapes and line endings must neither lose lines nor stop a dub. */
class SrtRepairTest {
    private fun sec(frames: Long) = frames.toDouble() / DUB_SAMPLE_RATE

    @Test fun timesWithoutHoursAreMinutesAndSeconds() {
        val cues = SrtCodec.parse("1\n01:02.500 --> 01:04,000\nHello\n")
        assertEquals(62.5, cues[0].startSec, 1e-9)
        assertEquals(64.0, cues[0].endSec, 1e-9)
    }

    @Test fun screenCoordinatesAfterTheEndTimeAreIgnored() {
        val cues = SrtCodec.parse("1\n00:00:01,000 --> 00:00:02,500 X1:100 X2:300 Y1:20 Y2:60\nHi\n")
        assertEquals(2.5, cues[0].endSec, 1e-9)
    }

    @Test fun oldLoneCarriageReturnFilesAreNotOneBigCue() {
        val text = "1\r00:00:01,000 --> 00:00:02,000\rfirst\r\r2\r00:00:03,000 --> 00:00:04,000\rsecond\r"
        val cues = SrtCodec.parse(text)
        assertEquals(listOf("first", "second"), cues.map { it.original })
        assertEquals(3.0, cues[1].startSec, 1e-9)
    }

    @Test fun aByteOrderMarkInFrontIsHarmless() {
        val cues = SrtCodec.parse("\uFEFF1\n00:00:01,000 --> 00:00:02,000\nfirst\n")
        assertEquals(1, cues.size)
    }

    @Test fun oneZeroLengthLineIsRepairedAndReportedNotFatal() {
        val plan = planDub(listOf(
            SubCue(0, 1.0, 3.0, "أول سطر"),
            SubCue(1, 5.0, 5.0, "سطر بطول صفر"),     // end == start
            SubCue(2, 5.4, 7.0, "اللي بعده")))
        assertEquals(3, plan.lines.size)
        assertEquals(1, plan.repaired)
        val fixed = plan.lines[1]
        assertEquals(5.0, sec(fixed.start), 1e-6)
        // it gets some time but ends before the next line starts
        assertEquals(true, sec(fixed.end) > 5.2 && sec(fixed.end) <= 5.4)
    }

    @Test fun aReversedLineGetsALengthFromItsText() {
        val plan = planDub(listOf(SubCue(0, 10.0, 4.0, "كلام كتير شوية في السطر ده علشان ياخد وقت أطول من الحد الأدنى")))
        assertEquals(1, plan.repaired)
        val len = sec(plan.lines[0].end - plan.lines[0].start)
        assertEquals(true, len in 0.8..6.0)
    }

    @Test fun aLineWithoutAStartIsLeftOutAndTheRestStillDubs() {
        val plan = planDub(listOf(SubCue(0, Double.NaN, 2.0, "ضايع"), SubCue(1, 3.0, 4.0, "موجود")))
        assertEquals(1, plan.lines.size)
        assertEquals(1, plan.skipped)
        assertEquals(2, plan.lines[0].number)
    }

    @Test fun goodFilesAreNotReportedAsRepaired() {
        val plan = planDub(listOf(SubCue(0, 1.0, 2.0, "a"), SubCue(1, 2.0, 3.0, "b")))
        assertEquals(0, plan.repaired)
        assertEquals(0, plan.skipped)
    }
}
