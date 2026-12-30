package com.ahcrazy.video2.core.dubbing

/** The inferred vocal register is an estimate of how the voice sounds, not a person's identity or gender. */
internal enum class LocalCastOrigin { DEVICE, SAVED_AUDIO_NOTES }

internal data class LocalNeuralSpeaker(val id: Int, val register: GeminiRegister, val voiceId: String,
                                      val overridden: Boolean = false)

/** Independent from any cloud session: every cue is assigned to a stable speaker and a stock Supertonic voice. */
internal data class LocalNeuralCast(val speakers: List<LocalNeuralSpeaker>, val matches: Map<Int, Int>,
                                   val uncertain: Set<Int>, val origin: LocalCastOrigin) {
    private val byId = speakers.associateBy { it.id }

    init {
        require(speakers.isNotEmpty() && byId.size == speakers.size)
        require(speakers.all { it.id > 0 && it.voiceId in voiceIds })
        require(matches.isNotEmpty() && matches.values.all { it in byId })
        require(uncertain.all { it in matches })
    }

    fun covers(plan: DubPlan): Boolean = plan.lines.all { it.number in matches }
    fun voiceFor(cue: Int): String = byId.getValue(matches.getValue(cue)).voiceId

    /** A deliberate change can select any of the 10 voices; speaker attribution is not changed. */
    fun withVoice(speakerId: Int, voiceId: String): LocalNeuralCast {
        if (speakerId !in byId || voiceId !in voiceIds) return this
        return copy(speakers = speakers.map {
            if (it.id == speakerId) it.copy(voiceId = voiceId, overridden = true) else it
        })
    }

    /** Preview an individual voice, or prefer a short conversation with more than one speaker. */
    fun preview(plan: DubPlan, speakerId: Int? = null): DubPlan {
        if (speakerId != null) {
            val own = plan.lines.filter { matches[it.number] == speakerId }
            if (own.isNotEmpty()) return plan.copy(lines = own).preview()
        }
        val span = 15L * DUB_SAMPLE_RATE
        var best = emptyList<DubLine>()
        var bestScore = -1
        plan.lines.forEachIndexed { index, first ->
            if (first.end - first.start > span) return@forEachIndexed
            val window = plan.lines.subList(index, plan.lines.size).asSequence().takeWhile { it.start < first.start + span }
                .filter { it.end <= first.start + span }.take(4).toList()
            val count = window.mapNotNull { matches[it.number] }.distinct().size
            val score = count * 10 + window.size
            if (score > bestScore) { bestScore = score; best = window }
        }
        if (best.isEmpty()) return plan.preview()
        val from = best.first().start
        return DubPlan(best.map { it.copy(start = it.start - from, end = it.end - from) },
            best.maxOf { it.end } - from, originalStart = from)
    }

    companion object {
        private val masculine = (1..5).map { "M$it" }
        private val feminine = (1..5).map { "F$it" }
        val voiceIds: List<String> = masculine + feminine
        private val mixed = (1..5).flatMap { listOf("M$it", "F$it") }

        /** Reserve distinct matching-register voices first. Unknown registers get unused voices, without a false gender claim. */
        fun fromDirection(direction: GeminiDirection, origin: LocalCastOrigin): LocalNeuralCast {
            val used = mutableSetOf<String>()
            val turn = mutableMapOf<GeminiRegister, Int>()
            val speakers = direction.cast.sortedWith(compareBy<GeminiCharacter> { it.register == GeminiRegister.UNKNOWN }.thenBy { it.id }).map { char ->
                val pool = when (char.register) {
                    GeminiRegister.MASCULINE -> masculine
                    GeminiRegister.FEMININE -> feminine
                    GeminiRegister.UNKNOWN -> mixed
                }
                val voice = pool.firstOrNull { it !in used } ?: run {
                    val index = turn[char.register] ?: 0
                    turn[char.register] = index + 1
                    pool[index % pool.size]
                }
                used += voice
                LocalNeuralSpeaker(char.id, char.register, voice)
            }.sortedBy { it.id }
            return LocalNeuralCast(speakers, direction.matches.mapValues { it.value.speaker },
                direction.matches.filterValues { it.uncertain || it.estimated }.keys, origin)
        }
    }
}
