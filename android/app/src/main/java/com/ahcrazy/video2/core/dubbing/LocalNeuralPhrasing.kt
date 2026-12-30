package com.ahcrazy.video2.core.dubbing

/** Join only adjacent, confidently assigned fragments of the same speaker. Complete sentences, uncertain
 * assignments, overlapped timings and long pauses remain independent. The underlying subtitles never change. */
internal data class LocalNeuralPhrasing(val plan: DubPlan, val members: Map<Int, List<Int>>) {
    val merged: Boolean get() = members.values.any { it.size > 1 }
    fun originals(number: Int): List<Int> = members[number] ?: listOf(number)

    companion object {
        fun build(plan: DubPlan, cast: LocalNeuralCast?): LocalNeuralPhrasing {
            val lines = mutableListOf<DubLine>()
            val members = linkedMapOf<Int, List<Int>>()
            for (line in plan.lines) {
                val prev = lines.lastOrNull()
                val same = prev != null && cast != null &&
                    cast.matches[prev.number] != null && cast.matches[prev.number] == cast.matches[line.number] &&
                    prev.number !in cast.uncertain && line.number !in cast.uncertain
                val joined = if (prev == null) "" else prev.text.trimEnd() + " " + line.text.trimStart()
                val seconds = if (prev == null) 0.0 else (line.end - prev.start).toDouble() / DUB_SAMPLE_RATE
                val canJoin = prev != null && same && line.start >= prev.end &&
                    line.start - prev.end <= DUB_SAMPLE_RATE / 5 &&
                    seconds in 0.5..6.0 && joined.length <= 150 &&
                    prev.text.trimEnd().lastOrNull()?.let { it !in ".!?؟…:;؛" } == true &&
                    !prev.text.contains('[') && !line.text.contains('[') &&
                    DubFit.estimatedSeconds(joined) <= seconds * DubFit.COMFORT_SPEEDUP
                if (canJoin && prev != null) {
                    lines[lines.lastIndex] = prev.copy(end = line.end, text = joined)
                    members[prev.number] = members.getValue(prev.number) + line.number
                } else {
                    lines += line
                    members[line.number] = listOf(line.number)
                }
            }
            return LocalNeuralPhrasing(plan.copy(lines = lines), members)
        }
    }
}
