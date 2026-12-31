package com.ahcrazy.video2.data.dubbing

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EgyptianVoiceBankTest {
    @get:Rule val temp = TemporaryFolder()

    private fun wav(samples: Int = 16000, value: (Int) -> Short = { if (it % 80 < 40) 1000 else -1000 }): ByteArray {
        val b = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(b.capacity() - 8).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(samples * 2)
        repeat(samples) { b.putShort(value(it)) }
        return b.array()
    }

    @Test fun stableIndependentSlotsAndRevisions() {
        val bank = EgyptianVoiceBank(temp.root)
        fun add(slot: String, text: String) = bank.importVoice(slot, ByteArrayInputStream(wav()), text, true)
        val first = add("M1", "أهلا بيك")
        assertEquals(first.fingerprint, bank.load("M1")!!.fingerprint)
        assertArrayEquals(first.pcm, bank.load("M1")!!.pcm)
        val female = add("F1", "صباح الخير")
        assertNotEquals(first.fingerprint, female.fingerprint)
        val changed = add("M1", "عامل إيه")
        assertNotEquals(first.fingerprint, changed.fingerprint)
        assertEquals(female.fingerprint, bank.load("F1")!!.fingerprint)
        assertEquals(listOf("M1", "F1"), bank.slots())
        assertTrue(bank.remove("M1"))
        assertNull(bank.load("M1"))
        assertNotNull(bank.load("F1"))
    }

    @Test fun rejectsUnapprovedAndInvalidWithoutOverwriting() {
        val bank = EgyptianVoiceBank(temp.root)
        val good = bank.importVoice("M1", ByteArrayInputStream(wav()), "أهلا", true)
        fun reject(bytes: ByteArray, text: String = "أهلا", approved: Boolean = true, slot: String = "M1") {
            assertThrows(IllegalArgumentException::class.java) { bank.importVoice(slot, ByteArrayInputStream(bytes), text, approved) }
            assertEquals(good.fingerprint, bank.load("M1")!!.fingerprint)
        }
        reject(wav(), approved = false)
        reject(wav(), text = "")
        reject(wav(), slot = "../unsafe")
        reject(wav(15999))
        reject(wav(80001))
        reject(wav().copyOf(200))
        reject(wav(value = { 0 }))
        reject(wav(value = { 32767 }))
        reject(wav().also { it[22] = 2 })
    }
}
