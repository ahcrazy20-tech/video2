package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.pcm16Wav
import org.junit.Assert.assertEquals
import org.junit.Test

class Pcm16WavTest {
    @Test fun rawPcmGetsACanonicalWavHeader() {
        val pcm = byteArrayOf(1, 0, 2, 0, 3, 0)
        val wav = pcm16Wav(pcm, 24_000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(24_000, java.nio.ByteBuffer.wrap(wav, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(pcm.size, java.nio.ByteBuffer.wrap(wav, 40, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(pcm.toList(), wav.drop(44))
    }
}
