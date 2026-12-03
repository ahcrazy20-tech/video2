package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.exportStem
import org.junit.Assert.assertEquals
import org.junit.Test

class DubExportTest {
    @Test fun fileStemKeepsLettersAndDropsPathCharacters() {
        assertEquals("فيلم جميل 2", exportStem("فيلم جميل 2", "x"))
        assertEquals("abc", exportStem("../a/b:c?", "x").replace(" ", ""))
        assertEquals("x", exportStem("///", "x"))
        assertEquals(60, exportStem("a".repeat(100), "x").length)
    }
}
