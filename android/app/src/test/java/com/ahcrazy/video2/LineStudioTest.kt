package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.data.dubbing.DubResume
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LineStudioTest {
    @get:Rule val temp = TemporaryFolder()

    private fun wav(): ByteArray = ByteArray(200) { 1 }

    @Test fun deleteDropsOnlyThatLine() {
        val resume = DubResume(temp.newFolder("resume"))
        val a = GeminiTake("Kore", "one", "", "ar-EG")
        val b = GeminiTake("Kore", "two", "", "ar-EG")
        resume.save(a, wav()); resume.save(b, wav())
        assertTrue(resume.has(a) && resume.has(b))
        resume.delete(a)
        assertFalse(resume.has(a))
        assertTrue(resume.has(b))
    }
}
