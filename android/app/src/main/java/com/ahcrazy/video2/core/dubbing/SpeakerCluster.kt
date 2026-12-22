package com.ahcrazy.video2.core.dubbing

import kotlin.math.sqrt

/**
 * Groups voice embeddings into speakers. Pure and deterministic. One pass puts each clip with the closest existing speaker
 * (or starts a new one), then speakers that sound alike are merged and tiny groups are folded into their nearest neighbour.
 */
internal object SpeakerCluster {
    const val SAME_SPEAKER = 0.5
    const val MAX_SPEAKERS = 8
    private const val TINY = 3

    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x.toDouble() * x
        val n = sqrt(s).takeIf { it > 1e-9 } ?: return v
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val d = sqrt(na) * sqrt(nb)
        return if (d < 1e-12) 0.0 else dot / d
    }

    private class Group(dim: Int) {
        val sum = DoubleArray(dim)
        val members = ArrayList<Int>()
        fun add(i: Int, v: FloatArray, weight: Double) { for (k in sum.indices) sum[k] += v[k] * weight; members.add(i) }
        fun absorb(o: Group) { for (k in sum.indices) sum[k] += o.sum[k]; members.addAll(o.members) }
    }

    /**
     * Speaker number (0, 1, 2…, in order of first appearance) for each item. [embeddings] hold null for clips too short to
     * judge; those take the speaker of the clip before them (or after, at the start). [weights] are the clips' lengths.
     */
    fun assign(embeddings: List<FloatArray?>, weights: List<Double>, threshold: Double = SAME_SPEAKER): IntArray {
        val out = IntArray(embeddings.size) { -1 }
        val dim = embeddings.firstOrNull { it != null }?.size ?: return out
        val groups = ArrayList<Group>()
        embeddings.forEachIndexed { i, e ->
            if (e == null) return@forEachIndexed
            val v = normalize(e)
            var best = -1; var bestScore = threshold
            groups.forEachIndexed { g, grp -> val s = cosine(grp.sum, DoubleArray(dim) { v[it].toDouble() }); if (s > bestScore) { bestScore = s; best = g } }
            val target = if (best >= 0) groups[best] else Group(dim).also { groups.add(it) }
            target.add(i, v, weights.getOrElse(i) { 1.0 }.coerceAtLeast(0.2))
        }
        // Merge speakers whose averages are the same voice; then fold tiny groups into the closest one; then cap the count.
        fun mergeClosest(minScore: Double, onlyTiny: Boolean): Boolean {
            var bi = -1; var bj = -1; var best = minScore
            for (i in groups.indices) for (j in i + 1 until groups.size) {
                if (onlyTiny && groups[i].members.size >= TINY && groups[j].members.size >= TINY) continue
                val s = cosine(groups[i].sum, groups[j].sum)
                if (s > best) { best = s; bi = i; bj = j }
            }
            if (bi < 0) return false
            groups[bi].absorb(groups[bj]); groups.removeAt(bj)
            return true
        }
        while (mergeClosest(threshold, false)) { }
        while (groups.size > 1 && mergeClosest(0.25, true)) { }
        while (groups.size > MAX_SPEAKERS && mergeClosest(-1.0, false)) { }
        groups.forEachIndexed { g, grp -> grp.members.forEach { out[it] = g } }
        // Clips that were too short follow their neighbour.
        var last = -1
        for (i in out.indices) { if (out[i] >= 0) last = out[i] else if (last >= 0) out[i] = last }
        val firstKnown = out.firstOrNull { it >= 0 } ?: return out
        for (i in out.indices) { if (out[i] < 0) out[i] = firstKnown else break }
        // Number speakers in order of first appearance.
        val order = LinkedHashMap<Int, Int>()
        for (x in out) if (x >= 0) order.getOrPut(x) { order.size }
        return IntArray(out.size) { if (out[it] < 0) -1 else order.getValue(out[it]) }
    }
}
