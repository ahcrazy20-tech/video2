package com.ahcrazy.video2.core.net

/** What to do after a chat request failed with an HTTP status. */
enum class FailoverAction { COOL_DOWN_AND_NEXT, NEXT_MODEL, STOP }

object ModelChain {
    /**
     * Models to try for a provider, best first. Only providers with several free models are listed;
     * every other provider uses its single default model. Ids come from the providers' own model lists.
     */
    private val chains = mapOf(
        "groq" to listOf("openai/gpt-oss-120b", "qwen/qwen3.8-27b", "openai/gpt-oss-20b"),
        // Cerebras: the 27B Qwen has a far roomier free limit (300 requests/min, no daily cap) than gpt-oss-120b (5/min).
        "cerebras" to listOf("qwen-3.8-27b", "gpt-oss-120b"),
        // NVIDIA's public list of Dec 2026 no longer holds the old default (nemotron-3-super-120b-a12b); these are on it.
        "nvidia" to listOf("qwen/qwen4-35b-a3b", "moonshotai/kimi-k3.1-pro", "z-ai/glm-5.3-flash", "nvidia/nemotron-3-ultra-550b-a55b"),
        // OpenRouter's free list changes often (the old default openai/gpt-oss-120b:free is gone); the daily live check drops what left.
        "openrouter" to listOf("google/gemma-4-31b-it:free", "z-ai/glm-5.3:free", "nvidia/nemotron-3-ultra-550b-a55b:free", "google/gemma-4-26b-a4b-it:free"),
        // Workers AI: 10,000 free "neurons" a day per account (a wording batch costs about 100 on Gemma 4 26B), an independent bucket.
        // The ids follow the model pages; one that does not exist answers 404 and is left out by the Arabic probe.
        "cloudflare" to listOf("@cf/google/gemma-4-26b-a4b-it", "@cf/qwen/qwen3.8-27b", "@cf/openai/gpt-oss-120b"),
        // Free requests a day per project (third-party readings of Oct 2026): the flash models 20 each, the lite ones 500. So both strong
        // flash models are spent first and the lites, with 25 times the room, carry the rest.
        "gemini" to listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3-flash-preview")
    )

    /** A provider's own model list shorter than this is not trusted to be complete (so it never empties a chain). */
    private const val MIN_LIVE_LIST = 3

    /**
     * What each provider's model list said at the last daily check (see `ModelDiscovery`): a chain model that is not on it is
     * dropped from the chain. Empty until the first check ran, so a phone that is offline keeps the fixed chains.
     */
    @Volatile var live: Map<String, Set<String>> = emptyMap()

    /** "provider/model" pairs that answered the 3-line Arabic probe with something that is not Arabic or not an answer: left out for a week. */
    @Volatile var rejected: Set<String> = emptySet()

    /** [list] without the models the provider no longer lists or that failed the probe; never empty. */
    internal fun alive(providerId: String, list: List<String>): List<String> {
        val listed = live[providerId]
        val onList = if (listed == null || listed.size < MIN_LIVE_LIST) list else list.filter { it in listed }.ifEmpty { list }
        return onList.filterNot { "$providerId/$it" in rejected }.ifEmpty { onList }
    }

    /** Same models, lite ones first (cheap text work), the rest keep their order. */
    fun liteFirst(providerId: String): List<String> = modelsFor(providerId, "").let { all -> all.filter { "lite" in it } + all.filterNot { "lite" in it } }

    /**
     * Extra Gemini models that a real tiny request has already answered on this phone (see `ExtraModels`, e.g. Gemma 4,
     * which has its own, much larger, free daily quota). Appended after the main chain, so they only add capacity when the
     * better models are spent. Text jobs only: none of them takes the transcription audio.
     */
    @Volatile var verifiedExtras: List<String> = emptyList()

    /** Newer Google models that answered a real request: tried before the standard chain (they have their own free quota). */
    @Volatile var verifiedFront: List<String> = emptyList()

    fun modelsFor(providerId: String, default: String): List<String> =
        if (providerId == "gemini") (verifiedFront + alive("gemini", chains.getValue("gemini")) + verifiedExtras).distinct()
        else alive(providerId, chains[providerId] ?: listOf(default))

    /** The fixed chain of a provider (what the app prefers), before the live list and the probe leave anything out. */
    internal fun preferred(providerId: String): List<String> = chains[providerId].orEmpty()

    const val DEFAULT_COOLDOWN_MS = 60_000L
    const val MAX_COOLDOWN_MS = 15 * 60_000L

    /**
     * [body] is the error text. A 413 (request too large for THIS model's per-minute limit) and a 400 that says the model itself is
     * the problem (unknown, retired, not supported) move on to the next model; before, they ended the whole provider for the request.
     */
    fun classify(code: Int, body: String = ""): FailoverAction = when {
        code == 429 || code == 503 -> FailoverAction.COOL_DOWN_AND_NEXT
        code == 404 || code == 413 || code in 500..599 -> FailoverAction.NEXT_MODEL
        code == 400 && isAboutTheModel(body) -> FailoverAction.NEXT_MODEL
        else -> FailoverAction.STOP // 401/403 (bad key) or another 400: the next model would fail the same way
    }

    private val modelProblems = listOf("model not found", "model_not_found", "does not exist", "unknown model", "invalid model",
        "decommissioned", "no longer available", "not supported", "not available", "no such model")
    internal fun isAboutTheModel(body: String) = modelProblems.any { body.contains(it, ignoreCase = true) }

    fun displayName(providerId: String) = when (providerId) {
        "gemini" -> "Gemini"; "groq" -> "Groq"; "mymemory" -> "MyMemory"
        else -> providerId.replaceFirstChar { it.uppercase() }
    }
}

/** Models that just hit a limit are skipped until their cool-down ends. Shared by the whole app. */
class ModelCooldowns(private val now: () -> Long = System::currentTimeMillis) {
    private val until = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun coolDown(key: String, forMs: Long?) {
        val ms = (forMs ?: ModelChain.DEFAULT_COOLDOWN_MS).coerceIn(1_000L, ModelChain.MAX_COOLDOWN_MS)
        until[key] = now() + ms
    }

    fun isCooling(key: String): Boolean = (until[key] ?: 0L) > now()

    /** Candidates that are not cooling; if all are cooling, the one that recovers first. */
    fun available(keys: List<String>): List<String> {
        val ok = keys.filter { !isCooling(it) }
        return ok.ifEmpty { listOfNotNull(keys.minByOrNull { until[it] ?: 0L }) }
    }

    companion object { val shared = ModelCooldowns() }
}

/** Which model answered, and how often a switch was needed. One per translation job. */
class ModelUsage {
    private val counts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val switches = java.util.concurrent.atomic.AtomicInteger()

    /** The provider and model of the latest answer. */
    @Volatile var last: Pair<String, String>? = null

    fun used(providerId: String, model: String) {
        last = providerId to model
        counts.merge("${ModelChain.displayName(providerId)} · ${model.substringAfterLast('/')}", 1, Int::plus)
    }
    fun switched() { switches.incrementAndGet() }

    val isEmpty get() = counts.isEmpty()

    /** One short line for the job card, in Arabic like the rest of the screen. */
    fun summary(): String? {
        if (counts.isEmpty()) return null
        val list = counts.entries.sortedByDescending { it.value }.joinToString("، ") { "${it.key} ×${it.value}" }
        val s = switches.get()
        return "الترجمة بواسطة: $list" + if (s > 0) " (تبديل تلقائي $s مرة)" else ""
    }
}
