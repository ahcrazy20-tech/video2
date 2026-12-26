package com.ahcrazy.video2.core.net

/**
 * Models that keep failing, so the router stops spending the user's keys on them. A model that fails [STRIKES] times in a row
 * (a busy server, no answer, a refusal that is about the model) sits on the bench for ten minutes; the others are used meanwhile and
 * a benched model is asked again only when nothing else can take the request. When the rest is over the first failure benches it
 * again for twice as long (up to an hour); one answer puts it back in its place at once.
 *
 * The first Gemini model of a chain is the one every key tries first, so a new or overloaded model there used to burn a try on
 * every key before the model that works was asked at all (one translation batch gave up after 15 tries without reaching it).
 * Process-wide: a failure seen by the dub steps also protects the translation, and the other way round.
 */
class ModelBench(private val now: () -> Long = System::currentTimeMillis) {
    private class State { var strikes = 0; var until = 0L; var restMs = BENCH_MS }
    private val states = HashMap<String, State>()

    /** One more failure of [model]. True when this failure put it on the bench (not when it was already resting there). */
    @Synchronized fun strike(model: String): Boolean {
        val s = states.getOrPut(model) { State() }
        s.strikes++
        if (s.strikes < STRIKES || now() < s.until) return false
        s.until = now() + s.restMs
        s.restMs = minOf(s.restMs * 2, MAX_BENCH_MS)
        return true
    }

    /** [model] answered: it is back in its place and its next rest is short again. */
    @Synchronized fun success(model: String) { states.remove(model) }

    @Synchronized fun isBenched(model: String): Boolean = (states[model]?.until ?: 0L) > now()

    /** Minutes still left on the bench, for the log (0 when it is not benched). */
    @Synchronized fun minutesLeft(model: String): Int = (((states[model]?.until ?: 0L) - now()) / 60_000L).toInt().coerceAtLeast(0)

    /** Benches [model] until [untilMs] (the daily check found it unusable); one answer still clears it. */
    @Synchronized fun bench(model: String, untilMs: Long) {
        val s = states.getOrPut(model) { State() }
        s.strikes = STRIKES
        s.until = maxOf(s.until, untilMs)
    }

    @Synchronized fun clear() = states.clear()

    companion object {
        const val STRIKES = 3
        const val BENCH_MS = 10 * 60_000L
        const val MAX_BENCH_MS = 60 * 60_000L

        /** For text work (translation, dub wording, review, tone). */
        val shared = ModelBench()
        /** Transcription sends audio: a model that cannot take a big upload must not lose its place in the text chain. */
        val transcribe = ModelBench()
    }
}
