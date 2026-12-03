package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import java.net.URI
import java.util.Locale

/** A subtitle file the page offers: [format] is "vtt", "srt" or "hls" (a playlist of WebVTT pieces). [lang] is a short code or "". */
data class SubtitleTrack(val url: String, val lang: String, val label: String, val format: String) {
    /** What the list shows: the language's own name when we know it, else the page's label, else the file name. */
    fun title(ar: Boolean): String = SubtitleTracks.languageName(lang, ar) ?: label.ifBlank { url.substringAfterLast('/').substringBefore('?').take(40) }
}

/** Finding, reading and choosing subtitle tracks captured from a page. Pure code, no network. */
object SubtitleTracks {
    private val names = mapOf(
        "ar" to ("العربية" to "Arabic"), "en" to ("الإنجليزية" to "English"), "fr" to ("الفرنسية" to "French"), "es" to ("الإسبانية" to "Spanish"),
        "de" to ("الألمانية" to "German"), "it" to ("الإيطالية" to "Italian"), "pt" to ("البرتغالية" to "Portuguese"), "tr" to ("التركية" to "Turkish"),
        "ru" to ("الروسية" to "Russian"), "hi" to ("الهندية" to "Hindi"), "ja" to ("اليابانية" to "Japanese"), "ko" to ("الكورية" to "Korean"),
        "zh" to ("الصينية" to "Chinese"), "fa" to ("الفارسية" to "Persian"), "ur" to ("الأردية" to "Urdu"), "id" to ("الإندونيسية" to "Indonesian"),
        "nl" to ("الهولندية" to "Dutch"), "pl" to ("البولندية" to "Polish"), "he" to ("العبرية" to "Hebrew"), "sv" to ("السويدية" to "Swedish"),
    )

    fun languageName(lang: String, ar: Boolean): String? = names[lang]?.let { if (ar) it.first else it.second }

    /** "en-US", "pt_BR", "EN" → "en"; anything that is not a language code → "". */
    fun normalizeLang(code: String?): String {
        val base = code.orEmpty().trim().lowercase(Locale.ROOT).split('-', '_').firstOrNull().orEmpty()
        return if (base.matches(Regex("[a-z]{2,3}"))) base else ""
    }

    /** A language guess from a file URL such as ".../subs/en.vtt", "movie.ar.srt", "?lang=fr" or "captions_es.vtt". */
    fun guessLang(url: String): String {
        Regex("[?&](?:lang|language|hl|locale|srclang)=([A-Za-z_-]{2,8})").find(url)?.let { normalizeLang(it.groupValues[1]).takeIf(String::isNotEmpty)?.let { l -> return l } }
        val file = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringBeforeLast('.', "")
        val tokens = file.split('.', '_', '-').filter { it.isNotEmpty() }
        tokens.asReversed().forEach { t -> if (t.lowercase(Locale.ROOT) in names) return t.lowercase(Locale.ROOT) }
        return ""
    }

