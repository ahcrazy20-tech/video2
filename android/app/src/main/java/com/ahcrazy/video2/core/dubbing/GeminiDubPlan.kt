package com.ahcrazy.video2.core.dubbing

private const val GEMINI_MAX_TEXT = 1_200
internal const val GEMINI_SCENE_FRAMES = 55L * DUB_SAMPLE_RATE
private const val SCENE_CUES = 32
private const val SCENE_CONTEXT = DUB_SAMPLE_RATE * 3L / 4

/** Presentation of a stock dubbing voice, not the identity or gender of a person. */
internal enum class GeminiRegister { MASCULINE, FEMININE, UNKNOWN }
internal data class GeminiPreset(val name: String, val register: GeminiRegister)

// Google AI's prebuilt voice catalog. Keep enough of each register for an all-male or all-female cast.
internal val geminiPresets = listOf(
    GeminiRegister.MASCULINE to listOf("Puck", "Charon", "Achird", "Orus", "Iapetus", "Algieba", "Fenrir", "Schedar"),
    GeminiRegister.FEMININE to listOf("Kore", "Aoede", "Sulafat", "Leda", "Despina", "Zephyr", "Gacrux", "Erinome")
).flatMap { (register, names) -> names.map { GeminiPreset(it, register) } }

internal enum class GeminiTone(val style: String) {
    NATURAL(""), QUESTIONING("natural questioning inflection"), WARM("warm and friendly"),
    HAPPY("cheerful and smiling"), EXCITED("excited, lively emphasis"), SURPRISED("audibly surprised"),
    SAD("subdued and sad"), ANGRY("tense and angry"), AFRAID("anxious and hesitant"),
    WHISPERED("whispered"), URGENT("urgent and brisk"), SARCASTIC("dry and sarcastic"),
}

internal enum class GeminiReaction(val tag: String, vararg val caption: String) {
    LAUGH("<laugh>", "laugh", "laughs", "laughing", "laughter", "ضحك", "ضحكة"),
    CHUCKLE("<chuckle>", "chuckle", "chuckles", "ضحك خفيف"),
    SIGH("<sigh>", "sigh", "sighs", "تنهد", "تنهيدة"),
    GASP("<gasp>", "gasp", "gasps", "شهقة"),
    COUGH("<cough>", "cough", "coughs", "سعال", "كحة"),
    SOB("<sob>", "sob", "sobs", "sobbing", "بكاء"),
    YAWN("<yawn>", "yawn", "yawns", "تثاؤب"),
}

internal data class GeminiPerformance(val tone: GeminiTone = GeminiTone.NATURAL,
                                      val reaction: GeminiReaction? = null, val reactionFirst: Boolean = false)
internal data class GeminiSpeechWord(val label: String, val start: Long, val end: Long)
internal data class GeminiMatch(val speaker: Int, val uncertain: Boolean, val estimated: Boolean = false)
internal data class GeminiAttribution(val matches: Map<Int, GeminiMatch>, val speakers: List<Int>,
                                     val unlinked: Set<Int> = emptySet())
/** How a voice SOUNDS (never who the person is). Used only to pick the stock voice that fits best within its register. */
internal enum class GeminiTrait { NEUTRAL, YOUTHFUL, MATURE, STERN, WARM, LIVELY,
    /** The voice of a child (high, light). Gemini's stock voices are all adult, so the speech style asks for a child's way of speaking. */
    CHILDLIKE,
    /** The voice of an old person (slow, thin or husky). */
    ELDERLY }

