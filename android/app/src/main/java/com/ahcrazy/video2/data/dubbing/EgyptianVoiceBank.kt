package com.ahcrazy.video2.data.dubbing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Local, explicitly authorised reference voices. No audio from the source video is imported automatically.
 * Each slot has one atomic record containing the reference AND its transcript. Pass noBackupFilesDir
 * as base so references are never included in Android backups. */
internal class EgyptianVoiceBank(base: File) {
    private val root = File(base, "egyptian-voice-bank-v1")

    data class Reference(val rate: Int, val pcm: ShortArray, val transcript: String, val fingerprint: String)

    fun slots(): List<String> = IDS.filter { load(it) != null }

    fun importVoice(slot: String, wave: InputStream, transcript: String, authorised: Boolean): Reference {
        require(authorised) { "Voice reference permission is required" }
        val target = file(slot)
        val words = transcript.trim()
        require(words.isNotEmpty() && '\u0000' !in words && words.toByteArray(Charsets.UTF_8).size <= 4096) {
            "A matching reference transcript is required"
        }
        val (rate, pcm) = decodeWave(readBounded(wave, MAX_WAVE))
        val encoded = encode(rate, pcm, words)
        check(root.isDirectory || root.mkdirs()) { "Cannot create reference storage" }
        val pending = File.createTempFile("ref-", ".tmp", root)
        try {
            FileOutputStream(pending).use { it.write(encoded); it.fd.sync() }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally { pending.delete() }
        return readRecord(encoded)
    }

    /** Return null for absent or damaged records. Callers must not silently substitute another voice. */
    fun load(slot: String): Reference? {
        val target = file(slot)
        return runCatching { target.inputStream().use { readRecord(readBounded(it, MAX_WAVE)) } }.getOrNull()
    }

    fun remove(slot: String): Boolean {
        val target = file(slot)
        return !target.exists() || target.delete()
    }

    private fun file(slot: String): File {
        require(slot in IDS) { "Unknown reference slot" }
        return File(root, "$slot.ref")
    }

    companion object {
        val IDS = (1..5).map { "M$it" } + (1..5).map { "F$it" }
        private const val MAX_WAVE = 600_000
        private const val MAGIC = 0x45475231 // EGR1

        private fun readBounded(input: InputStream, max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(n > 0 && n <= max - out.size()) { "Reference file too large or invalid" }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        internal fun decodeWave(bytes: ByteArray): Pair<Int, ShortArray> {
            require(bytes.size in 44..MAX_WAVE) { "Invalid WAV length" }
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun tag() = ByteArray(4).also { b.get(it) }.toString(Charsets.US_ASCII)
            require(tag() == "RIFF")
            require(b.int.toLong() == bytes.size.toLong() - 8 && tag() == "WAVE")
            var rate = 0
            var pcm: ShortArray? = null
            while (b.remaining() >= 8) {
                val kind = tag()
                val size = b.int
                require(size >= 0 && size.toLong() + (size and 1) <= b.remaining().toLong()) { "Truncated WAV chunk" }
                val end = b.position() + size + (size and 1)
                when (kind) {
                    "fmt " -> {
                        require(rate == 0 && size >= 16 && b.short.toInt() == 1 && b.short.toInt() == 1) {
                            "Use mono PCM WAV"
                        }
                        rate = b.int
                        require(rate in 8000..48000 && b.int == rate * 2 && b.short.toInt() == 2 &&
                            b.short.toInt() == 16) { "Use 16-bit mono PCM WAV at 8–48 kHz" }
                    }
                    "data" -> {
                        require(pcm == null && rate != 0 && size % 2 == 0)
                        require(size / 2 in rate..rate * 5) { "Reference must be 1–5 seconds" }
                        pcm = ShortArray(size / 2) { b.short }
                    }
                }
                b.position(end)
            }
            require(!b.hasRemaining())
            val audio = requireNotNull(pcm)
            validate(rate, audio)
            return rate to audio
        }

        private fun validate(rate: Int, pcm: ShortArray) {
            require(rate in 8000..48000 && pcm.size in rate..rate * 5)
            val mean = pcm.sumOf { it.toDouble() } / pcm.size
            val variance = pcm.sumOf { val x = (it - mean) / 32768.0; x * x } / pcm.size
            val clipped = pcm.count { it.toInt() <= -32760 || it.toInt() >= 32760 }
            require(variance >= 0.000001 && clipped <= pcm.size / 20) { "Reference is silent or heavily clipped" }
        }

        private fun encode(rate: Int, pcm: ShortArray, transcript: String): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(MAGIC); out.writeInt(rate); out.writeUTF(transcript)
                out.writeInt(pcm.size); pcm.forEach { out.writeShort(it.toInt()) }
            }
            return bytes.toByteArray()
        }

        private fun readRecord(bytes: ByteArray): Reference = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == MAGIC)
            val rate = input.readInt()
            val words = input.readUTF()
            require(words.isNotBlank() && '\u0000' !in words && words.toByteArray(Charsets.UTF_8).size <= 4096)
            val count = input.readInt()
            require(rate in 8000..48000 && count in rate..rate * 5 && input.available() == count * 2)
            val pcm = ShortArray(count) { input.readShort() }
            validate(rate, pcm)
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            Reference(rate, pcm, words, fingerprint)
        }
    }
}
