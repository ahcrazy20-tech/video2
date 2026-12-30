package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubVoice
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Best-effort checkpoint of raw local speech. The timeline is still rendered in order, with its original timing.
 * The application's cache directory survives normal cancellation/restart (Android may reclaim it under storage pressure).
 * The complete voice identity, line text and slot form the key, so changing any of them cannot replay a stale take.
 */
internal class LocalDubTakes(private val directory: File, private val identity: String,
                             private val maxBytes: Long = 256L * 1024 * 1024) {
    private var bytes = directory.listFiles().orEmpty().sumOf { it.length() }

    private fun valid(file: File, hint: SpeechPcmHint, check: () -> Unit): Boolean = try {
        readSpeechWav(file, hint, check).samples.any { it != 0.toShort() }
    } catch (_: IOException) { false } catch (_: DubFailure) { false }

    suspend fun get(line: DubLine, output: File, synthesize: suspend (DubLine, File) -> SpeechPcmHint): SpeechPcmHint =
        get(line, output, "", synthesize)

    /** Multi-speaker runs share one storage budget, while each cue is keyed by its actual voice. */
    suspend fun get(line: DubLine, output: File, voiceVariant: String, synthesize: suspend (DubLine, File) -> SpeechPcmHint): SpeechPcmHint {
        val context = currentCoroutineContext()
        val check = { context.ensureActive() }
        check()
        val key = if (voiceVariant.isEmpty()) digest(identity, line.number.toString(), line.start.toString(), line.end.toString(), line.text)
            else digest(identity, line.number.toString(), line.start.toString(), line.end.toString(), line.text, voiceVariant)
        for (hint in SpeechPcmHint.entries) {
            val file = File(directory, "$key.${hint.name}.wav")
            if (!file.isFile) continue
            if (valid(file, hint, check)) {
                try {
                    file.copyTo(output, overwrite = true)
                    check()
                    return hint
                } catch (_: IOException) { /* Retry through the voice when the checkpoint cannot be read. */ }
            } else {
                val size = file.length()
                if (file.delete()) bytes = (bytes - size).coerceAtLeast(0)
            }
        }
        val hint = synthesize(line, output)
        check()
        val size = output.length()
        if (size in 1..(maxBytes - bytes) && valid(output, hint, check)) {
            // Publish only a complete take. Losing the checkpoint must not interrupt the actual render.
            try {
                if (directory.isDirectory || directory.mkdirs()) {
                    val temp = File.createTempFile("take-", ".part", directory)
                    try {
                        output.copyTo(temp, overwrite = true)
                        check()
                        if (temp.renameTo(File(directory, "$key.${hint.name}.wav"))) bytes += size
                    } finally { temp.delete() }
                }
            } catch (_: IOException) { /* A full cache should not stop dubbing. */ }
        }
        return hint
    }

    companion object {
        private fun digest(vararg parts: String): String {
            val hash = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                val raw = part.toByteArray(Charsets.UTF_8)
                hash.update(raw.size.toString().toByteArray(Charsets.US_ASCII))
                hash.update(':'.code.toByte())
                hash.update(raw)
            }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }

        fun clear(cacheDir: File, videoId: String) { File(File(cacheDir, "local-dub-takes"), digest(videoId)).deleteRecursively() }

        fun forVideo(cacheDir: File, videoId: String, voice: DubVoice, engine: String?): LocalDubTakes =
            LocalDubTakes(File(File(cacheDir, "local-dub-takes"), digest(videoId)),
                digest("local-take-v1", voice.provider.id, voice.id, voice.tag, engine.orEmpty()))
    }
}
