package com.ahcrazy.video2.core.dubbing

import org.json.JSONObject
import java.io.File

/** Groups episodes of one show: the title without episode numbers, quality tags and brackets. Null for titles too short to trust. */
internal object SeriesKey {
    private val brackets = Regex("""[\[(【{][^\])】}]*[\])】}]""")
    private val episode = Regex("""(?i)\b(s\d{1,2}\s*e\d{1,3}|season\s*\d+|episode\s*\d+|ep\.?\s*\d+|e\d{1,3})\b|الحلقة\s*\d*|حلقة\s*\d*|الموسم\s*\d*|موسم\s*\d*""")
    private val tags = Regex("""(?i)\b(720p|1080p|2160p|480p|4k|hd|fhd|web[- ]?dl|webrip|bluray|hdtv|x26[45]|hevc|aac|dubbed|مترجم|مدبلج)\b""")
    private val digits = Regex("""\d+""")
    private val separators = Regex("""[\s._\-–—:|/]+""")

    fun of(title: String): String? {
        val cleaned = com.ahcrazy.video2.core.util.MagicQuery.normalizeDigits(title).lowercase().replace(brackets, " ").replace(episode, " ").replace(tags, " ").replace(digits, " ")
            .replace(separators, " ").trim()
        return cleaned.takeIf { it.length >= 4 }
    }
}

/**
 * What the user chose for the voices of one show, remembered by the kind of speaker (gender and sound), because speaker numbers
 * do not carry from one video to the next. A later episode starts with those voices instead of the automatic ones.
 */
internal class SeriesVoices(private val file: File) {
    private fun load(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    fun learn(title: String, direction: GeminiDirection) {
        val key = SeriesKey.of(title) ?: return
        val picks = direction.cast.filter { it.overridden && it.register != GeminiRegister.UNKNOWN }
        if (picks.isEmpty()) return
        runCatching {
            val all = load()
            val show = all.optJSONObject(key) ?: JSONObject()
            picks.forEach { show.put("${it.register.name}|${it.trait.name}", it.preset.name) }
            all.put(key, show)
            // Keep only the 40 most recently touched shows.
            val names = all.keys().asSequence().toList()
            if (names.size > 40) names.filter { it != key }.take(names.size - 40).forEach(all::remove)
            file.parentFile?.mkdirs()
            file.writeText(all.toString())
        }
    }

    fun forTitle(title: String): Map<Pair<GeminiRegister, GeminiTrait>, String> {
        val key = SeriesKey.of(title) ?: return emptyMap()
        val show = load().optJSONObject(key) ?: return emptyMap()
        return show.keys().asSequence().mapNotNull { k ->
            val (r, t) = k.split('|').takeIf { it.size == 2 } ?: return@mapNotNull null
            val register = GeminiRegister.entries.firstOrNull { it.name == r } ?: return@mapNotNull null
            val trait = GeminiTrait.entries.firstOrNull { it.name == t } ?: return@mapNotNull null
            (register to trait) to show.optString(k)
        }.toMap()
    }
}

/** Gives speakers the voice remembered for their kind, when it is free and of the same gender. Never marks it as a manual choice. */
internal fun GeminiDirection.withSeriesVoices(learned: Map<Pair<GeminiRegister, GeminiTrait>, String>): GeminiDirection {
    if (learned.isEmpty()) return this
    // Assign learned voices together, including swaps. Manual and unknown voices stay reserved.
    val fixed = cast.filter { it.overridden || it.register == GeminiRegister.UNKNOWN }
    val used = fixed.map { it.preset.name }.toMutableSet()
    val movable = cast.filterNot { it in fixed }
    val chosen = mutableMapOf<Int, GeminiPreset>()
    fun desired(c: GeminiCharacter) = geminiPresets.firstOrNull {
        it.register == c.register && it.name == learned[c.register to c.trait]
    }
    for (c in movable.sortedByDescending { desired(it) == it.preset }) {
        val preset = desired(c) ?: continue
        if (used.add(preset.name)) chosen[c.id] = preset
    }
    for (c in movable) {
        if (c.id !in chosen && used.add(c.preset.name)) chosen[c.id] = c.preset
    }
    return copy(cast = cast.map { c ->
        if (c in fixed) c else {
            val voice = chosen[c.id] ?: cast.firstOrNull {
                it.preset.register == c.register && it.preset.name !in used
            }?.preset ?: presetsFor(c.register, c.trait).firstOrNull { it.name !in used } ?: c.preset
            used.add(voice.name)
            c.copy(preset = voice)
        }
    })
}
