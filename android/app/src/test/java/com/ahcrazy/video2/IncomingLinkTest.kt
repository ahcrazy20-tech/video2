package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.IncomingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingLinkTest {
    @Test fun findsTheLinkInsideSharedText() {
        assertEquals("https://youtu.be/dQw4w9WgXcQ", IncomingLink.extract("شوف الفيديو ده https://youtu.be/dQw4w9WgXcQ جامد"))
        assertEquals("https://example.org/v.mp4", IncomingLink.extract("Look: https://example.org/v.mp4."))
        assertEquals("https://example.org/a", IncomingLink.extract("(https://example.org/a)"))
    }

    @Test fun ignoresTextWithoutALink() {
        assertNull(IncomingLink.extract("مفيش رابط هنا"))
        assertNull(IncomingLink.extract(null))
        assertNull(IncomingLink.extract("ftp://example.org/file"))
    }

    @Test fun recognisesVideoLinks() {
        assertTrue(IncomingLink.looksLikeVideo("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(IncomingLink.looksLikeVideo("https://m.facebook.com/watch/?v=1"))
        assertTrue(IncomingLink.looksLikeVideo("https://cdn.example.org/clip.mp4"))
        assertFalse(IncomingLink.looksLikeVideo("https://example.org/article"))
        assertFalse(IncomingLink.looksLikeVideo("not a link"))
    }

    @Test fun onlyYouTubeGoesToSmartDownload() {
        assertTrue(IncomingLink.isSmartDownloadable("https://youtu.be/dQw4w9WgXcQ"))
        assertFalse(IncomingLink.isSmartDownloadable("https://vimeo.com/123"))
    }
}
