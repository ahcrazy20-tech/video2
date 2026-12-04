package com.ahcrazy.video2

import com.ahcrazy.video2.data.HlsAudioJoin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class HlsAudioJoinTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun nonPlaylistIsReturnedAsIs() {
        val f = tmp.newFile("a.mp4")
        assertEquals(f, HlsAudioJoin.resolve(f, tmp.newFolder("w")) {})
    }

    @Test fun joinsTsSegmentsOfAMediaPlaylist() {
        val folder = tmp.newFolder("h")
        java.io.File(folder, "video-seg-0.ts").writeBytes(byteArrayOf(1, 2))
        java.io.File(folder, "video-seg-1.ts").writeBytes(byteArrayOf(3))
        java.io.File(folder, "index.m3u8").writeText("#EXTM3U\n#EXTINF:4,\nvideo-seg-0.ts\n#EXTINF:4,\nvideo-seg-1.ts\n#EXT-X-ENDLIST\n")
        val out = HlsAudioJoin.resolve(java.io.File(folder, "index.m3u8"), tmp.newFolder("w")) {}
        assertEquals("ts", out.extension)
        assertArrayEquals(byteArrayOf(1, 2, 3), out.readBytes())
    }

    @Test fun masterUsesTheSeparateAudioPlaylistWithInitSegment() {
        val folder = tmp.newFolder("m")
        java.io.File(folder, "index.m3u8").writeText("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"audio.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvideo.m3u8\n")
        java.io.File(folder, "video.m3u8").writeText("#EXTM3U\n#EXTINF:4,\nvideo-seg-0.m4s\n")
        java.io.File(folder, "audio.m3u8").writeText("#EXTM3U\n#EXT-X-MAP:URI=\"audio-init-0.mp4\"\n#EXTINF:4,\naudio-seg-0.m4s\n#EXTINF:4,\naudio-seg-1.m4s\n")
        java.io.File(folder, "audio-init-0.mp4").writeBytes(byteArrayOf(9))
        java.io.File(folder, "audio-seg-0.m4s").writeBytes(byteArrayOf(1))
        java.io.File(folder, "audio-seg-1.m4s").writeBytes(byteArrayOf(2))
        java.io.File(folder, "video-seg-0.m4s").writeBytes(byteArrayOf(7))
        val out = HlsAudioJoin.resolve(java.io.File(folder, "index.m3u8"), tmp.newFolder("w")) {}
        assertEquals("mp4", out.extension)
        assertArrayEquals(byteArrayOf(9, 1, 2), out.readBytes())
    }

    @Test fun videoModeJoinsThePictureRenditionAndKeepsItApartFromTheSound() {
        val folder = tmp.newFolder("v")
        java.io.File(folder, "index.m3u8").writeText("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"audio.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvideo.m3u8\n")
        java.io.File(folder, "video.m3u8").writeText("#EXTM3U\n#EXTINF:4,\nv0.ts\n")
        java.io.File(folder, "audio.m3u8").writeText("#EXTM3U\n#EXTINF:4,\na0.ts\n")
        java.io.File(folder, "v0.ts").writeBytes(byteArrayOf(7))
        java.io.File(folder, "a0.ts").writeBytes(byteArrayOf(1))
        val work = tmp.newFolder("w")
        val index = java.io.File(folder, "index.m3u8")
        assertArrayEquals(byteArrayOf(7), HlsAudioJoin.resolve(index, work, true) {}.readBytes())
        assertArrayEquals(byteArrayOf(1), HlsAudioJoin.resolve(index, work, false) {}.readBytes())
    }

    @Test fun decryptsAes128Segments() {
        val folder = tmp.newFolder("e")
        val key = ByteArray(16) { it.toByte() }
        val plain = ByteArray(40) { (it * 3).toByte() }
        val iv = ByteArray(16).also { it[15] = 5 } // media sequence 5 -> first segment
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
        java.io.File(folder, "k.bin").writeBytes(key)
        java.io.File(folder, "s0.ts").writeBytes(c.doFinal(plain))
        java.io.File(folder, "index.m3u8").writeText("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n#EXTINF:4,\ns0.ts\n")
        val out = HlsAudioJoin.resolve(java.io.File(folder, "index.m3u8"), tmp.newFolder("w")) {}
        assertArrayEquals(plain, out.readBytes())
    }

    @Test fun missingSegmentGivesAClearError() {
        val folder = tmp.newFolder("x")
        java.io.File(folder, "index.m3u8").writeText("#EXTM3U\n#EXTINF:4,\ngone.ts\n")
        val e = runCatching { HlsAudioJoin.resolve(java.io.File(folder, "index.m3u8"), tmp.newFolder("w")) {} }.exceptionOrNull()
        assertTrue(e is IllegalStateException)
    }
}
