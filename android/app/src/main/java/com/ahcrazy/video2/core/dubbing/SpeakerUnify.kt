package com.ahcrazy.video2.core.dubbing

import com.ahcrazy.video2.core.model.SubCue
import kotlin.math.max

/**
 * Gemini names speakers per request ("Speaker_1" of one 15-minute part is not "Speaker_1" of the next), and the labels
 * arrive here as "p<part>:<label>". To give the same person the same voice in every part, the labels of each part are
 * ranked inside their voice (male / female / unknown) by how long they speak, and named after that rank
 * ("male#1" = the male who speaks most in his part). The main speakers of a video are usually the long talkers of every part,
 * so they line up; a label that does not start with "p<part>:" (for example "t:" guessed from text) is left alone.
 *
 * Lines heard again around a part cut ("s<n>:") or inside a long empty stretch ("g<n>:") come from a request of their own,
 * so their labels mean nothing next to the parts; they take the name of the person who speaks next to them with the same
 * voice (see [attachWindowLabels]) instead of becoming extra speakers with extra voices.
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
    val renamed = cues.map { c -> name[c.speaker]?.let { c.copy(speaker = it) } ?: c }
    return attachWindowLabels(cues, renamed, voiceOf)
}

private val windowLabel = Regex("^([sg]\\d+):")
/** A window line further than this from every line of the same voice keeps its own label. */
private const val WINDOW_REACH_SEC = 90.0

/**
 * Gives every label of a re-listened window the name of the unified speaker whose lines lie nearest to the window's lines
 * with the same voice. The labels of one window are different people, so two of them never take the same name; one that
 * finds no free name keeps its own label (a real extra character is better kept than merged into another).
 * [original] holds the raw labels, [renamed] the same lines after the "p<part>:" labels were unified.
 */
private fun attachWindowLabels(original: List<SubCue>, renamed: List<SubCue>, voiceOf: Map<String, String>): List<SubCue> {
    val windows = original.indices.filter { windowLabel.containsMatchIn(original[it].speaker) }
    if (windows.isEmpty()) return renamed
    // Anchors: lines already named by part, with the voice of their label.
    val anchors = original.indices.filter { voiceOf.containsKey(original[it].speaker) }
        .map { Triple(renamed[it].speaker, voiceOf.getValue(original[it].speaker), it) }
        .sortedBy { original[it.third].startSec }
    if (anchors.isEmpty()) return renamed

    fun compatible(a: String, b: String) = a == "unknown" || b == "unknown" || a == b
    fun gap(a: SubCue, b: SubCue) = max(0.0, max(a.startSec, b.startSec) - minOf(a.endSec, b.endSec))

    val result = renamed.toMutableList()
    for ((_, indexes) in windows.groupBy { windowLabel.find(original[it].speaker)!!.groupValues[1] }) {
        val labels = indexes.map { original[it].speaker }.distinct()
        // Votes: label -> (unified name -> lines whose nearest same-voice neighbour carries that name).
        val votes = HashMap<String, HashMap<String, Int>>()
        for (label in labels) {
            val own = indexes.filter { original[it].speaker == label }
            val voice = own.groupingBy { original[it].voice.ifBlank { "unknown" } }.eachCount()
                .filterKeys { it != "unknown" }.maxByOrNull { it.value }?.key ?: "unknown"
            for (i in own) {
                val near = anchors.filter { compatible(voice, it.second) }
                    .minByOrNull { gap(original[i], original[it.third]) } ?: continue
                if (gap(original[i], original[near.third]) > WINDOW_REACH_SEC) continue
                votes.getOrPut(label) { HashMap() }.merge(near.first, 1, Int::plus)
            }
        }
        val chosen = HashMap<String, String>()
        val taken = HashSet<String>()
        votes.flatMap { (label, byName) -> byName.map { (n, v) -> Triple(label, n, v) } }
            .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.first }.thenBy { it.second })
            .forEach { (label, n, _) -> if (label !in chosen && n !in taken) { chosen[label] = n; taken += n } }
        indexes.forEach { i -> chosen[original[i].speaker]?.let { result[i] = result[i].copy(speaker = it) } }
    }
    return result
}
