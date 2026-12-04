package com.ahcrazy.video2.data

import java.io.File
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A downloaded HLS video is a folder (index.m3u8 + video.m3u8 / audio.m3u8 + many segments). The platform
 * extractors read single files, not playlists, so before transcribing we join the segments (with the fMP4
 * init part, and after decrypting plain AES-128) into one file. When the audio is a separate rendition
 * (audio.m3u8) only that is joined, which keeps the file small. Nothing in the library is changed.
 */
internal object HlsAudioJoin {
    private val attr = Regex("(?:^|,)\\s*([A-Z0-9-]+)\\s*=\\s*(\"[^\"]*\"|[^,]*)")
    private const val AUDIO_PREFIX = "hls-audio."
    private const val VIDEO_PREFIX = "hls-video."

    fun isPlaylist(file: File) = file.extension.equals("m3u8", ignoreCase = true)

    /** The file to read audio from: [source] itself unless it is a playlist, then the joined file kept in [dir]. */
    fun resolve(source: File, dir: File, check: () -> Unit): File = resolve(source, dir, false, check)

    /** [video] true joins the picture rendition (for export); false joins the sound (for transcription and dubbing). */
    fun resolve(source: File, dir: File, video: Boolean, check: () -> Unit): File {
        val prefix = if (video) VIDEO_PREFIX else AUDIO_PREFIX
        if (!isPlaylist(source)) return source
        if (!source.isFile) throw IllegalStateException("ملف قائمة HLS مش موجود. نزّل الفيديو تاني.")
        dir.mkdirs()
        dir.listFiles { f -> f.name.startsWith(prefix) && !f.name.endsWith(".part") }
            ?.firstOrNull { it.length() > 0 && it.lastModified() >= source.lastModified() }?.let { return it }
        val playlist = pick(source, video)
        val folder = playlist.absoluteFile.parentFile ?: throw IllegalStateException("مجلد HLS مش موجود.")
        val items = parse(playlist.readText(), folder)
        if (items.segments.isEmpty()) throw IllegalStateException("قائمة HLS فاضية — مفيش أجزاء صوت نقرأها.")
        val out = File(dir, prefix + items.extension)
        val part = File(dir, out.name + ".part").also { it.delete() }
        try {
            FileOutputStream(part).use { sink ->
                var writtenInit: File? = null
                items.segments.forEach { seg ->
                    check()
                    if (seg.init != null && seg.init != writtenInit) {
                        seg.init.inputStream().use { it.copyTo(sink) }
                        writtenInit = seg.init
                    }
                    val key = seg.key
                    if (key == null) seg.file.inputStream().use { it.copyTo(sink) }
                    else {
                        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.bytes, "AES"), IvParameterSpec(key.iv(seg.sequence)))
                        CipherInputStream(seg.file.inputStream(), cipher).use { it.copyTo(sink) }
                    }
                }
            }
            if (part.length() <= 0 || !part.renameTo(out)) throw IllegalStateException("تعذّر تجهيز صوت قائمة HLS.")
        } finally { part.delete() }
        return out
    }

    /** index.m3u8 may be a master that points to audio.m3u8 (separate sound) and video.m3u8. */
    private fun pick(index: File, video: Boolean): File {
        val text = index.readText()
        val folder = index.absoluteFile.parentFile
        val isMaster = text.lines().any { it.trim().startsWith("#EXT-X-STREAM-INF") }
        if (!isMaster) return index
        (if (video) listOf("video.m3u8", "audio.m3u8") else listOf("audio.m3u8", "video.m3u8")).forEach { name ->
            File(folder, name).takeIf { it.isFile && it.length() > 0 }?.let { return it }
        }
        throw IllegalStateException("قائمة HLS الرئيسية مفيهاش مسار صوت أو فيديو محفوظ.")
    }

    private class Key(val bytes: ByteArray, val explicitIv: ByteArray?) {
        fun iv(sequence: Long): ByteArray = explicitIv ?: ByteArray(16).also { iv ->
            for (i in 0 until 8) iv[15 - i] = (sequence shr (8 * i)).toByte()
        }
    }
    private class Segment(val file: File, val init: File?, val key: Key?, val sequence: Long)
    private class Parsed(val segments: List<Segment>, val extension: String)

    private fun parse(text: String, folder: File): Parsed {
        val root = folder.canonicalFile
        fun local(name: String): File {
            val f = File(root, name.substringBefore('?')).canonicalFile
            if (f.parentFile != root) throw IllegalStateException("قائمة HLS فيها مسار غير آمن.")
            if (!f.isFile || f.length() == 0L) throw IllegalStateException("جزء من الفيديو ناقص (${f.name}). نزّله تاني.")
            return f
        }
        val out = ArrayList<Segment>()
        var sequence = 0L
        var init: File? = null
        var key: Key? = null
        var fragmented = false
        var ext = "ts"
        for (raw in text.lines()) {
            val line = raw.trim().trimStart('\uFEFF')
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                line.startsWith("#EXT-X-MAP:") -> { init = local(attrs(line)["URI"] ?: continue); fragmented = true }
                line.startsWith("#EXT-X-KEY:") -> {
                    val a = attrs(line)
                    key = when (a["METHOD"]?.uppercase()) {
                        null, "NONE" -> null
                        "AES-128" -> {
                            val bytes = local(a["URI"] ?: throw IllegalStateException("مفتاح الفيديو ناقص.")).readBytes()
                            if (bytes.size != 16) throw IllegalStateException("مفتاح الفيديو تالف.")
                            val iv = a["IV"]?.removePrefix("0x")?.removePrefix("0X")?.padStart(32, '0')?.let { hex ->
                                ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                            }
                            Key(bytes, iv)
                        }
                        else -> throw IllegalStateException("الفيديو ده مشفر بطريقة مش مدعومة، مش ممكن نستخرج صوته.")
                    }
                }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    val f = local(line)
                    if (out.isEmpty()) ext = when (f.extension.lowercase()) {
                        "aac" -> "aac"; "mp3" -> "mp3"; "ac3" -> "ac3"; "ec3" -> "ec3"
                        "m4s", "mp4", "cmfv", "cmfa" -> "mp4"
                        else -> if (fragmented) "mp4" else "ts"
                    }
                    out += Segment(f, init, key, sequence + out.size)
                }
            }
        }
        if (fragmented && ext == "ts") ext = "mp4"
        return Parsed(out, ext)
    }

    private fun attrs(line: String) = attr.findAll(line.substringAfter(':'))
        .associate { it.groupValues[1] to it.groupValues[2].trim().removeSurrounding("\"") }
}