// Stock voices that suit each sound, best first. Gender stays decided by the register; this only orders the pool.
private val traitVoices: Map<Pair<GeminiRegister, GeminiTrait>, List<String>> = mapOf(
    (GeminiRegister.MASCULINE to GeminiTrait.YOUTHFUL) to listOf("Puck", "Fenrir", "Achird"),
    (GeminiRegister.MASCULINE to GeminiTrait.MATURE) to listOf("Charon", "Schedar", "Iapetus"),
    (GeminiRegister.MASCULINE to GeminiTrait.STERN) to listOf("Orus", "Charon", "Algieba"),
    (GeminiRegister.MASCULINE to GeminiTrait.WARM) to listOf("Achird", "Algieba", "Schedar"),
    (GeminiRegister.MASCULINE to GeminiTrait.LIVELY) to listOf("Fenrir", "Puck", "Orus"),
    (GeminiRegister.FEMININE to GeminiTrait.YOUTHFUL) to listOf("Leda", "Aoede", "Zephyr"),
    (GeminiRegister.FEMININE to GeminiTrait.MATURE) to listOf("Gacrux", "Despina", "Erinome"),
    (GeminiRegister.FEMININE to GeminiTrait.STERN) to listOf("Kore", "Erinome", "Gacrux"),
    (GeminiRegister.FEMININE to GeminiTrait.WARM) to listOf("Sulafat", "Despina", "Aoede"),
    (GeminiRegister.FEMININE to GeminiTrait.LIVELY) to listOf("Zephyr", "Aoede", "Leda"),
    // The lightest, brightest stock voices for a child; the deepest and calmest for an old person.
    (GeminiRegister.MASCULINE to GeminiTrait.CHILDLIKE) to listOf("Puck", "Fenrir", "Achird"),
    (GeminiRegister.FEMININE to GeminiTrait.CHILDLIKE) to listOf("Leda", "Zephyr", "Aoede"),
    (GeminiRegister.MASCULINE to GeminiTrait.ELDERLY) to listOf("Charon", "Iapetus", "Schedar"),
    (GeminiRegister.FEMININE to GeminiTrait.ELDERLY) to listOf("Gacrux", "Despina", "Erinome"),
)

/**
 * What the speech style says about a speaker whose voice sounds like a child or an old person (empty for every other voice). The stock
 * voices are all adult voices: the style is what makes them speak the way a child or an old person speaks. It describes how the voice
 * sounds, never who the person is.
 */
internal fun personaStyle(trait: GeminiTrait?): String = when (trait) {
    GeminiTrait.CHILDLIKE -> "in the voice of a young child: light, high and playful"
    GeminiTrait.ELDERLY -> "in the voice of an elderly person: slower, a little thin and husky"
    else -> ""
}

/** The persona phrase and the tone or director's note as one speech style (either may be empty). */
internal fun joinStyle(persona: String, note: String): String = listOf(persona, note).filter { it.isNotBlank() }.joinToString(", ")

/** The voice trait of the speaker of [cue], when the cast has one for them. */
internal fun GeminiDirection.traitOfCue(cue: Int): GeminiTrait? =
    matches[cue]?.speaker?.let { id -> cast.firstOrNull { it.id == id }?.trait }

/** The stock voices of [register], those that fit [trait] first (in order), the rest after them in catalog order. */
internal fun presetsFor(register: GeminiRegister, trait: GeminiTrait): List<GeminiPreset> {
    val pool = geminiPresets.filter { it.register == register }
    val order = traitVoices[register to trait].orEmpty()
    return pool.sortedBy { p -> order.indexOf(p.name).let { if (it < 0) Int.MAX_VALUE else it } }
}

internal data class GeminiCharacter(val id: Int, val register: GeminiRegister, val preset: GeminiPreset,
                                   val overridden: Boolean = false, val unlinked: Boolean = false,
                                   val trait: GeminiTrait = GeminiTrait.NEUTRAL)