    fun formatOf(url: String, mime: String? = null): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        val type = mime.orEmpty().lowercase(Locale.ROOT)
        // Some sites serve captions from an endpoint with no extension: "?format=vtt", "&fmt=srt".
        val asked = Regex("[?&](?:format|fmt|ext|type|output)=(vtt|webvtt|srt|ttml|dfxp)(?:&|#|$)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        return when {
            path.endsWith(".vtt") || "text/vtt" in type || asked == "vtt" || asked == "webvtt" -> "vtt"
            path.endsWith(".srt") || "subrip" in type || "x-srt" in type || asked == "srt" -> "srt"
            path.endsWith(".ttml") || path.endsWith(".dfxp") || "ttml" in type || "ttaf" in type || asked == "ttml" || asked == "dfxp" -> "ttml"
            path.endsWith(".m3u8") || "mpegurl" in type -> "hls"
            else -> null
        }
    }

    /** Builds a track from what the page reported; the language falls back to the URL, the format to the URL's extension. */
    fun fromReport(url: String, lang: String?, label: String?, mime: String? = null): SubtitleTrack? {
        val format = formatOf(url, mime) ?: return null
        val code = normalizeLang(lang).ifEmpty { guessLang(url) }
        return SubtitleTrack(url, code, label.orEmpty().trim().take(60), format)
    }

    /** Subtitle renditions of an HLS master playlist ("#EXT-X-MEDIA:TYPE=SUBTITLES"), with absolute URLs. */
    fun hlsMasterSubtitles(master: String, baseUrl: String): List<SubtitleTrack> =
        master.lineSequence().filter { it.startsWith("#EXT-X-MEDIA:") && "TYPE=SUBTITLES" in it }.mapNotNull { line ->
            fun attr(name: String) = Regex("(?:^|[:,])$name=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
            val uri = attr("URI") ?: return@mapNotNull null
            val abs = runCatching { URI(baseUrl).resolve(uri).toString() }.getOrNull() ?: return@mapNotNull null
            SubtitleTrack(abs, normalizeLang(attr("LANGUAGE")), attr("NAME").orEmpty(), "hls")
        }.toList()

    /** The WebVTT pieces of an HLS subtitle playlist, as absolute URLs in order. */
    fun hlsSegmentUrls(playlist: String, baseUrl: String): List<String> =
        playlist.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { runCatching { URI(baseUrl).resolve(it).toString() }.getOrNull() }.toList()

    private fun vttTime(raw: String): Double? {
        val p = raw.trim().replace(',', '.').split(':')
        if (p.size !in 2..3) return null
        val nums = p.map { it.toDoubleOrNull() ?: return null }
        return if (nums.size == 3) nums[0] * 3600 + nums[1] * 60 + nums[2] else nums[0] * 60 + nums[1]
    }

    private fun clean(text: String): String = text.replace(Regex("<[^>]*>"), "")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&quot;", "\"")
        .lines().joinToString("\n") { it.trim() }.trim()

    /** WebVTT → cues. Header, NOTE/STYLE/REGION blocks, cue ids and cue settings are dropped; tags are stripped. */
    fun parseVtt(text: String): List<SubCue> {
        val cues = ArrayList<SubCue>()
        for (block in text.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n').split(Regex("\n\\s*\n"))) {
            val lines = block.lines()
            val at = lines.indexOfFirst { "-->" in it }
            if (at < 0 || lines.first().startsWith("NOTE") || lines.first().startsWith("STYLE") || lines.first().startsWith("REGION")) continue
            val parts = lines[at].split("-->")
            val start = vttTime(parts[0]) ?: continue
            val end = vttTime(parts[1].trim().substringBefore(' ')) ?: continue
            val body = clean(lines.drop(at + 1).joinToString("\n"))
            if (body.isNotEmpty() && end > start) cues += SubCue(cues.size, start, end, original = body)
        }
        return cues
    }

    private fun ttmlTime(raw: String): Double? {
        val t = raw.trim()
        Regex("^([0-9.]+)(ms|s|m|h)$").find(t)?.let {
            val n = it.groupValues[1].toDoubleOrNull() ?: return null
            return when (it.groupValues[2]) { "ms" -> n / 1000; "s" -> n; "m" -> n * 60; else -> n * 3600 }
        }
        val p = t.split(':')
        if (p.size != 3) return null
        val nums = p.map { it.toDoubleOrNull() ?: return null }
        return nums[0] * 3600 + nums[1] * 60 + nums[2]
    }

    /** TTML / DFXP (clock or offset times, <br/> as a line break) to cues. Frame and tick times are not understood. */
    fun parseTtml(text: String): List<SubCue> {
        val cues = ArrayList<SubCue>()
        Regex("<p\\b([^>]*)>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(text).forEach { m ->
            fun attr(name: String) = Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']").find(m.groupValues[1])?.groupValues?.get(1)
            val start = attr("begin")?.let(::ttmlTime) ?: return@forEach
            val end = attr("end")?.let(::ttmlTime) ?: attr("dur")?.let(::ttmlTime)?.let { start + it } ?: return@forEach
            val body = clean(m.groupValues[2].replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n"))
            if (body.isNotEmpty() && end > start) cues += SubCue(cues.size, start, end, original = body)
        }
        return cues
    }

    /** SRT, WebVTT or TTML text (told apart by the header) to cues. */
    fun parse(text: String): List<SubCue> {
        val head = text.trimStart('\uFEFF', ' ', '\n', '\r')
        return when {
            head.startsWith("WEBVTT") -> parseVtt(text)
            head.startsWith("<") && Regex("<(?:[\\w-]+:)?tt[\\s>]", RegexOption.IGNORE_CASE).containsMatchIn(head.take(2000)) -> parseTtml(text)
            else -> SrtCodec.parse(text)
        }
    }

    /** A subtitle link the user pasted: a known file type, or else any http link taken as WebVTT. */
    fun fromManual(url: String): SubtitleTrack? {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) return null
        return fromReport(u, null, null) ?: SubtitleTrack(u, guessLang(u), "", "vtt")
    }

    /** Joins the cues of several HLS pieces: sorted by start, exact repeats (a cue split across pieces) dropped. */
    fun mergePieces(pieces: List<List<SubCue>>): List<SubCue> =
        pieces.flatten().sortedBy { it.startSec }.distinctBy { Triple(it.startSec, it.endSec, it.original) }
            .mapIndexed { i, c -> c.copy(index = i) }

    /** Tracks to download when the user has not chosen: Arabic and English if offered, else the first one. */
    fun defaultSelection(tracks: List<SubtitleTrack>): Set<String> {
        val wanted = tracks.filter { it.lang == "ar" || it.lang == "en" }.groupBy { it.lang }.values.map { it.first().url }
        return (wanted.ifEmpty { tracks.take(1).map { it.url } }).toSet()
    }

    /** File keys for the chosen tracks: the language code, with "-2", "-3"... when a language comes twice. */
    fun keysFor(tracks: List<SubtitleTrack>): List<String> {
        val seen = HashMap<String, Int>()
        return tracks.map { t ->
            val base = t.lang.ifEmpty { "und" }
            val n = seen.merge(base, 1, Int::plus)!!
            if (n == 1) base else "$base-$n"
        }
    }
}
