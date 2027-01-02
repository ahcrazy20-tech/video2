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
    private const val TURN_WINDOW_SEC = 15.0
    private const val TURN_PAUSE_SEC = 0.35

    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x.toDouble() * x
        val n = sqrt(s).takeIf { it > 1e-9 } ?: return v
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    internal fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        val n = minOf(a.size, b.size)
        for (i in 0 until n) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val d = sqrt(na) * sqrt(nb)
        return if (d < 1e-12) 0.0 else dot / d
    }

    internal fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a[i].toDouble(); val y = b[i].toDouble()
            dot += x * y; na += x * x; nb += y * y
        }
        val d = sqrt(na) * sqrt(nb)
        return if (d < 1e-12) 0.0 else dot / d
    }

    internal fun gendersCompatible(a: String?, b: String?): Boolean {
        val ga = a?.lowercase()?.takeIf { it == "male" || it == "female" } ?: return true
        val gb = b?.lowercase()?.takeIf { it == "male" || it == "female" } ?: return true
        return ga == gb
    }

    /** Weighted unit-normalized centroid of non-null embeddings, or null if none exist. */
    fun centroid(embeddings: List<FloatArray?>, weights: List<Double> = emptyList()): FloatArray? {
        val dim = embeddings.firstOrNull { it != null }?.size ?: return null
        val sum = DoubleArray(dim)
        var used = 0
        embeddings.forEachIndexed { i, e ->
            if (e == null || e.size != dim) return@forEachIndexed
            val v = normalize(e)
            val w = weights.getOrElse(i) { 1.0 }.coerceAtLeast(0.2)
            for (k in 0 until dim) sum[k] += v[k] * w
            used++
        }
        if (used == 0) return null
        return normalize(FloatArray(dim) { sum[it].toFloat() })
    }

    private class Group(dim: Int) {
        val sum = DoubleArray(dim)
        val members = ArrayList<Int>()
        val genderVotes = HashMap<String, Int>()
        fun add(i: Int, v: FloatArray, weight: Double, gender: String?) {
            for (k in sum.indices) sum[k] += v[k] * weight
            members.add(i)
            gender?.lowercase()?.takeIf { it == "male" || it == "female" }?.let { genderVotes.merge(it, 1, Int::plus) }
        }
        fun absorb(o: Group) {
            for (k in sum.indices) sum[k] += o.sum[k]
            members.addAll(o.members)
            o.genderVotes.forEach { (g, c) -> genderVotes.merge(g, c, Int::plus) }
        }
        fun majorityGender(): String? = genderVotes.maxByOrNull { it.value }?.key
    }

    /**
     * Speaker number (0, 1, 2…, in order of first appearance) for each item. [embeddings] hold null for clips too short to
     * judge; those take the speaker of the clip before them (or the other active speaker on a clear dialogue turn when
     * [texts]/[starts]/[ends] are provided). [genders] optionally prevents merging known male and female voices.
     */
    fun assign(
        embeddings: List<FloatArray?>,
        weights: List<Double>,
        threshold: Double = SAME_SPEAKER,
        genders: List<String?>? = null,
        texts: List<String>? = null,
        starts: List<Double>? = null,
        ends: List<Double>? = null
    ): IntArray {
        val out = IntArray(embeddings.size) { -1 }
        val dim = embeddings.firstOrNull { it != null }?.size ?: return out
        val groups = ArrayList<Group>()
        val normalized = ArrayList<FloatArray?>(embeddings.size)
        val doubleVecs = ArrayList<DoubleArray?>(embeddings.size)
        embeddings.forEachIndexed { i, e ->
            if (e == null) { normalized.add(null); doubleVecs.add(null); return@forEachIndexed }
            val v = normalize(e)
            normalized.add(v)
            doubleVecs.add(DoubleArray(dim) { v[it].toDouble() })
        }
        // Pass 1: greedy assignment respecting known gender.
        embeddings.indices.forEach { i ->
            val v = normalized[i] ?: return@forEach
            val dv = doubleVecs[i]!!
            val gLabel = genders?.getOrNull(i)
            var best = -1; var bestScore = threshold
            groups.forEachIndexed { g, grp ->
                if (!gendersCompatible(grp.majorityGender(), gLabel)) return@forEachIndexed
                val s = cosine(grp.sum, dv)
                if (s > bestScore) { bestScore = s; best = g }
            }
            val target = if (best >= 0) groups[best] else Group(dim).also { groups.add(it) }
            target.add(i, v, weights.getOrElse(i) { 1.0 }.coerceAtLeast(0.2), gLabel)
        }
        // Pass 2: refine against the pass-1 centroids to remove first-appearance order bias.
        if (groups.size > 1) {
            val centers = groups.map { it.sum.clone() }
            val refined = Array(groups.size) { Group(dim) }
            embeddings.indices.forEach { i ->
                val v = normalized[i] ?: return@forEach
                val dv = doubleVecs[i]!!
                val gLabel = genders?.getOrNull(i)
                var best = -1; var bestScore = -1.0
                for (g in centers.indices) {
                    if (!gendersCompatible(groups[g].majorityGender(), gLabel)) continue
                    val s = cosine(centers[g], dv)
                    if (s > bestScore) { bestScore = s; best = g }
                }
                if (best >= 0 && bestScore > threshold * 0.85) {
                    refined[best].add(i, v, weights.getOrElse(i) { 1.0 }.coerceAtLeast(0.2), gLabel)
                } else {
                    val orig = groups.indexOfFirst { i in it.members }.coerceAtLeast(0)
                    refined[orig].add(i, v, weights.getOrElse(i) { 1.0 }.coerceAtLeast(0.2), gLabel)
                }
            }
            groups.clear()
            refined.filter { it.members.isNotEmpty() }.forEach { groups.add(it) }
        }
        // Merge speakers whose averages are the same voice; then fold tiny groups into the closest compatible one; then cap the count.
        fun mergeClosest(minScore: Double, onlyTiny: Boolean, enforceGender: Boolean = true): Boolean {
            var bi = -1; var bj = -1; var best = minScore
            for (i in groups.indices) for (j in i + 1 until groups.size) {
                if (onlyTiny && groups[i].members.size >= TINY && groups[j].members.size >= TINY) continue
                if (enforceGender && !gendersCompatible(groups[i].majorityGender(), groups[j].majorityGender())) continue
                val s = cosine(groups[i].sum, groups[j].sum)
                if (s > best) { best = s; bi = i; bj = j }
            }
            if (bi < 0) return false
            groups[bi].absorb(groups[bj]); groups.removeAt(bj)
            return true
        }
        while (mergeClosest(threshold, onlyTiny = false, enforceGender = true)) { }
        while (groups.size > 1 && mergeClosest(0.25, onlyTiny = true, enforceGender = true)) { }
        while (groups.size > MAX_SPEAKERS && mergeClosest(-1.0, onlyTiny = false, enforceGender = true)) { }
        while (groups.size > MAX_SPEAKERS && mergeClosest(-1.0, onlyTiny = false, enforceGender = false)) { }
        groups.forEachIndexed { g, grp -> grp.members.forEach { out[it] = g } }
        // Clips that were too short follow their neighbour, or switch to the other nearby speaker on a clear dialogue turn.
        fun likelyTurnSwitch(i: Int, prevSpeaker: Int): Int? {
            if (texts == null || i == 0 || prevSpeaker < 0) return null
            val prevText = texts.getOrNull(i - 1)?.trim().orEmpty()
            val curText = texts.getOrNull(i)?.trim().orEmpty()
            val question = prevText.endsWith("?") || prevText.endsWith("؟")
            val dashTurn = curText.startsWith("-") || curText.startsWith("—")
            val paused = if (starts != null && ends != null && i < starts.size && i - 1 < ends.size) {
                (starts[i] - ends[i - 1]) >= TURN_PAUSE_SEC
            } else false
            if (!question && !dashTurn && !paused) return null
            val curTime = starts?.getOrNull(i)
            for (d in 1 until out.size) {
                val left = i - d
                if (left >= 0 && out[left] >= 0 && out[left] != prevSpeaker) {
                    val leftEnd = ends?.getOrNull(left)
                    if (curTime == null || leftEnd == null || curTime - leftEnd <= TURN_WINDOW_SEC) return out[left]
                }
                val right = i + d
                if (right < out.size && out[right] >= 0 && out[right] != prevSpeaker) {
                    val rightStart = starts?.getOrNull(right)
                    if (curTime == null || rightStart == null || rightStart - curTime <= TURN_WINDOW_SEC) return out[right]
                }
                if (curTime != null) {
                    val leftFar = left < 0 || (ends?.getOrNull(left)?.let { curTime - it > TURN_WINDOW_SEC } == true)
                    val rightFar = right >= out.size || (starts?.getOrNull(right)?.let { it - curTime > TURN_WINDOW_SEC } == true)
                    if (leftFar && rightFar) break
                }
            }
            return null
        }
        var last = -1
        for (i in out.indices) {
            if (out[i] >= 0) {
                last = out[i]
            } else if (last >= 0) {
                out[i] = likelyTurnSwitch(i, last) ?: last
                last = out[i]
            }
        }
        val firstKnown = out.firstOrNull { it >= 0 } ?: return out
        for (i in out.indices) { if (out[i] < 0) out[i] = firstKnown else break }
        // Number speakers in order of first appearance.
        val order = LinkedHashMap<Int, Int>()
        for (x in out) if (x >= 0) order.getOrPut(x) { order.size }
        return IntArray(out.size) { if (out[it] < 0) -1 else order.getValue(out[it]) }
    }

    /**
     * Matches part-scoped labels (`p0:Speaker_1`, `p1:Speaker_2`, ...) across parts using voice embedding centroids.
     * Returns a map from raw label to a global cluster index (0, 1, 2, ...). Two labels from the same part never share a cluster.
     */
    fun matchParts(
        centroids: Map<String, FloatArray>,
        genders: Map<String, String>,
        threshold: Double = SAME_SPEAKER
    ): Map<String, Int> {
        val partRegex = Regex("^p(\\d+):")
        val labels = centroids.keys.sorted()
        if (labels.isEmpty()) return emptyMap()
        val clusters = ArrayList<MutableList<String>>()
        val clusterSums = ArrayList<DoubleArray>()
        val clusterParts = ArrayList<MutableSet<String>>()
        val clusterGender = ArrayList<String?>()
        val dim = centroids.values.first().size
        val result = LinkedHashMap<String, Int>()
        for (label in labels) {
            val part = partRegex.find(label)?.groupValues?.get(1) ?: label
            val v = normalize(centroids.getValue(label))
            if (v.size != dim) continue
            val gLabel = genders[label]
            var best = -1
            var bestScore = threshold
            for (c in clusters.indices) {
                if (part in clusterParts[c]) continue
                if (!gendersCompatible(clusterGender[c], gLabel)) continue
                val s = cosine(clusterSums[c], DoubleArray(dim) { v[it].toDouble() })
                if (s > bestScore) { bestScore = s; best = c }
            }
            if (best >= 0) {
                clusters[best].add(label)
                clusterParts[best].add(part)
                for (k in 0 until dim) clusterSums[best][k] += v[k].toDouble()
                if (clusterGender[best] == null && gLabel in setOf("male", "female")) clusterGender[best] = gLabel
                result[label] = best
            } else {
                val id = clusters.size
                clusters.add(mutableListOf(label))
                clusterParts.add(mutableSetOf(part))
                clusterSums.add(DoubleArray(dim) { v[it].toDouble() })
                clusterGender.add(gLabel?.takeIf { it == "male" || it == "female" })
                result[label] = id
            }
        }
        return result
    }
}