internal data class GeminiDirection(val cast: List<GeminiCharacter>, val matches: Map<Int, GeminiMatch>,
                                    val performance: Map<Int, GeminiPerformance>, val skippedScenes: Int = 0) {
    val uncertainCount: Int get() = matches.count { it.value.uncertain }
    val estimatedCount: Int get() = matches.count { it.value.estimated }

    private val voicesBySpeaker = cast.associate { it.id to it.preset }
    fun voiceFor(cue: Int): GeminiPreset = voicesBySpeaker.getValue(matches.getValue(cue).speaker)

    fun withVoice(speaker: Int, voice: GeminiPreset): GeminiDirection = copy(cast = cast.map {
        if (it.id == speaker) it.copy(preset = voice, overridden = true) else it
    })

    fun withSpeaker(cue: Int, speaker: Int): GeminiDirection {
        if (cue !in matches || cast.none { it.id == speaker }) return this
        val previous = matches.getValue(cue)
        return copy(matches = matches + (cue to GeminiMatch(speaker, false)),
            // Delivery intended for a different person must not be copied onto this one.
            performance = if (previous.speaker == speaker) performance else performance - cue)
    }

    /** User confirms two independently detected groups are the same speaker. Keep each cue's delivery. */
    fun mergeSpeaker(from: Int, into: Int): GeminiDirection {
        if (from == into || from !in voicesBySpeaker || into !in voicesBySpeaker) return this
        return copy(cast = cast.filterNot { it.id == from }, matches = matches.mapValues { (_, match) ->
            if (match.speaker == from) match.copy(speaker = into) else match
        })
    }

    /** Prefer a short exchange to the first monologue. The full track keeps the original start frames. */
    fun preview(plan: DubPlan): DubPlan {
        val maxSpan = 15L * DUB_SAMPLE_RATE
        var best = emptyList<DubLine>()
        var bestScore = -1
        for ((index, first) in plan.lines.withIndex()) {
            if (first.end - first.start > maxSpan) continue
            val window = plan.lines.subList(index, plan.lines.size).asSequence().takeWhile { it.start < first.start + maxSpan }
                .filter { it.end <= first.start + maxSpan }.take(4).toList()
            val voices = window.mapNotNull { matches[it.number]?.takeUnless(GeminiMatch::uncertain)?.speaker }.distinct().size
            val acting = window.any { performance[it.number]?.let { p -> p.reaction != null || p.tone != GeminiTone.NATURAL } == true }
            val score = voices * 10 + (if (acting) 5 else 0) + window.size
            if (score > bestScore) { best = window; bestScore = score }
        }
        if (best.isEmpty()) return plan.preview()
        val from = best.first().start
        return DubPlan(best.map { it.copy(start = it.start - from, end = it.end - from) }, best.maxOf { it.end } - from, from)
    }
}

internal data class GeminiOptions(val allowAudio: Boolean, val allowText: Boolean, val egyptianArabic: Boolean,
                                  val reactions: Boolean = true, val allowModelFallback: Boolean = true,
                                  /** Speech speed-up: how many (key, model) lanes run at once, which speech models, and one-model-per-speaker. */
                                  val parallelLanes: Int = 40, val speechFlash: Boolean = true, val speechLite: Boolean = true, val speech31: Boolean = false, val speech25: Boolean = false,
                                  val mixModels: Boolean = false,
                                  /** What to do when Gemini's speech quota runs out part-way: hand over to a backup voice now, or wait and retry Gemini. */
                                  val quotaMode: QuotaMode = QuotaMode.SWITCH, val quotaWaitMinutes: Int = DEFAULT_QUOTA_WAIT_MINUTES) {
    val consented: Boolean get() = allowAudio && allowText
    val language: String? get() = if (egyptianArabic) "ar-EG" else null
}

/** The model may direct delivery, but cannot supply dialogue, choose endpoint/voice IDs, or change cue timing. */
internal data class GeminiTake(val voice: String, val text: String, val style: String, val language: String?)
private val subtitleFormatting = Regex("</?(?:b|i|u|s|font)(?:\\s[^<>]*)?>", RegexOption.IGNORE_CASE)
private val whitespace = Regex("\\s+")

private fun standaloneReaction(text: String): GeminiReaction? {
    val note = text.trim().let {
        if (it.startsWith('[') && it.endsWith(']') || it.startsWith('(') && it.endsWith(')'))
            it.substring(1, it.length - 1).trim().lowercase() else return null
    }
    return GeminiReaction.entries.firstOrNull { note in it.caption }
}

private fun speechText(text: String): String = Pronunciation.apply(text.replace(subtitleFormatting, "").replace(whitespace, " ").trim())
    // Only allow our own vocal tags and backchannel syntax in TTS. The saved SRT itself is untouched.
    .replace('<', '‹').replace('>', '›').replace('|', '｜')

internal fun validateGeminiPlan(plan: DubPlan) {
    plan.lines.forEach {
        if (it.text.length > GEMINI_MAX_TEXT) throw DubFailure(DubIssue.CUE_TOO_LONG, it.number)
        if (speechText(it.text).isBlank()) throw DubFailure(DubIssue.NO_SUBTITLES, it.number)
    }
}

/**
 * Sung lyrics (the transcriber starts them with ♪) and whole-line sound captions such as "[music]" are not speech: the
 * dub leaves that slot empty so the original singing and sound stay, and no quota is spent on them.
 * Reactions that have a vocal tag ("[laughs]") are still spoken as reactions.
 */
