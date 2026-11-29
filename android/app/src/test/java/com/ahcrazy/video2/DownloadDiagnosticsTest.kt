package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.DownloadDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException
import java.net.ProtocolException

class DownloadDiagnosticsTest {
    @Test fun namesTheFailureStageAndSize() {
        assertEquals("ProtocolException: unexpected end of stream · host example.org · got audio.part 1.50 MB · v2.10.1",
            DownloadDiagnostics.line(ProtocolException("unexpected end of stream"), "example.org",
                mapOf("audio.part" to 1_500_000L), "2.10.1"))
    }

    @Test fun removesLinksAndKeepsTheCause() {
        val error = IOException("failed on https://host/videoplayback?sig=secret now",
            IOException("GET /videoplayback?token=abc broke"))
        val line = DownloadDiagnostics.line(error, null, emptyMap(), "2.10.1")
        assertFalse(line, line.contains("secret") || line.contains("token=abc") || line.contains("https://"))
        assertEquals("IOException: failed on [link] now ← IOException: GET [link] broke · got 0 · v2.10.1", line)
    }

    @Test fun detailIsTheTextAfterTheFirstLine() {
        assertEquals("IOException: x · got 0 · v1", DownloadDiagnostics.detail("Couldn't connect\nIOException: x · got 0 · v1"))
        assertEquals(null, DownloadDiagnostics.detail("Couldn't connect"))
        assertEquals(null, DownloadDiagnostics.detail(null))
    }
}
