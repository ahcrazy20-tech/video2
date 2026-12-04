package com.ahcrazy.video2

import com.ahcrazy.video2.data.parseReleaseSha256
import com.ahcrazy.video2.data.sha256Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdaterHashTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun theBuildsPublishedHashIsReadFromItsReleaseNotes() {
        val hash = "a".repeat(32) + "0123456789".repeat(4).take(32)
        assertEquals(hash, parseReleaseSha256("Automatic build of abc123\n\nsha256: ${hash.uppercase()}\n"))
        assertNull(parseReleaseSha256("Automatic build of abc123"))
        assertNull(parseReleaseSha256("sha256: tooshort"))
    }

    @Test fun aFilesHashMatchesTheKnownSha256() {
        val file = temp.newFile("a.apk").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex(file))
    }
}
