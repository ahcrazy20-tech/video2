package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.ui.library.isAudioFile

/** The episode to play after [current]: the next title of the same folder, with numbers compared as numbers (2 before 10). */
object NextEpisode {
    private val chunk = Regex("\\d+|\\D+")

    fun compareTitles(a: String, b: String): Int {
        val x = chunk.findAll(a.lowercase()).map { it.value }.toList()
        val y = chunk.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]
            val q = y[i]
            val order = if (p[0].isDigit() && q[0].isDigit()) {
                val m = p.trimStart('0')
                val n = q.trimStart('0')
                if (m.length != n.length) m.length - n.length else m.compareTo(n)
            } else p.compareTo(q)
            if (order != 0) return order
        }
        return x.size - y.size
    }

    /** Null when the video is in no folder (unrelated files are not chained) or is the last one. */
    fun after(current: SavedVideo, all: List<SavedVideo>): SavedVideo? {
        val folder = current.folderId ?: return null
        val list = all.filter { it.folderId == folder && it.kind.isAudioFile == current.kind.isAudioFile }
            .sortedWith { a, b -> compareTitles(a.title, b.title) }
        val at = list.indexOfFirst { it.id == current.id }
        return if (at < 0) null else list.getOrNull(at + 1)
    }
}
