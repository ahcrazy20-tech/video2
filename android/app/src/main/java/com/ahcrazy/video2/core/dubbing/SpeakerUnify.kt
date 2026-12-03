package com.ahcrazy.video2.core.dubbing

import com.ahcrazy.video2.core.model.SubCue

/**
 * Gemini names speakers per request ("Speaker_1" of one 15-minute part is not "Speaker_1" of the next), and the labels
 * arrive here as "p<part>:<label>". To give the same person the same voice in every part, the labels of each part are
 * ranked inside their voice (male / female / unknown) by how long they speak, and named after that rank
 * ("male#1" = the male who speaks most in his part). The main speakers of a video are usually the long talkers of every part,
 * so they line up; a label that does not start with "p<part>:" (for example "t:" guessed from text) is left alone.
 */
internal fun unifySpeakerLabels(cues: List<SubCue>): List<SubCue> {
    val part = Regex("^p(\\d+):")
    val perLabel = HashMap<String, Pair<MutableMap<String, Int>, DoubleArray>>() // label -> (voice votes, [seconds])
    cues.forEach { c ->
        if (!part.containsMatchIn(c.speaker)) return@forEach
        val entry = perLabel.getOrPut(c.speaker) { HashMap<String, Int>() to DoubleArray(1) }
        entry.first.merge(c.voice.ifBlank { "unknown" }, 1, Int::plus)
        entry.second[0] += (c.endSec - c.startSec).coerceAtLeast(0.0)
    }
    if (perLabel.isEmpty()) return cues
    val voiceOf = perLabel.mapValues { (_, v) ->
        val known = v.first.filterKeys { it != "unknown" }
        known.maxByOrNull { it.value }?.key ?: "unknown"
    }
    val name = HashMap<String, String>()
    perLabel.keys.groupBy { part.find(it)!!.groupValues[1] + "|" + voiceOf.getValue(it) }.forEach { (key, labels) ->
        val voice = key.substringAfter('|')
        labels.sortedByDescending { perLabel.getValue(it).second[0] }.forEachIndexed { rank, label -> name[label] = "$voice#${rank + 1}" }
    }
    return cues.map { c -> name[c.speaker]?.let { c.copy(speaker = it) } ?: c }
}
