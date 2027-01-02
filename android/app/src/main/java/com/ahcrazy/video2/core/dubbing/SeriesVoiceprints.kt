package com.ahcrazy.video2.core.dubbing

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Remembers voiceprint centroids of recurring speakers across episodes of a series (local JSON on device),
 * so a new episode can recognize the same actor's voice and keep their dubbing voice consistent.
 */
internal class SeriesVoiceprints(private val file: File) {
    data class Voiceprint(val id: String, val gender: String, val vector: FloatArray)

    companion object {
        const val MATCH_THRESHOLD = 0.55
        private const val MAX_SHOWS = 40
        private const val MAX_SPEAKERS = 8
    }

    private fun load(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    fun learn(title: String, speakers: List<Voiceprint>) {
        val key = SeriesKey.of(title) ?: return
        if (speakers.isEmpty()) return
        runCatching {
            val all = load()
            val arr = JSONArray()
            speakers.take(MAX_SPEAKERS).forEach { sp ->
                val vec = SpeakerCluster.normalize(sp.vector)
                arr.put(JSONObject()
                    .put("id", sp.id)
                    .put("gender", sp.gender)
                    .put("vec", JSONArray().apply { vec.forEach { put(it.toDouble()) } }))
            }
            all.put(key, arr)
            val names = all.keys().asSequence().toList()
            if (names.size > MAX_SHOWS) names.filter { it != key }.take(names.size - MAX_SHOWS).forEach(all::remove)
            file.parentFile?.mkdirs()
            file.writeText(all.toString())
        }
    }

    fun forTitle(title: String): List<Voiceprint> {
        val key = SeriesKey.of(title) ?: return emptyList()
        val arr = load().optJSONArray(key) ?: return emptyList()
        val out = ArrayList<Voiceprint>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
            val gender = o.optString("gender").ifBlank { "unknown" }
            val ja = o.optJSONArray("vec") ?: continue
            val vec = FloatArray(ja.length()) { ja.optDouble(it, 0.0).toFloat() }
            if (vec.isNotEmpty()) out.add(Voiceprint(id, gender, vec))
        }
        return out
    }

    /** Matches current episode speaker centroids to remembered show voiceprints (1-to-1, gender compatible). */
    fun match(known: List<Voiceprint>, current: Map<Int, FloatArray>, genders: Map<Int, String>): Map<Int, Voiceprint> {
        if (known.isEmpty() || current.isEmpty()) return emptyMap()
        val pairs = ArrayList<Triple<Int, Voiceprint, Double>>()
        for ((speakerId, vec) in current) {
            val norm = SpeakerCluster.normalize(vec)
            val g = genders[speakerId]
            for (vp in known) {
                if (norm.size != vp.vector.size) continue
                if (!SpeakerCluster.gendersCompatible(vp.gender, g)) continue
                val score = SpeakerCluster.cosine(norm, vp.vector)
                if (score >= MATCH_THRESHOLD) pairs.add(Triple(speakerId, vp, score))
            }
        }
        val matched = LinkedHashMap<Int, Voiceprint>()
        val usedPrints = HashSet<String>()
        pairs.sortedByDescending { it.third }.forEach { (speakerId, vp, _) ->
            if (speakerId !in matched && vp.id !in usedPrints) {
                matched[speakerId] = vp
                usedPrints.add(vp.id)
            }
        }
        return matched
    }
}
