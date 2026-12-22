package com.ahcrazy.video2.core.util

/** Caption colours per speaker: the same character keeps the same colour all through the video. */
object SpeakerColors {
    /** Readable on dark pictures and on a dark caption box, and distinct from each other (ARGB). */
    val palette: List<Long> = listOf(0xFFFFD54F, 0xFF4FC3F7, 0xFFF48FB1, 0xFFA5D6A7, 0xFFFFAB91, 0xFFCE93D8, 0xFF80DEEA, 0xFFE6EE9C)

    /** Speaker label -> colour index, numbered in the order the speakers first appear. */
    fun indexOf(speakersInOrder: List<String>): Map<String, Int> =
        speakersInOrder.filter { it.isNotBlank() }.distinct().withIndex().associate { (i, s) -> s to i % palette.size }

    /** The speaker of the note that covers [sec] (a small tolerance at both ends), or null. [notes] = (start, end, speaker) sorted by start. */
    fun speakerAt(notes: List<Triple<Double, Double, String>>, sec: Double): String? {
        var lo = 0; var hi = notes.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val (s, e, who) = notes[mid]
            when {
                sec < s - 0.05 -> hi = mid - 1
                sec > e + 0.05 -> lo = mid + 1
                else -> return who
            }
        }
        return null
    }
}