internal fun isSungOrSoundCaption(text: String): Boolean {
    val t = text.replace(subtitleFormatting, "").trim()
    if (t.isEmpty()) return false
    if (t.first() == '♪' || t.last() == '♪' || t.startsWith("🎵") || t.first() == '♫' || t.last() == '♫') return true
    if (t.startsWith('[') && t.endsWith(']') && standaloneReaction(t) == null) return true
    return false
}

internal fun GeminiDirection.take(line: DubLine, options: GeminiOptions): GeminiTake? {
    if (!options.consented) throw DubFailure(DubIssue.GEMINI_CONSENT)
    if (isSungOrSoundCaption(line.text)) return null
    val text = speechText(line.text)
    val caption = standaloneReaction(text)
    if (caption != null && !options.reactions) return null // Explicitly disabled, silent in this slot.
    val acting = performance[line.number] ?: GeminiPerformance()
    val tag = acting.reaction?.tag?.takeIf { options.reactions && matches[line.number]?.estimated == false }
    val transcript = when {
        caption != null -> caption.tag
        tag == null -> text
        acting.reactionFirst -> "$tag $text"
        else -> "$text $tag"
    }
    return GeminiTake(voiceFor(line.number).name, transcript, joinStyle(personaStyle(traitOfCue(line.number)), acting.tone.style), options.language)
}

internal fun directGeminiCast(attribution: GeminiAttribution, guesses: Map<Int, List<GeminiRegister>>,
                              performance: Map<Int, GeminiPerformance>,
                              traits: Map<Int, GeminiTrait> = emptyMap()): GeminiDirection {
    val registers = attribution.speakers.associateWith { speaker ->
        val votes = guesses[speaker].orEmpty()
        val male = votes.count { it == GeminiRegister.MASCULINE }
        val female = votes.count { it == GeminiRegister.FEMININE }
        when {
            male > female && male >= female * 2 -> GeminiRegister.MASCULINE
            female > male && female >= male * 2 -> GeminiRegister.FEMININE
            else -> GeminiRegister.UNKNOWN
        }
    }
    val used = mutableSetOf<String>()
    val reused = mutableMapOf<GeminiRegister, Int>()
    val cast = registers.entries.sortedBy { it.value == GeminiRegister.UNKNOWN }.map { (id, register) ->
        val pool = if (register == GeminiRegister.UNKNOWN) geminiPresets.sortedBy { it.name !in setOf("Achird", "Sulafat") }
                   else presetsFor(register, traits[id] ?: GeminiTrait.NEUTRAL)
        // More than eight groups of one register are fine across many parts. Reuse a stock voice
        // only when necessary; that does not merge the underlying speaker assignments.
        val voice = pool.firstOrNull { it.name !in used } ?: run {
            val index = reused[register] ?: 0
            reused[register] = index + 1
            pool[index % pool.size]
        }
        used += voice.name
        GeminiCharacter(id, register, voice, unlinked = id in attribution.unlinked,
            trait = traits[id] ?: GeminiTrait.NEUTRAL)
    }.sortedBy { it.id }
    return GeminiDirection(cast, attribution.matches, performance)
}

internal data class GeminiScene(val start: Long, val end: Long, val cues: List<DubLine>)

/** Smaller listening windows keep local timestamps easy to follow. Their context may overlap, cue IDs never do. */
internal fun geminiScenes(plan: DubPlan, audioEnd: Long): List<GeminiScene> {
    val scenes = mutableListOf<GeminiScene>()
    var index = 0
    while (index < plan.lines.size) {
        val first = plan.lines[index]
        val start = (first.start - SCENE_CONTEXT).coerceAtLeast(0)
        if (first.start >= audioEnd) break
        val limit = first.start + GEMINI_SCENE_FRAMES
        val cues = mutableListOf(first)
        index++
        while (index < plan.lines.size && cues.size < SCENE_CUES) {
            val next = plan.lines[index]
            if (next.start >= audioEnd || next.end > limit || next.start >= limit) break
            cues.add(next)
            index++
        }
        val end = minOf(cues.maxOf { it.end }, limit) + SCENE_CONTEXT
        scenes += GeminiScene(start, minOf(end, audioEnd), cues)
    }
    return scenes
}
