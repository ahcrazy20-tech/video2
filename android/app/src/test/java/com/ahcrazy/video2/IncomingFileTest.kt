package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.IncomingFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A film another app hands to Kadr: what it is called in the library and in the file on the phone. */
class IncomingFileTest {
    @Test fun theNameTheFileManagerShowsComesFirst() {
        assertEquals("episode 1.mp4", IncomingFile.titleFor(" episode 1.mp4 ", "document/primary:Movies/other.mp4"))
    }

    @Test fun withoutOneTheLastPieceOfTheAddressIsUsed() {
        assertEquals("kadr-open.mp4", IncomingFile.titleFor(null, "primary:Movies/kadr-open.mp4"))
        assertEquals("1234", IncomingFile.titleFor("", "1234"))
        assertEquals("مستورد", IncomingFile.titleFor(null, null))
        assertEquals("مستورد", IncomingFile.titleFor("  ", ""))
    }

    @Test fun aFileNameCannotHoldPathPiecesOrControlCharacters() {
        assertEquals("a_b_c.mp4", IncomingFile.fileName("a/b\\c.mp4"))
        assertEquals("a_b.mp4", IncomingFile.fileName("a\nb.mp4"))
        assertEquals("file", IncomingFile.fileName("   "))
    }

    @Test fun aVeryLongNameIsCutButKeepsItsExtension() {
        val cut = IncomingFile.fileName("x".repeat(300) + ".mkv")
        assertEquals(120, cut.length)
        assertTrue(cut.endsWith(".mkv"))
        assertEquals("ملف.mp4", IncomingFile.fileName("ملف.mp4"))
    }

    @Test fun theLibraryIsWantedOnlyAfterAFilmIsIn() {
        IncomingFile.libraryWanted.value = false
        assertFalse(IncomingFile.libraryWanted.value)
        IncomingFile.added()
        assertTrue(IncomingFile.libraryWanted.value)
        IncomingFile.libraryWanted.value = false
    }
}
