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
        "gemini" to listOf("gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.1-flash-lite", "gemini-3-flash-preview")
    )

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
        if (providerId == "gemini") (verifiedFront + chains.getValue("gemini") + verifiedExtras).distinct()
        else chains[providerId] ?: listOf(default)

    const val DEFAULT_COOLDOWN_MS = 60_000L
    const val MAX_COOLDOWN_MS = 15 * 60_000L

    fun classify(code: Int): FailoverAction = when {
        code == 429 || code == 503 -> FailoverAction.COOL_DOWN_AND_NEXT
        code == 404 || code in 500..599 -> FailoverAction.NEXT_MODEL
        else -> FailoverAction.STOP // 401/403 (bad key) or 400: the next model would fail the same way
    }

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

    fun used(providerId: String, model: String) {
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
